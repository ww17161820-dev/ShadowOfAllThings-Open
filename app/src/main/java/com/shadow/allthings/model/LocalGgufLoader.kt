package com.shadow.allthings.model

import android.content.Context
import android.os.Environment
import com.shadow.allthings.dialog.NativeBrainKernel
import com.shadow.allthings.dialog.NativeBrainRuntime
import com.shadow.allthings.runtime.ModelMemoryGovernor
import com.shadow.allthings.vision.Gemma4OneTapInstaller
import java.io.File

/**
 * 本地 .gguf 一键扫描→校验→装配→加载闭环。
 *
 * 借鉴 Operit `LlamaProvider.testConnection` + `LlamaSession.isAvailable()`，
 * 但完全接入《万物之影》现有的纯 C11 `libshadow_vlm` 原生内核：
 *  · 先经 [NativeBrainKernel.inspect] 真实解析 GGUF 头，拒绝伪装/损坏文件；
 *  · 按 8GB 预算 [LocalGgufScanner.planLoad] 决定是否释放旧会话；
 *  · 官方 Gemma 4 权重走 [Gemma4OneTapInstaller] 的 SHA-256 锁定装配；
 *  · 用户自有 .gguf 经头校验后直接作为 [NativeBrainRuntime] 权重路径就绪，绝不假装已做官方哈希校验。
 */
data class LoadedLocalGguf(
    val model: LocalGgufModel,
    val mmproj: LocalGgufModel?,
    val plan: LocalGgufLoadPlan,
    val inspect: String,
    val describe: String,
    val officialAssembled: Boolean,
    val runtimePath: String
) {
    val summary: String
        get() = buildString {
            append("已加载 ${model.name}（${model.sizeLabel}）")
            if (mmproj != null) append(" + ${mmproj.name}")
            append("｜${plan.reason}")
            append("｜$describe")
        }
}

object LocalGgufLoader {

    /** 与 Operit LlamaProvider.getModelsDir 对齐：优先公共 Download，再与应用私有模型目录合并。 */
    fun defaultRoots(context: Context): List<File> = buildList {
        runCatching { Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS) }
            .getOrNull()?.let { add(it) }
        runCatching { File(context.filesDir, "models") }.getOrNull()?.let { add(it) }
        runCatching { context.getExternalFilesDir(null) }.getOrNull()?.let { add(it) }
    }.filter { it.exists() }

    fun scan(context: Context): List<LocalGgufModel> = LocalGgufScanner.scan(defaultRoots(context))

    fun inspect(path: String): Result<String> {
        if (!NativeBrainKernel.available) {
            return Result.failure(IllegalStateException("原生 GGUF 内核未就绪：${NativeBrainKernel.loadError}"))
        }
        val file = File(path)
        if (!file.isFile || file.length() <= 0L) {
            return Result.failure(IllegalArgumentException("模型文件不存在或为空：$path"))
        }
        val head = NativeBrainKernel.inspect(path)
        if (!head.startsWith("OK|")) {
            return Result.failure(IllegalStateException("GGUF 头校验未通过：$head"))
        }
        return Result.success(head)
    }

    /** 一键装配并就绪；必须返回真实原生校验结果或明确失败原因。 */
    fun install(
        context: Context,
        model: LocalGgufModel,
        mmproj: LocalGgufModel? = null,
        onProgress: (String) -> Unit = {}
    ): Result<LoadedLocalGguf> = runCatching {
        val plan = LocalGgufScanner.planLoad(model, mmproj)
        if (!plan.allowed) throw IllegalStateException(plan.reason)
        if (!NativeBrainKernel.available) {
            throw IllegalStateException("原生 GGUF 内核未就绪：${NativeBrainKernel.loadError}")
        }
        if (plan.releaseHeavyWeights) {
            onProgress("释放旧会话 KV Cache 与 mmap 页…")
            runCatching { NativeBrainKernel.releaseSession() }
        }
        ModelMemoryGovernor.requestBrain()
        onProgress("解析 ${model.name} 的 GGUF 头…")
        val head = inspect(model.path).getOrThrow()
        val projHead = mmproj?.let {
            onProgress("解析视觉投影 ${it.name}…")
            inspect(it.path).getOrThrow()
        }
        val official = isOfficialPair(model, mmproj)
        if (official) {
            onProgress("官方 Gemma 4 权重：逐项 SHA-256 锁定装配…")
            val files = listOfNotNull(File(model.path), mmproj?.let { File(it.path) })
            Gemma4OneTapInstaller.installFromLocal(context, files, onProgress).getOrThrow()
        }
        val runtimeFile = if (official) File(File(context.filesDir, "models"), model.name) else File(model.path)
        onProgress("回读原生权重配置…")
        val desc = NativeBrainKernel.describe(runtimeFile.absolutePath)
        if (desc.startsWith("ERR|") || desc.startsWith("LOAD_FAIL|")) {
            throw IllegalStateException("原生权重描述失败：$desc")
        }
        LoadedLocalGguf(
            model = model,
            mmproj = mmproj,
            plan = plan,
            inspect = head + (projHead?.let { "｜投影 $it" }.orEmpty()),
            describe = desc,
            officialAssembled = official,
            runtimePath = runtimeFile.absolutePath
        )
    }

    /** 已装配权重构造真实原生运行时；contextLength 严格按 8GB 预算建议值。 */
    fun runtimeOf(loaded: LoadedLocalGguf): NativeBrainRuntime =
        NativeBrainRuntime(weights = File(loaded.runtimePath), contextTokens = loaded.plan.contextLength)

    private fun isOfficialPair(model: LocalGgufModel, mmproj: LocalGgufModel?): Boolean {
        val officialMain = model.name == "shadow-gemma4-e2b.gguf" ||
            model.name.startsWith("gemma4-e2b", ignoreCase = true)
        val officialProj = mmproj == null || mmproj.name.contains("gemma4", ignoreCase = true)
        return officialMain && officialProj
    }
}
