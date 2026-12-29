package com.shadow.allthings.search

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * 零服务器、零 API Key 的主力兜底：用隐藏 WebView 真实渲染搜索引擎结果页，
 * 复用【影子浏览器】同一 WebView profile 的 Cookie（若用户登录过则复用；未登录即访客），
 * 通过 JS DOM 抽取结构化结果。遇验证码/风控/超时如实返回空，由 SearchRouter 降级。
 */
class WebViewSearchProvider(private val context: Context) : SearchProvider {
    override val name: String = "ShadowWebView"

    private val engines = listOf(
        "https://www.bing.com/search?q=",
        "https://www.baidu.com/s?wd="
    )

    @SuppressLint("SetJavaScriptEnabled")
    override suspend fun search(request: SearchRequest): List<SearchResultItem> = withContext(Dispatchers.Main) {
        for (base in engines) {
            val items = tryEngine(base, request)
            if (items.isNotEmpty()) return@withContext items
        }
        emptyList()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun tryEngine(base: String, request: SearchRequest): List<SearchResultItem> {
        var web: WebView? = null
        return try {
            web = WebView(context)
            web.settings.javaScriptEnabled = true
            web.settings.domStorageEnabled = true
            web.settings.databaseEnabled = true
            web.settings.loadsImagesAutomatically = false
            web.settings.allowFileAccess = false
            web.settings.allowContentAccess = false
            // 与影子浏览器共享 Cookie 会话；未登录就是访客态
            runCatching {
                CookieManager.getInstance().setAcceptCookie(true)
                CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
            }
            val loaded = CompletableDeferred<Boolean>()
            web.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    if (!loaded.isCompleted) loaded.complete(true)
                }
                override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                    if (!loaded.isCompleted) loaded.complete(false)
                }
            }
            // 前置脱敏：搜索词在进 WebView / 发往搜索引擎前先去掉手机号、证件、银行卡、口令
            val url = base + SearchRouter.enc(
                com.shadow.allthings.core.Redactor.redact(request.query)
            )
            web.loadUrl(url)
            val ok = withTimeoutOrNull(9000) { loaded.await() } ?: false
            if (!ok) return emptyList()
            delay(900)
            val bodyText = evalJs(web, "document.body ? document.body.innerText.slice(0,5000) : ''").unquote()
            if (isChallenge(bodyText)) return emptyList()
            val raw = evalJs(web, extractionScript(request.limit)).unquote()
            parseItems(raw)
        } catch (_: Throwable) {
            emptyList()
        } finally {
            runCatching { web?.stopLoading(); web?.destroy() }
        }
    }

    private fun isChallenge(text: String): Boolean {
        val t = text.lowercase()
        return t.contains("captcha") || t.contains("人机验证") || t.contains("安全验证") ||
            t.contains("verify you are human") || (t.contains("验证码") && t.contains("请完成"))
    }

    private fun extractionScript(limit: Int): String = """
        (function(){
          try {
            var out = [];
            var nodes = document.querySelectorAll('li.b_algo, div.result, div.c-container');
            for (var i = 0; i < nodes.length && out.length < $limit; i++) {
              var box = nodes[i];
              var a = box.querySelector('h2 a, h3 a, a');
              if (!a) continue;
              var url = a.href || '';
              var title = (a.innerText || '').trim();
              if (!url || !title) continue;
              var p = box.querySelector('.b_caption p, .c-abstract, .content-right_8Zs40, p');
              var snip = p ? (p.innerText || '').trim() : '';
              out.push({title: title, url: url, snippet: snip});
            }
            return JSON.stringify(out);
          } catch(e) { return '[]'; }
        })();
    """.trimIndent()

    private fun parseItems(raw: String): List<SearchResultItem> {
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val out = ArrayList<SearchResultItem>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val url = o.optString("url")
            val title = o.optString("title")
            if (title.isBlank() || !url.startsWith("http")) continue
            out.add(SearchResultItem(
                title = title,
                url = url,
                snippet = o.optString("snippet"),
                engine = name,
                rank = out.size + 1,
                authority = if (url.contains("baike.baidu.com") || url.contains("wikipedia.org")) 0.8 else 0.55
            ))
        }
        return out
    }

    private suspend fun evalJs(web: WebView, js: String): String = suspendCancellableCoroutine { cont ->
        try {
            web.evaluateJavascript(js) { value -> if (cont.isActive) cont.resume(value ?: "null") }
        } catch (e: Throwable) {
            if (cont.isActive) cont.resume("null")
        }
    }

    private fun String.unquote(): String {
        val t = trim()
        if (t.length >= 2 && t.startsWith("\"") && t.endsWith("\"")) {
            return runCatching { org.json.JSONTokener(t).nextValue() as? String ?: t }.getOrDefault(t)
        }
        return t
    }
}
