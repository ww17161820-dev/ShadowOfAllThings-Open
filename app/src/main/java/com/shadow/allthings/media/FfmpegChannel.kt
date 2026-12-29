package com.shadow.allthings.media

import android.content.Context
import android.net.Uri
import android.util.Log
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 真实 FFmpeg 音视频通道（可选资源，不随包分发）。
 *
 * 因为版权与体积原因，APK 不内置 ffmpeg 二进制：用户在设置里导入一个自备的
 * arm64 静态 ffmpeg 到 filesDir/bin/ffmpeg，本类就通过 ProcessBuilder 真跑转码 / 裁剪 / 抽音轨。
 * 没导入时**如实降级**：所有调用返回"未导入 ffmpeg"，绝不假装转码成功。
 *
 * 与 [Muxer] 的分工：Muxer 走系统 MediaMuxer 做无损封装（不重编码），
 * 需要改分辨率 / 换编码 / 裁剪时间轴时才用 ffmpeg。
 */
object FfmpegChannel {

    private const val TAG = "FfmpegChannel"

    data class Status(
        val available: Boolean,
        val path: String,
        val version: String,
        val note: String
    )

    data class RunResult(val ok: Boolean, val detail: String, val output: File? = null)

    private fun binDir(context: Context): File = File(context.filesDir, "bin").apply { mkdirs() }

    fun binary(context: Context): File = File(binDir(context), "ffmpeg")

    /** 依次检查：导入的二进制 → 系统 PATH 里已有的 ffmpeg → 都没有则如实报缺失。 */
    fun locate(context: Context): File? {
        val imported = binary(context)
        if (imported.isFile && imported.canExecute()) return imported
        val candidates = listOf(
            "/system/bin/ffmpeg",
            "/system/xbin/ffmpeg",
            "/data/local/tmp/ffmpeg",
            "/vendor/bin/ffmpeg"
        )
        return candidates.map { File(it) }.firstOrNull { it.isFile && it.canExecute() }
    }

    fun status(context: Context): Status {
        val file = locate(context)
            ?: return Status(false, "", "", "未导入 ffmpeg：需要改分辨率/换编码/裁剪时请先导入自备的 arm64 静态二进制")
        val version = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FfmpegChannel") {
            exec(file, listOf("-version"), 6).let { out ->
                val first = out.lineSequence().firstOrNull { it.startsWith("ffmpeg version") }
                parseVersion(first.orEmpty())
            }
        }.getOrDefault("")
        return if (version.isBlank()) {
            Status(false, file.absolutePath, "", "找到 ${file.absolutePath} 但执行失败（可能架构不匹配或缺执行权限）")
        } else {
            Status(true, file.absolutePath, version, "已就绪：$version")
        }
    }

    /** 从外部文件导入 ffmpeg 二进制：复制 → chmod 755 → 跑 -version 验真。 */
    fun importBinary(context: Context, uri: Uri): Result<Status> = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FfmpegChannel") {
        val target = binary(context)
        context.contentResolver.openInputStream(uri)?.use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        } ?: error("无法读取所选文件")
        target.setExecutable(true, false)
        val probe = exec(target, listOf("-version"), 6)
        val version = parseVersion(probe.lineSequence().firstOrNull { it.startsWith("ffmpeg version") }.orEmpty())
        if (version.isBlank()) {
            target.delete()
            error("这个文件不是可执行的 ffmpeg（架构不匹配或缺依赖）")
        }
        Status(true, target.absolutePath, version, "已导入：$version")
    }.onFailure { Log.w(TAG, "导入 ffmpeg 失败", it) }

    /** 按毫秒区间无损裁剪（-c copy，不重编码）。 */
    fun trim(context: Context, input: File, startMs: Long, durationMs: Long, output: File): RunResult =
        execute(context, trimArgs(input.absolutePath, output.absolutePath, startMs, durationMs), output)

    /** 缩放转码到指定分辨率（H.264 + AAC）。 */
    fun scale(context: Context, input: File, width: Int, height: Int, output: File): RunResult =
        execute(context, scaleArgs(input.absolutePath, output.absolutePath, width, height), output)

    /** 抽取音轨为 m4a。 */
    fun extractAudio(context: Context, input: File, output: File): RunResult =
        execute(context, audioArgs(input.absolutePath, output.absolutePath), output)

    private fun execute(context: Context, args: List<String>, output: File): RunResult {
        val binary = locate(context)
            ?: return RunResult(false, "未导入 ffmpeg：请先在设置里导入自备的 arm64 静态二进制")
        output.parentFile?.let { parent -> if (!parent.exists()) parent.mkdirs() }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FfmpegChannel") { output.delete() }
        val result = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FfmpegChannel") { exec(binary, args, 300) }
        return result.fold(
            onSuccess = { log ->
                if (output.isFile && output.length() > 0) {
                    RunResult(true, "已生成 ${output.name}（%.1f MB）".format(output.length() / 1024.0 / 1024.0), output)
                } else {
                    RunResult(false, "ffmpeg 执行结束但没有产出文件：${log.takeLast(200)}")
                }
            },
            onFailure = { error ->
                RunResult(false, "ffmpeg 执行失败：${error.message ?: error.javaClass.simpleName}")
            }
        )
    }

    private fun exec(binary: File, args: List<String>, timeoutSeconds: Long): String {
        val process = ProcessBuilder(listOf(binary.absolutePath) + args)
            .redirectErrorStream(true)
            .start()
        val output = StringBuilder()
        process.inputStream.bufferedReader().useLines { lines ->
            lines.forEach { line ->
                if (output.length < 16_384) output.append(line).append('\n')
            }
        }
        if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            error("ffmpeg 超时（>${timeoutSeconds}s）")
        }
        if (process.exitValue() != 0) {
            error("退出码 ${process.exitValue()}：${output.takeLast(300)}")
        }
        return output.toString()
    }

    // ------------------------------------------------------------ 纯参数构造（可单测）

    /** 无损裁剪参数：放在 -i 前做快速定位，-c copy 不重编码。 */
    fun trimArgs(input: String, output: String, startMs: Long, durationMs: Long): List<String> {
        val start = String.format(java.util.Locale.US, "%.3f", startMs.coerceAtLeast(0) / 1000.0)
        val duration = String.format(java.util.Locale.US, "%.3f", durationMs.coerceAtLeast(1) / 1000.0)
        return listOf("-y", "-ss", start, "-t", duration, "-i", input, "-c", "copy", output)
    }

    /** 缩放转码参数：强制偶数尺寸（H.264 要求）。 */
    fun scaleArgs(input: String, output: String, width: Int, height: Int): List<String> {
        val w = (width.coerceAtLeast(2) / 2) * 2
        val h = (height.coerceAtLeast(2) / 2) * 2
        return listOf(
            "-y", "-i", input,
            "-vf", "scale=$w:$h",
            "-c:v", "libx264", "-preset", "veryfast", "-crf", "23",
            "-c:a", "aac", "-b:a", "128k",
            output
        )
    }

    /** 抽音轨参数。 */
    fun audioArgs(input: String, output: String): List<String> =
        listOf("-y", "-i", input, "-vn", "-c:a", "aac", "-b:a", "160k", output)

    /** 从 "ffmpeg version 6.1 ..." 里取出 "6.1"。 */
    fun parseVersion(line: String): String {
        val match = Regex("""ffmpeg version\s+([^\s]+)""", RegexOption.IGNORE_CASE).find(line) ?: return ""
        return match.groupValues.getOrNull(1).orEmpty()
    }
}
