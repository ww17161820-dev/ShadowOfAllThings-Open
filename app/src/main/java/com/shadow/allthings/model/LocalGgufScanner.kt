package com.shadow.allthings.model

import java.io.File

/**
 * 本机 GGUF 多模态模型扫描与 8GB 端侧预算评估。
 *
 * 借鉴 Operit `LlamaProvider` / `ModelListFetcher.getLlamaLocalModels` / `LlamaSession.Config`
 * 的本地模型发现思路，并针对天玑 8200 + 8GB 运行内存做量化分级：
 *  · 扫描 Download / 应用私有模型目录中的 .gguf，自动识别 mmproj 视觉投影；
 *  · 按权重体积给出可直接加载 / 需先释放内存 / 超预算三档，避免大权重把 8GB 机器拖死；
 *  · 输出原生解码器可直接使用的 mmap / nCtx / nThreads 建议，纯 JVM 逻辑可单测。
 */
data class LocalGgufModel(
    val name: String,
    val path: String,
    val bytes: Long,
    val isMmproj: Boolean,
    val fit: Fit,
    val contextLength: Int,
    val threads: Int,
    val useMmap: Boolean = true
) {
    enum class Fit(val label: String) {
        FIT("适合 8GB 直载"), HEAVY("需先释放内存"), TOO_LARGE("超出 8GB 预算")
    }

    val sizeLabel: String get() = LocalGgufScanner.formatSize(bytes)

    val summary: String
        get() = "$name · $sizeLabel · ${fit.label} · ctx=$contextLength · threads=$threads · mmap=$useMmap"
}

data class LocalGgufLoadPlan(
    val allowed: Boolean,
    val reason: String,
    val releaseHeavyWeights: Boolean,
    val contextLength: Int,
    val threads: Int,
    val useMmap: Boolean
)

object LocalGgufScanner {

    /** 8GB 手机给推理权重的保守上限：3.6GB（其余留给系统、UI、虚拟屏与 OCR）。 */
    const val DEVICE_RAM_BYTES = 8L * 1024 * 1024 * 1024
    const val FIT_LIMIT_BYTES = 2_200L * 1024 * 1024
    const val HEAVY_LIMIT_BYTES = 3_600L * 1024 * 1024

    private const val DEFAULT_MAX_DEPTH = 3
    private const val DEFAULT_MAX_FILES = 64

    fun classify(bytes: Long): LocalGgufModel.Fit = when {
        bytes <= 0L -> LocalGgufModel.Fit.TOO_LARGE
        bytes <= FIT_LIMIT_BYTES -> LocalGgufModel.Fit.FIT
        bytes <= HEAVY_LIMIT_BYTES -> LocalGgufModel.Fit.HEAVY
        else -> LocalGgufModel.Fit.TOO_LARGE
    }

    /** 天玑 8200：4 线程平衡大核发热与 decode 吞吐；权重越大上下文窗口越保守。 */
    fun suggestContext(bytes: Long): Int = when (classify(bytes)) {
        LocalGgufModel.Fit.FIT -> 2048
        LocalGgufModel.Fit.HEAVY -> 1024
        LocalGgufModel.Fit.TOO_LARGE -> 512
    }

    fun suggestThreads(): Int = 4

    fun isMmproj(name: String): Boolean = name.contains("mmproj", ignoreCase = true)

    fun formatSize(bytes: Long): String = when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024 -> "%.1f KB".format(bytes / 1024.0)
        bytes < 1024L * 1024 * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
        else -> "%.2f GB".format(bytes / (1024.0 * 1024.0 * 1024.0))
    }

    fun fromFile(file: File): LocalGgufModel? {
        if (!file.isFile || !file.name.endsWith(".gguf", ignoreCase = true)) return null
        val len = runCatching { file.length() }.getOrDefault(0L)
        return LocalGgufModel(
            name = file.name,
            path = file.absolutePath,
            bytes = len,
            isMmproj = isMmproj(file.name),
            fit = classify(len),
            contextLength = suggestContext(len),
            threads = suggestThreads()
        )
    }

    /** 递归扫描给定根目录，限深限量，按体积倒序（主脑优先，mmproj 随后）。 */
    fun scan(
        roots: List<File>,
        maxDepth: Int = DEFAULT_MAX_DEPTH,
        maxFiles: Int = DEFAULT_MAX_FILES
    ): List<LocalGgufModel> {
        val found = LinkedHashMap<String, LocalGgufModel>()
        val seenDirs = HashSet<String>()
        fun walk(dir: File, depth: Int) {
            if (depth > maxDepth || found.size >= maxFiles) return
            val real = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
            if (!seenDirs.add(real)) return
            val children = runCatching { dir.listFiles() }.getOrNull() ?: return
            // 文件与目录按名称稳定排序，避免不同文件系统遍历顺序导致界面抖动
            for (child in children.sortedWith(compareBy({ it.isFile }, { it.name.lowercase() }))) {
                if (found.size >= maxFiles) break
                if (child.isDirectory) {
                    if (!child.name.startsWith(".")) walk(child, depth + 1)
                } else {
                    fromFile(child)?.let { found[it.path] = it }
                }
            }
        }
        for (root in roots) {
            if (found.size >= maxFiles) break
            if (root.isFile) fromFile(root)?.let { found[it.path] = it }
            else if (root.isDirectory) walk(root, 0)
        }
        return found.values.sortedWith(
            compareByDescending<LocalGgufModel> { it.isMmproj }.thenByDescending { it.bytes }
        )
    }

    /** 从扫描结果里挑出主语言/多模态权重与视觉投影配对。 */
    fun selectPair(models: List<LocalGgufModel>): Pair<LocalGgufModel?, LocalGgufModel?> {
        val mmproj = models.firstOrNull { it.isMmproj && it.fit != LocalGgufModel.Fit.TOO_LARGE }
        val lm = models.firstOrNull { !it.isMmproj && it.fit != LocalGgufModel.Fit.TOO_LARGE }
        return lm to mmproj
    }

    /** 一键加载前的真实预算决策：超大权重直接拒绝，大权重要求先卸载旧会话。 */
    fun planLoad(model: LocalGgufModel, mmproj: LocalGgufModel? = null): LocalGgufLoadPlan {
        val combined = model.bytes + (mmproj?.bytes ?: 0L)
        val fit = classify(combined)
        return LocalGgufLoadPlan(
            allowed = fit != LocalGgufModel.Fit.TOO_LARGE,
            reason = when (fit) {
                LocalGgufModel.Fit.FIT -> "权重 ${formatSize(combined)}，符合 8GB 端侧预算，可 mmap 零拷贝加载"
                LocalGgufModel.Fit.HEAVY -> "权重 ${formatSize(combined)} 偏大，将先释放旧会话 KV Cache 再以 ${suggestContext(combined)} 上下文加载"
                LocalGgufModel.Fit.TOO_LARGE -> "权重 ${formatSize(combined)} 超过 8GB 手机 ${formatSize(HEAVY_LIMIT_BYTES)} 安全上限，已拒绝加载以防闪退"
            },
            releaseHeavyWeights = fit != LocalGgufModel.Fit.FIT,
            contextLength = suggestContext(combined),
            threads = suggestThreads(),
            useMmap = true
        )
    }
}
