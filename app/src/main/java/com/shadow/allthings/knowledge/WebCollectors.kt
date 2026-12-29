package com.shadow.allthings.knowledge

import com.shadow.allthings.data.KnowledgeLibrary
import com.shadow.allthings.data.KnowledgeRepository
import com.shadow.allthings.data.OecdTaxonomy
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * 蛛网采集的真实通道：只把**公开主题关键词**发给中文维基的公开检索 / 摘要接口，
 * 不携带任何本地路径、源码、设备标识或沙盘数据。
 */
class WikipediaCollector(
    private val client: OkHttpClient = defaultClient(),
    private val lang: String = "zh"
) : TopicCollector {

    override fun collect(topic: String): CollectedPage? {
        val searchUrl = "https://$lang.wikipedia.org/w/api.php"
            .toHttpUrlOrNull()
            ?.newBuilder()
            ?.addQueryParameter("action", "query")
            ?.addQueryParameter("list", "search")
            ?.addQueryParameter("srsearch", topic)
            ?.addQueryParameter("srlimit", "1")
            ?.addQueryParameter("format", "json")
            ?.addQueryParameter("utf8", "1")
            ?.build()
            ?: return null
        val searchBody = fetch(searchUrl.toString()) ?: return null
        val title = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("WebCollectors") {
            JSONObject(searchBody)
                .optJSONObject("query")
                ?.optJSONArray("search")
                ?.optJSONObject(0)
                ?.optString("title")
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: return null

        val summaryUrl = "https://$lang.wikipedia.org/api/rest_v1/page/summary/" +
            URLEncoder.encode(title, "UTF-8")
        val summaryBody = fetch(summaryUrl) ?: return null
        val json = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("WebCollectors") { JSONObject(summaryBody) }.getOrNull() ?: return null
        val extract = json.optString("extract").trim()
        if (extract.length < 40) return null
        val pageUrl = json.optJSONObject("content_urls")
            ?.optJSONObject("desktop")
            ?.optString("page")
            .orEmpty()
        return CollectedPage(
            topic = topic,
            url = pageUrl.ifBlank { summaryUrl },
            title = title,
            text = extract,
            channel = "wikipedia-rest",
            verifyUrl = summaryUrl
        )
    }

    private fun fetch(url: String): String? = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("WebCollectors") {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "ShadowOfAllThings/1.9 (knowledge-distill; contact: local-only)")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@use null
            response.body?.string()
        }
    }.getOrNull()

    companion object {
        fun defaultClient(): OkHttpClient = com.shadow.allthings.security.LanOnlyPolicy.install(
            OkHttpClient.Builder()
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .callTimeout(15, TimeUnit.SECONDS)
        ).build()
    }
}

/**
 * ShadowLab 真机复核：在设备上二次取回同一来源，比较正文指纹，并校验来源域名。
 * 任何一步不成立都返回 NOT_VERIFIED，绝不凭"看起来像"就放行。
 */
class ShadowLabVerifier(
    private val client: OkHttpClient = WikipediaCollector.defaultClient(),
    private val fetch: (String) -> String? = { url -> fetchText(client, url) }
) : LabVerifier {

    override fun verify(page: CollectedPage): LabVerdict {
        if (page.url.isBlank()) return LabVerdict.notVerified("缺少可复核来源")
        if (!OecdTaxonomy.isAuthoritativeSource(page.url)) {
            return LabVerdict.notVerified("来源不在权威白名单：${page.url.take(80)}")
        }
        val source = page.verifyUrl.ifBlank { page.url }
        val second = fetch(withCacheBuster(source)) ?: return LabVerdict.notVerified("二次取回失败")
        val again = extractText(second)
        if (again.length < 40) return LabVerdict.notVerified("二次取回正文过短")
        val a = fingerprint(page.text)
        val b = fingerprint(again)
        val overlap = if (a.isEmpty() || b.isEmpty()) 0.0 else
            a.intersect(b).size.toDouble() / a.union(b).size.toDouble()
        return if (overlap >= 0.5) {
            LabVerdict.verified("指纹重合 ${(overlap * 100).toInt()}% · 来源 ${hostOf(page.url)}")
        } else {
            LabVerdict.notVerified("两次取回内容不一致（重合 ${(overlap * 100).toInt()}%）")
        }
    }

    private fun withCacheBuster(url: String): String = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("WebCollectors") {
        url.toHttpUrlOrNull()?.newBuilder()?.addQueryParameter("cb", System.nanoTime().toString())
            ?.build()?.toString() ?: url
    }.getOrDefault(url)

    private fun fingerprint(text: String): Set<String> {
        val clean = text.replace(Regex("\\s+"), "")
        if (clean.length < 2) return emptySet()
        return (0 until clean.length - 1).map { clean.substring(it, it + 2) }.toHashSet()
    }

    private fun hostOf(url: String): String =
        Regex("^https?://([^/]+)", RegexOption.IGNORE_CASE).find(url)
            ?.groupValues?.getOrNull(1) ?: ""

    companion object {
        /** 维基 REST 返回 JSON，批量通道取不到时退化为纯文本页。 */
        internal fun extractText(body: String): String = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("WebCollectors") {
            JSONObject(body).optString("extract")
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: body

        internal fun fetchText(client: OkHttpClient, url: String): String? = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("WebCollectors") {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "ShadowOfAllThings/1.9 (lab-verify)")
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                response.body?.string()
            }
        }.getOrNull()
    }
}

/** 生产环境入库出口：写加密库 + 全程审计留痕。 */
class KnowledgeSink(
    private val repo: KnowledgeRepository,
    private val auditSink: (String, String) -> Unit
) : DistillSink {

    override fun exists(library: KnowledgeLibrary, title: String): Boolean =
        repo.exists(library, title)

    override fun store(draft: DistillDraft, verified: Boolean) {
        repo.upsertDistilled(
            library = draft.library,
            title = draft.title,
            content = draft.content,
            stage = draft.stage,
            subTags = draft.subTags,
            tags = draft.subTags.take(3),
            source = draft.source,
            verified = verified,
            authorityChecked = OecdTaxonomy.isAuthoritativeSource(draft.source)
        )
    }

    override fun audit(action: String, detail: String) {
        auditSink(action, detail)
    }
}
