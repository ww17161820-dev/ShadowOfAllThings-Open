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

    /** 重型模型常驻内存上限：单部 8 GB 运存手机给模型留 1.2 GB，其余留给系统与 UI。 */
    const val HEAVY_MODEL_RESIDENT_LIMIT_MB = 1_200

    /** 慢思考大脑：v5.1.3 起基座换成谷歌 Gemma 3 1B（GGUF Q4_K_M，≤950MB），全量封入 APK。 */
    val qwen06b = ModelSpec(
        id = "gemma3-1b-gguf-q4km",
        displayName = "Gemma 3 1B（GGUF Q4_K_M，专属大脑）",
        parameters = "1B",
        quantization = "Q4_K_M",
        residentMb = 900,
        fileName = "shadow-wanbo-gemma.gguf",
        format = "gguf",
        licenseNote = "Gemma Terms of Use（以 google/gemma-3-1b-it 发布页为准）"
    )

    /** 小脑：超轻量端侧视觉检测引擎，常驻 < 80 MB。 */
    val visionYoloNano = ModelSpec(
        id = "yolo-nano-onnx-int8",
        displayName = "YOLO-nano（ONNX INT8，毫秒级视觉反射）",
        parameters = "nano",
        quantization = "INT8",
        residentMb = 78,
        fileName = "yolo-nano-int8.onnx",
        format = "onnx",
        licenseNote = "以官方发布页许可证为准"
    )

    val allowlist: List<ModelSpec> = listOf(qwen06b, visionYoloNano)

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
     * 联网能力只用于搜网页/抓取/下载，模型推理必须走 APK 内封存的 Gemma 权重（fd mmap）。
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
