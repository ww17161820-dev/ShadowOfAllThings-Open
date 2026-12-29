package com.shadow.allthings.model

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** 推理端运行时配置，全部来自设置页，代码里不固化任何地址。 */
data class ModelConfig(
    val enabled: Boolean = false,
    val baseUrl: String = "",
    val apiKey: String = "",
    val model: String = "qwen0.6b",
    val maxTokens: Int = 600,
    val timeoutMs: Int = 20_000
) {
    fun cacheKey(): String = "$baseUrl|$model|$timeoutMs"
}

data class ChatRequest(
    val system: String,
    val user: String,
    val temperature: Double = 0.3,
    val maxTokens: Int = 600
)

/** 推理端抽象：真机可接端侧 llama.cpp/MNN 的 OpenAI 兼容服务，测试可注入假实现。 */
interface ChatRuntime {
    val label: String
    fun complete(request: ChatRequest): String
    fun stream(request: ChatRequest, onDelta: (String) -> Unit, isCancelled: () -> Boolean): String
}

/**
 * OpenAI 兼容 /chat/completions 客户端（支持流式 SSE）。
 *
 * 之所以走这个协议：端侧 llama.cpp `llama-server`、MNN、ollama 以及用户自建网关都提供同一接口，
 * 换推理内核不需要改 App 代码；云端与端侧共用同一实现，但默认只连本机/局域网地址。
 */
class OpenAiCompatibleRuntime(
    private val baseUrl: String,
    private val apiKey: String,
    private val model: String,
    private val timeoutMs: Int = 20_000,
    client: OkHttpClient? = null
) : ChatRuntime {

    override val label: String get() = "openai-compatible:$model"

    private val http: OkHttpClient = client ?: OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()

    override fun complete(request: ChatRequest): String {
        val response = http.newCall(buildCall(request, stream = false)).execute()
        response.use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}: ${text.take(160)}")
            val content = JSONObject(text).optJSONArray("choices")
                ?.optJSONObject(0)
                ?.optJSONObject("message")
                ?.optString("content")
                .orEmpty()
            if (content.isBlank()) throw IllegalStateException("模型返回空内容")
            return content
        }
    }

    override fun stream(request: ChatRequest, onDelta: (String) -> Unit, isCancelled: () -> Boolean): String {
        val call = http.newCall(buildCall(request, stream = true))
        val accumulator = StringBuilder()
        call.execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
            val body = resp.body ?: throw IllegalStateException("响应体为空")
            body.byteStream().bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (isCancelled()) break
                    if (!line.startsWith("data:")) continue
                    val payload = line.removePrefix("data:").trim()
                    if (payload.isEmpty() || payload == "[DONE]") continue
                    val delta = runCatching {
                        JSONObject(payload).optJSONArray("choices")
                            ?.optJSONObject(0)
                            ?.optJSONObject("delta")
                            ?.optString("content")
                            .orEmpty()
                    }.getOrDefault("")
                    if (delta.isNotEmpty()) {
                        accumulator.append(delta)
                        onDelta(delta)
                    }
                }
            }
        }
        return accumulator.toString()
    }

    private fun buildCall(request: ChatRequest, stream: Boolean): Request {
        val body = JSONObject().apply {
            put("model", model)
            put("temperature", request.temperature)
            put("max_tokens", request.maxTokens)
            put("stream", stream)
            put("messages", JSONArray().apply {
                if (request.system.isNotBlank()) {
                    put(JSONObject().put("role", "system").put("content", request.system))
                }
                put(JSONObject().put("role", "user").put("content", request.user))
            })
        }.toString()
        val builder = Request.Builder()
            .url(endpointOf(baseUrl))
            .post(body.toRequestBody("application/json".toMediaType()))
        if (apiKey.isNotBlank()) builder.header("Authorization", "Bearer $apiKey")
        return builder.build()
    }

    companion object {
        /** 把用户填的基地址补成完整 /chat/completions 端点。 */
        fun endpointOf(baseUrl: String): String {
            val trimmed = baseUrl.trim().trimEnd('/')
            if (trimmed.isEmpty()) return ""
            if (trimmed.endsWith("/chat/completions")) return trimmed
            if (trimmed.endsWith("/v1")) return "$trimmed/chat/completions"
            return "$trimmed/v1/chat/completions"
        }
    }
}
