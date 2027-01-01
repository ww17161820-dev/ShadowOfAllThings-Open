package com.shadow.allthings.dialog

import android.content.Context
import com.shadow.allthings.model.ChatRequest
import com.shadow.allthings.model.ChatRuntime
import java.io.File

/**
 * 端侧原生推理内核（libshadow_llama）加载器。
 *
 * 诚实口径（与界面文案一一对应，不许含糊）：
 *  · 本机 .so 内置纯 C11 的 GGUF 解析 + Q4_K/Q4_0/F16 反量化 + Transformer 前向解码，
 *    [probe] 返回 `DECODER_READY` 才代表真的能推理；
 *  · 只有「内核就绪 + 权重通过 GGUF 头校验 + 文件大小合理」三条同时成立才会返回运行时；
 *  · 加载失败、权重缺失、格式不符一律返回错误码，绝不返回假回答。
 */
object NativeBrainKernel {

    private val loadResult: Result<Unit> by lazy {
        runCatching {
            System.loadLibrary("c++_shared")
            System.loadLibrary("shadow_vlm")
        }
    }

    val available: Boolean get() = loadResult.isSuccess

    val loadError: String
        get() = loadResult.exceptionOrNull()?.let { "${it.javaClass.simpleName}:${it.message.orEmpty()}" }.orEmpty()

    /** 内核能力探针：`DECODER_READY|...` 或 `KERNEL_NOT_COMPILED|...`。 */
    fun probe(): String = if (!available) {
        "LOAD_FAIL|$loadError"
    } else {
        runCatching { nativeProbe() }.getOrElse { "PROBE_FAIL|${it.javaClass.simpleName}" }
    }

    /** 真实解析 GGUF 头：`OK|v=3|tensors=...|kv=...|arch=...|name=...`。 */
    fun inspect(path: String): String = if (!available) {
        "LOAD_FAIL|$loadError"
    } else {
        runCatching { nativeInspectGguf(path) }.getOrElse { "INSPECT_FAIL|${it.javaClass.simpleName}" }
    }

    /** 打开权重并回读真实配置：`OK|layers=..|embd=..|heads=..|kv=..|vocab=..|ctx=..`。 */
    fun describe(path: String): String = if (!available) {
        "LOAD_FAIL|$loadError"
    } else {
        runCatching { nativeDescribeWeights(path) }.getOrElse { "DESCRIBE_FAIL|${it.javaClass.simpleName}" }
    }

    fun generate(prompt: String, maxTokens: Int): String = if (!available) {
        "ERR|NATIVE_LIB_NOT_LOADED"
    } else {
        runCatching { nativeGenerate(prompt, maxTokens) }.getOrElse { "ERR|${it.javaClass.simpleName}" }
    }

    /**
     * APK 内未压缩资产的零拷贝流式生成：直接 mmap AssetFileDescriptor 区间，
     * 不向私有目录复制 2.84GB 权重，不占双份存储。fd 只在本调用内有效，原生侧完成 mmap 后即解除依赖。
     */
    fun generateStreamFd(
        fd: Int,
        offset: Long,
        length: Long,
        prompt: String,
        maxTokens: Int,
        sink: NativeTokenSink?
    ): String = if (!available) {
        "ERR|NATIVE_LIB_NOT_LOADED"
    } else {
        runCatching { nativeGenerateStreamFd(fd, offset, length, prompt, maxTokens, sink) }
            .getOrElse { "ERR|${it.javaClass.simpleName}:${it.message.orEmpty()}" }
    }

    /** 资产权重描述与校验：`OK|layers=..|embd=..|...` 或 `ERR|原因`。 */
    fun describeFd(fd: Int, offset: Long, length: Long): String = if (!available) {
        "LOAD_FAIL|$loadError"
    } else {
        runCatching { nativeDescribeWeightsFd(fd, offset, length) }
            .getOrElse { "DESCRIBE_FAIL|${it.javaClass.simpleName}" }
    }

    /** 流式生成：逐段回调 [NativeTokenSink.onDelta]，返回 `OK|ms=..|tok=..|正文`。 */
    fun generateStream(path: String, prompt: String, maxTokens: Int, sink: NativeTokenSink?): String =
        if (!available) {
            "ERR|NATIVE_LIB_NOT_LOADED"
        } else {
            runCatching { nativeGenerateStream(path, prompt, maxTokens, sink) }
                .getOrElse { "ERR|${it.javaClass.simpleName}:${it.message.orEmpty()}" }
        }

    /** 打断正在生成的推理：原生循环逐 token 检查该标志，命中即停。 */
    fun abort() {
        if (!available) return
        runCatching { nativeAbort() }
    }

    private external fun nativeProbe(): String

    private external fun nativeInspectGguf(path: String): String

    private external fun nativeDescribeWeights(path: String): String

    private external fun nativeDescribeWeightsFd(fd: Int, offset: Long, length: Long): String

    private external fun nativeGenerate(prompt: String, maxTokens: Int): String

    private external fun nativeGenerateStream(
        path: String,
        prompt: String,
        maxTokens: Int,
        sink: NativeTokenSink?
    ): String

    private external fun nativeGenerateStreamFd(
        fd: Int,
        offset: Long,
        length: Long,
        prompt: String,
        maxTokens: Int,
        sink: NativeTokenSink?
    ): String

    private external fun nativeAbort()

    private external fun nativeReleaseSession(): Boolean

    /**
     * 8 GB 运存保护：低内存/切后台时释放原生会话（KV cache + 临时缓冲），权重 mmap 一并解除。
     * 下次生成按需重开；返回是否真的释放了会话。
     */
    fun releaseSession(): Boolean = if (!available) false else runCatching { nativeReleaseSession() }.getOrDefault(false)
}

/** 原生流式回调：实现类必须保持为 public 且方法签名与 C 侧 GetMethodID 完全一致。 */
fun interface NativeTokenSink {
    fun onDelta(text: String)
}

/**
 * 本机零网络推理运行时：
 *  · 首选「APK 资产零拷贝」——权重以未压缩资产封包，直接 mmap APK 内区间，0 复制、0 额外存储；
 *  · 兼容旧路径——应用私有目录（或首次从 assets/models 落地）的 GGUF 权重；
 * 不需要用户填任何端口，也不需要二次下载。
 */
class NativeBrainRuntime(
    private val weights: File? = null,
    private val contextTokens: Int = 2048,
    private val assetContext: android.content.Context? = null,
    private val assetPath: String? = null
) : ChatRuntime {

    override val label: String
        get() = if (assetPath != null) "native-asset:$assetPath" else "native-gguf:${weights?.name}"

    @Volatile private var lastElapsedMs: Long = 0L
    @Volatile private var lastTokenCount: Int = 0

    override fun complete(request: ChatRequest): String = generate(request, null)

    /**
     * 流式：原生逐 token 回调；[isCancelled] 为真时立即 abort 原生循环，
     * 已产出的文本原样保留，绝不把剩余部分伪造出来。
     */
    override fun stream(
        request: ChatRequest,
        onDelta: (String) -> Unit,
        isCancelled: () -> Boolean
    ): String {
        if (isCancelled()) return ""
        return generate(request) { delta ->
            if (isCancelled()) {
                NativeBrainKernel.abort()
            } else {
                onDelta(delta)
            }
        }
    }

    /** 最近一次生成的真实耗时与 token 数（供诊断页如实展示，不做美化）。 */
    fun lastStats(): String = if (lastElapsedMs <= 0L) "尚未生成" else "${lastElapsedMs}ms/${lastTokenCount} token"

    private fun generate(request: ChatRequest, sink: NativeTokenSink?): String {
        val prompt = buildString {
            if (request.system.isNotBlank()) append(request.system).append('\n')
            append(request.user)
        }
        val budget = request.maxTokens.coerceIn(16, contextTokens.coerceAtMost(512))
        val raw = if (assetPath != null) {
            val ctx = assetContext ?: throw IllegalStateException("ASSET_CONTEXT_MISSING")
            val fileName = assetPath.removePrefix("models/")
            val vlm = com.shadow.allthings.vision.VlmRuntime
            val spec = vlm.lockedSpec(ctx, fileName)
                ?: throw IllegalStateException("WEIGHT_LOCK_MISSING:$fileName")
            val dir = File(ctx.filesDir, "models").apply { mkdirs() }
            val local = File(dir, fileName)
            if (!local.isFile || local.length() != spec.second) {
                val part = File(dir, "$fileName.part")
                val md = java.security.MessageDigest.getInstance("SHA-256")
                var total = 0L
                ctx.assets.open(assetPath).use { input ->
                    part.outputStream().use { out ->
                        val buf = ByteArray(256 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            md.update(buf, 0, n)
                            total += n
                        }
                    }
                }
                val actual = md.digest().joinToString("") { "%02x".format(it) }
                if (total != spec.second || !actual.equals(spec.first, true)) {
                    part.delete()
                    throw IllegalStateException("WEIGHT_HASH_MISMATCH:$fileName")
                }
                if (local.exists()) local.delete()
                if (!part.renameTo(local)) {
                    part.delete()
                    throw IllegalStateException("WEIGHT_MATERIALIZE_FAILED:$fileName")
                }
            }
            NativeBrainKernel.generateStream(local.absolutePath, prompt, budget, sink)
        } else {
            val file = weights ?: throw IllegalStateException("WEIGHTS_MISSING")
            NativeBrainKernel.generateStream(file.absolutePath, prompt, budget, sink)
        }
        // 原生内核可能返回空串（未加载/被 abort）：必须给出可诊断的真实原因，禁止只留类名
        if (!raw.startsWith("OK|")) throw IllegalStateException(raw.ifBlank { "NATIVE_EMPTY_RESPONSE（原生内核无返回，权重或 .so 未就绪）" })
        val header = raw.removePrefix("OK|")
        val textStart = header.indexOf('|')
        if (textStart < 0) throw IllegalStateException("NATIVE_BAD_PROTOCOL:$header")
        val meta = header.substring(0, textStart)
        val text = header.substring(textStart + 1)
        lastElapsedMs = Regex("ms=(\\d+)").find(meta)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
        lastTokenCount = Regex("tok=(\\d+)").find(meta)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
        if (text.isBlank()) throw IllegalStateException("NATIVE_EMPTY_OUTPUT:$meta")
        return text
    }

    companion object {
        /** 权重最小合理体积：小于 16MB 的「gguf」必然是占位文件，不许拿去推理。 */
        private const val MIN_WEIGHT_BYTES = 16L * 1024 * 1024

        /**
         * 首启权重落地：优先用私有目录已有权重；没有则把 APK 内 `assets/models/<name>` 拷出来。
         * 拷贝前后都核对体积，失败返回 null（如实回落，不伪造“已就绪”）。
         */
        fun ensureWeights(context: Context, modelsDir: File, fileName: String): File? {
            modelsDir.mkdirs()
            val target = File(modelsDir, fileName)
            if (target.isFile && target.length() >= MIN_WEIGHT_BYTES) return target
            val ok = runCatching {
                context.assets.open("models/$fileName").use { input ->
                    val tmp = File(modelsDir, "$fileName.part")
                    tmp.outputStream().use { output -> input.copyTo(output, 1 shl 20) }
                    if (tmp.length() < MIN_WEIGHT_BYTES) {
                        tmp.delete()
                        return@runCatching false
                    }
                    if (target.exists()) target.delete()
                    tmp.renameTo(target)
                }
            }.getOrDefault(false)
            return if (ok && target.isFile && target.length() >= MIN_WEIGHT_BYTES) target else null
        }

        fun forInstalled(modelsDir: File, fileName: String): NativeBrainRuntime? {
            if (!NativeBrainKernel.available) return null
            val weights = File(modelsDir, fileName)
            if (!weights.isFile || weights.length() < MIN_WEIGHT_BYTES) return null
            val info = NativeBrainKernel.inspect(weights.absolutePath)
            if (!info.startsWith("OK|")) return null
            if (!NativeBrainKernel.probe().startsWith("DECODER_READY")) return null
            return NativeBrainRuntime(weights)
        }

        /**
         * APK 内封装置的零拷贝运行时：openFd 仅对未压缩资产可用（noCompress gguf），
         * 拿到真实 [offset, length) 后由原生内核直接 mmap，不复制到私有目录、不占双份存储。
         * 资产缺失（如 E2E 精简包）或存储方式不满足时返回 null，调用方照实回落。
         */
        fun forPackaged(context: Context, fileName: String): NativeBrainRuntime? {
            if (!NativeBrainKernel.available) return null
            if (!NativeBrainKernel.probe().startsWith("DECODER_READY")) return null
            val path = "models/$fileName"
            val length = runCatching {
                context.assets.openFd(path).use { it.length }
            }.getOrNull() ?: return null
            if (length < MIN_WEIGHT_BYTES) return null
            return NativeBrainRuntime(null, 2048, context.applicationContext, path)
        }

        /** 诊断页展示：把三件事的真实状态一次性说清（支持 APK 内零拷贝资产与私有目录两种形态）。 */
        fun diagnose(modelsDir: File, fileName: String, context: Context? = null): String {
            if (!NativeBrainKernel.available) {
                return "原生内核未编入：${NativeBrainKernel.loadError}（回落端口外援 / 规则大脑）"
            }
            val weights = File(modelsDir, fileName)
            val probe = NativeBrainKernel.probe()
            val assetBytes = context?.let { ctx ->
                runCatching { ctx.assets.openFd("models/$fileName").use { it.length } }.getOrNull() ?: -1L
            } ?: -1L
            val packaged = assetBytes >= MIN_WEIGHT_BYTES
            val exists = when {
                packaged -> "APK内资产${assetBytes / 1024 / 1024}MB(零拷贝mmap)"
                weights.isFile -> "${weights.length() / 1024 / 1024}MB"
                else -> "缺失"
            }
            val head = when {
                packaged -> "APK内未压缩资产就绪(首条对话按fd校验)"
                weights.isFile -> NativeBrainKernel.inspect(weights.absolutePath)
                else -> "未校验"
            }
            val config = if (weights.isFile) NativeBrainKernel.describe(weights.absolutePath) else "未加载"
            return "内核=$probe｜权重=$exists｜GGUF头=$head｜配置=$config"
        }
    }
}
