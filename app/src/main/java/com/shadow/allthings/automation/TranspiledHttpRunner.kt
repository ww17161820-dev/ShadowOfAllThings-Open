package com.shadow.allthings.automation

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/** 一次转译执行的真实回执：成功就带正文，失败就带原因，不返回空壳。 */
data class TranspiledRunResult(
    val ok: Boolean,
    val code: String,
    val detail: String,
    val elapsedMs: Long
) {
    fun render(): String =
        if (ok) "成功（$code，${elapsedMs}ms）：${detail.take(320)}"
        else "失败（$code，${elapsedMs}ms）：$detail"
}

/**
 * 转译结果执行器：把 [HttpCallSpec] 真的发出去，拿回真实响应。
 *
 * 边界：
 * · 只执行 [MobileCommandTranspiler] 判定可转译的规格（method 仅 GET/POST，host 已在白名单）；
 * · 超时 8s、只读 256KB，避免被超大响应拖死；
 * · 网络不可用、HTTP 非 2xx、响应为空，全部如实返回失败原因，绝不伪造成功。
 */
object TranspiledHttpRunner {

    private const val MAX_BYTES = 256 * 1024

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .build()
    }

    fun run(spec: HttpCallSpec): TranspiledRunResult {
        if (spec.method != "GET" && spec.method != "POST") {
            return TranspiledRunResult(false, "METHOD_NOT_ALLOWED", "只允许 GET/POST，实际 ${spec.method}", 0)
        }
        if (!spec.url.startsWith("https://")) {
            return TranspiledRunResult(false, "INSECURE_URL", "只执行 https 只读接口", 0)
        }
        val started = System.currentTimeMillis()
        return try {
            val builder = Request.Builder().url(spec.url)
            spec.headers.forEach { (key, value) -> builder.header(key, value) }
            val body = if (spec.method == "POST") {
                (spec.body ?: "").toRequestBody("application/json".toMediaType())
            } else null
            val request = if (body == null) builder.get().build() else builder.post(body).build()
            client.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty().take(MAX_BYTES)
                val elapsed = System.currentTimeMillis() - started
                if (!response.isSuccessful) {
                    TranspiledRunResult(false, "HTTP_${response.code}", text.take(200).ifBlank { "响应体为空" }, elapsed)
                } else if (text.isBlank()) {
                    TranspiledRunResult(false, "EMPTY_BODY", "接口返回 2xx 但正文为空", elapsed)
                } else {
                    TranspiledRunResult(true, "HTTP_${response.code}", text, elapsed)
                }
            }
        } catch (t: Throwable) {
            TranspiledRunResult(
                false,
                "NETWORK_ERROR",
                "${t.javaClass.simpleName}：${t.message.orEmpty().take(120)}（本机可能离线或域名不可达）",
                System.currentTimeMillis() - started
            )
        }
    }

    /** 从候选技能卡里挑第一张可转译的并真实执行；没有可转译卡就如实说明。 */
    fun runFirstRunnable(items: List<Pair<String, String>>): Pair<String, TranspiledRunResult> {
        items.forEach { (name, body) ->
            val outcome = MobileCommandTranspiler.transpile(body)
            if (outcome is TranspileOutcome.Executable) {
                return name to run(outcome.call)
            }
        }
        return "无可转译技能卡" to TranspiledRunResult(
            false,
            "NO_TRANSPILABLE_CARD",
            "本次检索到的 ${items.size} 张卡都属于「资料」：正文含本机副作用、需鉴权或不含只读接口",
            0
        )
    }
}
