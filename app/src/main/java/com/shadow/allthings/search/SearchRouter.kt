package com.shadow.allthings.search

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class SearchRequest(
    val query: String,
    val language: String = "zh-CN",
    val region: String = "cn-zh",
    val freshness: String = "",
    val limit: Int = 8
)

data class SearchResultItem(
    val title: String,
    val url: String,
    val snippet: String,
    val engine: String,
    val rank: Int = 0,
    val publishedAt: String? = null,
    val fetchedAt: Long = System.currentTimeMillis(),
    val authority: Double = 0.5
)

data class SearchResponse(
    val query: String,
    val results: List<SearchResultItem>,
    val providers: List<String>,
    val failed: List<String> = emptyList(),
    val partial: Boolean = false
)

interface SearchProvider {
    val name: String
    suspend fun search(request: SearchRequest): List<SearchResultItem>
}

/**
 * v2.0 多引擎搜索路由器（零模型）：
 * SearXNG / 官方 API / 权威 API / 影子浏览器 WebView / HTML 兜底 自动并发+容灾。
 */
class SearchRouter(
    private val providers: List<SearchProvider>,
    private val perProviderTimeoutMs: Long = 8000
) {
    companion object {
        fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

        fun defaultClient(): OkHttpClient = com.shadow.allthings.security.LanOnlyPolicy.install(
            OkHttpClient.Builder()
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .followRedirects(true)
        ).build()

        fun defaultProviders(
            searxngUrl: String = "",
            braveKey: String = "",
            tavilyKey: String = "",
            serperKey: String = "",
            googleKey: String = "",
            googleCx: String = "",
            webViewProvider: SearchProvider? = null,
            client: OkHttpClient = defaultClient()
        ): List<SearchProvider> {
            val out = ArrayList<SearchProvider>()
            if (searxngUrl.isNotBlank()) out.add(SearxngProvider(searxngUrl, client))
            if (braveKey.isNotBlank()) out.add(BraveProvider(braveKey, client))
            if (tavilyKey.isNotBlank()) out.add(TavilyProvider(tavilyKey, client))
            if (serperKey.isNotBlank()) out.add(SerperProvider(serperKey, client))
            if (googleKey.isNotBlank() && googleCx.isNotBlank()) out.add(GoogleCseProvider(googleKey, googleCx, client))
            out.add(WikipediaProvider(client))
            out.add(GitHubProvider(client))
            if (webViewProvider != null) out.add(webViewProvider)
            out.add(HtmlFallbackProvider(client))
            return out
        }

        fun dedupeAndRank(items: List<SearchResultItem>, limit: Int): List<SearchResultItem> {
            // P2-22：limit <= 0 直接空列表（绝不因 take(负数) 抛异常或返回全量）
            if (limit <= 0) return emptyList()
            val byUrl = LinkedHashMap<String, SearchResultItem>()
            var rank = 0
            for (it in items.sortedByDescending { it.authority }) {
                // 危险协议直接丢弃
                if (!isSafeLink(it.url)) continue
                // 保留 path 大小写（很多站点 path 大小写敏感），只剥 #fragment 与末尾斜杠
                val key = it.url.trim().substringBefore('#').trimEnd('/')
                if (key.isBlank()) continue
                val old = byUrl[key]
                if (old == null) {
                    byUrl[key] = it.copy(url = key, rank = rank++)
                } else if (it.snippet.length > old.snippet.length) {
                    byUrl[key] = old.copy(snippet = it.snippet, authority = maxOf(old.authority, it.authority))
                }
            }
            return byUrl.values.sortedWith(
                compareByDescending<SearchResultItem> { it.authority }.thenBy { it.rank }
            ).take(limit)
        }

        /** P2-22：只允许 http/https，拒绝 javascript: / data: / file: 等危险协议。 */
        fun isSafeLink(url: String): Boolean {
            val scheme = url.trim().substringBefore("://", "").lowercase()
            return scheme == "http" || scheme == "https"
        }

        /** P2-22：权威域名打分——URI 取纯 host + 严格点边界。 */
        fun authorityOf(url: String): Double {
            if (!isSafeLink(url)) return 0.1
            val host = com.shadow.allthings.data.AuthorityPolicy.hostOf(url) ?: return 0.3
            val d = host.removePrefix("www.")
            return when {
                d == "gov.cn" || d.endsWith(".gov.cn") || d == "gov" || d.endsWith(".gov") -> 0.98
                d == "edu.cn" || d.endsWith(".edu.cn") || d == "edu" || d.endsWith(".edu") -> 0.95
                d == "ac.cn" || d.endsWith(".ac.cn") -> 0.94
                d == "wikipedia.org" || d.endsWith(".wikipedia.org") ||
                    d == "wikidata.org" || d.endsWith(".wikidata.org") -> 0.9
                d == "github.com" || d.endsWith(".github.com") ||
                    d == "arxiv.org" || d.endsWith(".arxiv.org") -> 0.85
                d == "zhihu.com" || d.endsWith(".zhihu.com") ||
                    d == "stackoverflow.com" || d.endsWith(".stackoverflow.com") -> 0.7
                else -> 0.55
            }
        }
    }

    suspend fun search(request: SearchRequest): SearchResponse = coroutineScope {
        // 前置脱敏：任何引擎（含 SearXNG / 官方 API / WebView）都只收到脱敏后的检索词
        val safeRequest = request.copy(
            query = com.shadow.allthings.core.Redactor.redact(request.query)
        )
        val okProviders = ArrayList<String>()
        val failed = ArrayList<String>()
        val all = ArrayList<SearchResultItem>()
        // P2-22：多引擎并发 + 每源真实超时中断（慢源不会拖住整条链路）
        val jobs = providers.map { provider ->
            async(kotlinx.coroutines.Dispatchers.IO) {
                val r = runCatching {
                    withTimeoutOrNull(perProviderTimeoutMs) { provider.search(safeRequest) }
                }.getOrNull()
                Triple(provider.name, r, r != null)
            }
        }
        for ((name, r, ok) in jobs.awaitAll()) {
            if (ok && r != null) {
                okProviders.add(name)
                all.addAll(r)
            } else {
                failed.add(name)
            }
        }
        val ranked = dedupeAndRank(all, request.limit)
        SearchResponse(
            // P2-22：响应里的 query 同样脱敏，避免回显时把手机号等带出去
            query = com.shadow.allthings.core.Redactor.redact(request.query),
            results = ranked,
            providers = okProviders,
            failed = failed,
            partial = ranked.isEmpty() || failed.isNotEmpty()
        )
    }
}

class SearxngProvider(
    private val baseUrl: String,
    private val client: OkHttpClient
) : SearchProvider {
    override val name: String = "SearXNG"
    override suspend fun search(request: SearchRequest): List<SearchResultItem> {
        val url = baseUrl.trimEnd('/') + "/search?q=" + SearchRouter.enc(request.query) +
            "&format=json&language=" + SearchRouter.enc(request.language) +
            "&pageno=1"
        val body = httpGet(client, url) ?: return emptyList()
        val arr = JSONObject(body).optJSONArray("results") ?: return emptyList()
        val out = ArrayList<SearchResultItem>()
        for (i in 0 until minOf(arr.length(), request.limit)) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(
                SearchResultItem(
                    title = o.optString("title"),
                    url = o.optString("url"),
                    snippet = o.optString("content"),
                    engine = "SearXNG",
                    rank = i + 1,
                    publishedAt = o.optString("publishedDate").takeIf { it.isNotBlank() },
                    authority = authorityOf(o.optString("url"))
                )
            )
        }
        return out
    }
}

class BraveProvider(private val apiKey: String, private val client: OkHttpClient) : SearchProvider {
    override val name: String = "Brave"
    override suspend fun search(request: SearchRequest): List<SearchResultItem> {
        val url = "https://api.search.brave.com/res/v1/web/search?q=" + SearchRouter.enc(request.query) +
            "&count=" + request.limit + "&search_lang=" + SearchRouter.enc(request.language)
        val body = httpGet(client, url, mapOf("X-Subscription-Token" to apiKey, "Accept" to "application/json")) ?: return emptyList()
        val arr = JSONObject(body).optJSONObject("web")?.optJSONArray("results") ?: return emptyList()
        val out = ArrayList<SearchResultItem>()
        for (i in 0 until minOf(arr.length(), request.limit)) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(SearchResultItem(o.optString("title"), o.optString("url"), o.optString("description"), name, i + 1,
                o.optString("age").takeIf { it.isNotBlank() }, authority = authorityOf(o.optString("url"))))
        }
        return out
    }
}

class TavilyProvider(private val apiKey: String, private val client: OkHttpClient) : SearchProvider {
    override val name: String = "Tavily"
    override suspend fun search(request: SearchRequest): List<SearchResultItem> {
        val payload = JSONObject().put("api_key", apiKey).put("query", request.query)
            .put("search_depth", "basic").put("max_results", request.limit)
        val body = postJson(client, "https://api.tavily.com/search", payload.toString(), emptyMap()) ?: return emptyList()
        val arr = JSONObject(body).optJSONArray("results") ?: return emptyList()
        val out = ArrayList<SearchResultItem>()
        for (i in 0 until minOf(arr.length(), request.limit)) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(SearchResultItem(o.optString("title"), o.optString("url"), o.optString("content"), name, i + 1,
                authority = authorityOf(o.optString("url"))))
        }
        return out
    }
}

class SerperProvider(private val apiKey: String, private val client: OkHttpClient) : SearchProvider {
    override val name: String = "Serper"
    override suspend fun search(request: SearchRequest): List<SearchResultItem> {
        val payload = JSONObject().put("q", request.query).put("gl", request.region).put("hl", request.language)
        val body = postJson(client, "https://google.serper.dev/search", payload.toString(),
            mapOf("X-API-KEY" to apiKey)) ?: return emptyList()
        val arr = JSONObject(body).optJSONArray("organic") ?: return emptyList()
        val out = ArrayList<SearchResultItem>()
        for (i in 0 until minOf(arr.length(), request.limit)) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(SearchResultItem(o.optString("title"), o.optString("link"), o.optString("snippet"), name, i + 1,
                authority = authorityOf(o.optString("link"))))
        }
        return out
    }
}

class GoogleCseProvider(private val apiKey: String, private val cx: String, private val client: OkHttpClient) : SearchProvider {
    override val name: String = "GoogleCSE"
    override suspend fun search(request: SearchRequest): List<SearchResultItem> {
        val url = "https://www.googleapis.com/customsearch/v1?key=" + SearchRouter.enc(apiKey) +
            "&cx=" + SearchRouter.enc(cx) + "&q=" + SearchRouter.enc(request.query) + "&num=" + request.limit.coerceAtMost(10)
        val body = httpGet(client, url) ?: return emptyList()
        val arr = JSONObject(body).optJSONArray("items") ?: return emptyList()
        val out = ArrayList<SearchResultItem>()
        for (i in 0 until minOf(arr.length(), request.limit)) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(SearchResultItem(o.optString("title"), o.optString("link"), o.optString("snippet"), name, i + 1,
                authority = authorityOf(o.optString("link"))))
        }
        return out
    }
}

class WikipediaProvider(private val client: OkHttpClient) : SearchProvider {
    override val name: String = "Wikipedia"
    override suspend fun search(request: SearchRequest): List<SearchResultItem> {
        val lang = if (request.language.startsWith("zh")) "zh" else "en"
        val url = "https://$lang.wikipedia.org/w/api.php?action=query&list=search&srsearch=" +
            SearchRouter.enc(request.query) + "&format=json&utf8=1&srlimit=" + request.limit
        val body = httpGet(client, url) ?: return emptyList()
        val arr = JSONObject(body).optJSONObject("query")?.optJSONArray("search") ?: return emptyList()
        val out = ArrayList<SearchResultItem>()
        for (i in 0 until minOf(arr.length(), request.limit)) {
            val o = arr.optJSONObject(i) ?: continue
            val title = o.optString("title")
            out.add(SearchResultItem(
                title,
                "https://$lang.wikipedia.org/wiki/" + SearchRouter.enc(title.replace(' ', '_')),
                o.optString("snippet").replace(Regex("<[^>]+>"), ""),
                name, i + 1, authority = 0.9
            ))
        }
        return out
    }
}

class GitHubProvider(private val client: OkHttpClient) : SearchProvider {
    override val name: String = "GitHub"
    override suspend fun search(request: SearchRequest): List<SearchResultItem> {
        val url = "https://api.github.com/search/repositories?q=" + SearchRouter.enc(request.query) +
            "&per_page=" + request.limit
        val body = httpGet(client, url, mapOf("Accept" to "application/vnd.github+json")) ?: return emptyList()
        val arr = JSONObject(body).optJSONArray("items") ?: return emptyList()
        val out = ArrayList<SearchResultItem>()
        for (i in 0 until minOf(arr.length(), request.limit)) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(SearchResultItem(o.optString("full_name"), o.optString("html_url"), o.optString("description"), name, i + 1, authority = 0.8))
        }
        return out
    }
}

/** 无配置时的 HTMl 兜底（非主通道；WebView 不可用时才走这里）。 */
class HtmlFallbackProvider(private val client: OkHttpClient) : SearchProvider {
    override val name: String = "HTML-Fallback"
    override suspend fun search(request: SearchRequest): List<SearchResultItem> {
        val url = "https://html.duckduckgo.com/html/?q=" + SearchRouter.enc(request.query)
        val html = httpGet(client, url) ?: return emptyList()
        val out = ArrayList<SearchResultItem>()
        Regex("<a[^>]*class=\"result__a\"[^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>", RegexOption.DOT_MATCHES_ALL)
            .findAll(html).take(request.limit).forEachIndexed { i, m ->
                val title = strip(m.groupValues[2])
                val link = m.groupValues[1].replace("&amp;", "&")
                if (title.isNotBlank() && link.startsWith("http")) {
                    out.add(SearchResultItem(title, link, "", name, i + 1, authority = 0.4))
                }
            }
        return out
    }

    private fun strip(s: String): String = s.replace(Regex("<[^>]+>"), "").replace("&amp;", "&").trim()
}

private fun authorityOf(url: String): Double = SearchRouter.authorityOf(url)

private fun httpGet(client: OkHttpClient, url: String, headers: Map<String, String> = emptyMap()): String? =
    runCatching {
        val b = Request.Builder().url(url)
            .header("User-Agent", "ShadowOfAllThings/2.0.0 (Android; Research)")
            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
        headers.forEach { (k, v) -> b.header(k, v) }
        client.newCall(b.build()).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            resp.body?.string()?.take(300_000)
        }
    }.getOrNull()

private fun postJson(client: OkHttpClient, url: String, json: String, headers: Map<String, String>): String? =
    runCatching {
        val b = Request.Builder().url(url)
            .header("User-Agent", "ShadowOfAllThings/2.0.0")
            .header("Content-Type", "application/json")
        headers.forEach { (k, v) -> b.header(k, v) }
        val body = json.toRequestBody("application/json".toMediaType())
        client.newCall(b.post(body).build()).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            resp.body?.string()?.take(300_000)
        }
    }.getOrNull()
