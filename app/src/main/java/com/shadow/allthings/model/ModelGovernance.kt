package com.shadow.allthings.model

/**
 * 端侧模型治理（fail-closed 白名单）。
 *
 * 铁律：
 * 1. 只有登记在 [allowlist] 里的模型才允许下载 / 加载 / 推理，未登记一律拒绝；
 * 2. 权重永不进 APK：一律外置按需下载，下载前必须固定 SHA-256，下载后逐字节校验；
 * 3. 8 GB 运存：同一时刻只允许一个重型模型常驻，常驻预算见 [HEAVY_MODEL_RESIDENT_LIMIT_MB]；
 * 4. 仓库内不固化任何第三方直链，下载地址由用户在设置页填入官方发布页地址。
 */
data class ModelSpec(
    val id: String,
    val displayName: String,
    val parameters: String,
    val quantization: String,
    /** 常驻内存估算（MB），用于 OOM 预算判断。 */
    val residentMb: Int,
    /** 落地文件名（位于应用私有目录 models/ 下）。 */
    val fileName: String,
    /** 权重格式，如 gguf / onnx。 */
    val format: String,
    val licenseNote: String
)

enum class ModelUse { DOWNLOAD, LOAD, INFER }

data class ModelDecision(
    val allowed: Boolean,
    val code: String,
    val reason: String,
    val spec: ModelSpec? = null
) {
    companion object {
        fun allow(spec: ModelSpec): ModelDecision = ModelDecision(true, "ALLOW", "", spec)
        fun deny(code: String, reason: String): ModelDecision = ModelDecision(false, code, reason)
    }
}

object ModelGovernance {

    /** 重型模型常驻内存上限：8 GB 运存手机给 Google Gemma 4 E2B 多模态主力留 3.8 GB，其余留给系统与 UI。 */
    const val HEAVY_MODEL_RESIDENT_LIMIT_MB = 3_800

    /** 单一多模态模型大脑：Google Gemma 4 E2B IT（2026 官方旗舰），文本对话与看图说话共用同一套权重。 */
    val qwen06b = ModelSpec(
        id = "gemma4-e2b-multimodal",
        displayName = "Gemma 4 E2B IT（GGUF Q4_0 + mmproj Q8_0，2026 Google 多模态统一大脑）",
        parameters = "E2B",
        quantization = "Q4_0",
        residentMb = 3_200,
        fileName = "shadow-gemma4-e2b.gguf",
        format = "gguf",
        licenseNote = "Apache-2.0（google/gemma-4-E2B-it，ggml-org 官方量化）"
    )

    /** 视觉投影编码器：与 Gemma 4 多模态大脑配套，看图说话时加载。 */
    val smolVlm256m = ModelSpec(
        id = "gemma4-e2b-mmproj",
        displayName = "Gemma 4 E2B 视觉投影（mmproj Q8_0）",
        parameters = "E2B-mmproj",
        quantization = "Q8_0",
        residentMb = 560,
        fileName = "shadow-gemma4-mmproj.gguf",
        format = "gguf",
        licenseNote = "Apache-2.0（google/gemma-4-E2B-it，ggml-org 官方量化）"
    )

    /** 小脑：超轻量端侧目标检测引擎，常驻 < 80 MB。 */
    val visionYoloNano = ModelSpec(
        id = "yolo26n-onnx",
        displayName = "YOLO26n（ONNX INT8，2026 毫秒级目标检测）",
        parameters = "nano",
        quantization = "INT8",
        residentMb = 28,
        fileName = "shadow-yolo26n.onnx",
        format = "onnx",
        licenseNote = "AGPL-3.0 / Ultralytics（YOLO26n 官方导出）"
    )

    /** 离线中文 OCR 检测/识别、语音识别、语义向量：均为官方成品权重，哈希锁封包。 */
    val localModelMatrix: List<ModelSpec> = listOf(
        ModelSpec("pp-ocrv5-det", "PP-OCRv5 Mobile 文字检测", "mobile", "FP32", 32, "shadow-ocrv5-det.onnx", "onnx", "Apache-2.0（PaddlePaddle）"),
        ModelSpec("pp-ocrv5-rec", "PP-OCRv5 Mobile 文字识别", "mobile", "FP32", 96, "shadow-ocrv5-rec.onnx", "onnx", "Apache-2.0（PaddlePaddle）"),
        ModelSpec("whisper-tiny-enc", "Whisper Tiny 语音编码器", "tiny", "INT8", 32, "shadow-whisper-enc.onnx", "onnx", "MIT（OpenAI）"),
        ModelSpec("whisper-tiny-dec", "Whisper Tiny 语音解码器", "tiny", "INT8", 96, "shadow-whisper-dec.onnx", "onnx", "MIT（OpenAI）"),
        ModelSpec("bge-small-zh", "BGE Small ZH 中文语义向量", "small", "INT8", 64, "shadow-bge-zh.onnx", "onnx", "MIT（BAAI）")
    )

    val allowlist: List<ModelSpec> = listOf(qwen06b, smolVlm256m, visionYoloNano) + localModelMatrix

    fun spec(id: String): ModelSpec? = allowlist.firstOrNull { it.id == id }

    fun isSha256(value: String): Boolean = value.length == 64 && value.all { it in "0123456789abcdefABCDEF" }

    /**
     * 下载门禁：白名单 + 地址非空 + 已固定 64 位 SHA-256，三条缺一即拒。
     * 不提供“无哈希直下”的旁路，避免把未校验权重装进手机。
     */
    fun authorizeDownload(id: String, url: String, pinnedSha256: String): ModelDecision {
        val spec = spec(id) ?: return ModelDecision.deny("MODEL_NOT_WHITELISTED", "模型 $id 不在白名单，拒绝下载")
        if (url.isBlank()) return ModelDecision.deny("URL_MISSING", "未填写 ${spec.displayName} 的官方下载地址")
        if (!url.startsWith("https://") && !url.startsWith("http://")) {
            return ModelDecision.deny("URL_INVALID", "下载地址必须是 http(s)")
        }
        if (!isSha256(pinnedSha256)) {
            return ModelDecision.deny("HASH_NOT_PINNED", "未固定 64 位 SHA-256，拒绝下载未校验权重")
        }
        return ModelDecision.allow(spec)
    }

    /** 加载门禁：白名单 + 权重文件真实存在 + 不与其它重型模型同时常驻。 */
    fun authorizeLoad(id: String, fileExists: Boolean, residentMbNow: Int): ModelDecision {
        val spec = spec(id) ?: return ModelDecision.deny("MODEL_NOT_WHITELISTED", "模型 $id 不在白名单，拒绝加载")
        if (!fileExists) return ModelDecision.deny("WEIGHT_MISSING", "${spec.displayName} 权重未下载")
        if (residentMbNow > 0) {
            return ModelDecision.deny("HEAVY_MODEL_BUSY", "已有重型模型常驻（${residentMbNow}MB），先卸载再加载")
        }
        if (spec.residentMb > HEAVY_MODEL_RESIDENT_LIMIT_MB) {
            return ModelDecision.deny("MEMORY_BUDGET", "${spec.displayName} 需 ${spec.residentMb}MB，超过单模型预算")
        }
        return ModelDecision.allow(spec)
    }

    /**
     * 推理门禁：纯单机铁律——只允许本机回环的端侧推理服务，绝不接云端大模型 API。
     * 联网能力只用于搜网页/抓取/下载，模型推理必须走本机 Gemma 4 E2B 多模态权重（llama.cpp + mtmd 本机内核）。
     */
    fun authorizeInfer(baseUrl: String, enabled: Boolean): ModelDecision {
        if (!enabled) return ModelDecision.deny("MODEL_DISABLED", "模型大脑未启用，走本地规则大脑")
        if (baseUrl.isBlank()) return ModelDecision.deny("ENDPOINT_MISSING", "未配置推理端地址，走本地规则大脑")
        val ok = baseUrl.startsWith("http://") || baseUrl.startsWith("https://")
        if (!ok) return ModelDecision.deny("ENDPOINT_INVALID", "推理端地址必须是 http(s)")
        val host = baseUrl.substringAfter("://").substringBefore('/').substringBeforeLast(':')
            .trim('[', ']').lowercase()
        val loopback = host == "127.0.0.1" || host == "localhost" || host == "::1" || host == "0:0:0:0:0:0:0:1"
        if (!loopback) return ModelDecision.deny("CLOUD_MODEL_FORBIDDEN", "云端/局域网模型端点被禁用，只允许本机回环端侧推理")
        val spec = qwen06b
        return ModelDecision.allow(spec)
    }
}
