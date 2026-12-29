package com.shadow.allthings.grab

import android.content.Context
import android.util.Log
import com.chaquo.python.Python
import com.shadow.allthings.media.Muxer
import com.shadow.allthings.script.PythonRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/**
 * 媒体抓取：yt-dlp（纯 Python，随包内置）+ MediaMuxer 无损封装。
 *
 * 全部落在应用私有目录 filesDir/grabs 里，不写公共存储、不要存储权限。
 * 明确边界：不转码（没有 ffmpeg），只做原画下载与容器封装。
 */
class MediaGrabber(private val context: Context) {

    data class Grabbed(val ok: Boolean, val detail: String, val files: List<File>)

    private fun dir(): File = File(context.filesDir, "grabs").apply { mkdirs() }

    private fun valid(url: String): Boolean {
        val t = url.trim()
        return (t.startsWith("http://") || t.startsWith("https://")) && t.length in 10..2048
    }

    /**
     * 2.0.4 P0-2：媒体抓取统一接入执行网关。
     * 非资金/非清库/非未签名底层，按铁律应一路绿灯；这里接入是为了保证
     * 「任何出网入口都经过同一判定」，不留下绕过网关的暗门。
     */
    private fun gatewayAllows(url: String): Boolean =
        com.shadow.allthings.runtime.ExecutionGateway.decide(
            com.shadow.allthings.runtime.ExecutionGateway.Request(
                com.shadow.allthings.runtime.ExecutionGateway.Source.LOCAL,
                "media.grab",
                "下载媒体：$url"
            )
        ).allowed

    /**
     * 调用 shadow_grab 之前的出站一致性校验（2.0.3 P0-3）：
     * 首跳 URL 与 302 落点都必须过 LanOnlyPolicy（公网明文一律拒绝，HTTPS 放行），
     * 校验通过后返回**最终落点**，避免 yt-dlp 自行跟随重定向绕过检查。
     */
    private fun safeTarget(url: String): String? {
        if (!valid(url)) return null
        if (!gatewayAllows(url)) {
            Log.w(TAG, "媒体地址被执行网关拒绝：$url")
            return null
        }
        return com.shadow.allthings.security.LanOnlyPolicy.resolveRedirects(url.trim()).getOrElse {
            Log.w(TAG, "媒体地址被出站策略拒绝：${it.message}")
            null
        }
    }

    private fun call(function: String, vararg args: Any?): JSONObject? {
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MediaGrabber") {
            val value = Python.getInstance().getModule("shadow_grab").callAttr(function, *args)
            JSONObject(value.toString())
        }.onFailure { Log.w(TAG, "调用 shadow_grab.$function 失败", it) }.getOrNull()
    }

    /** 只解析：标题、时长、可选清晰度。 */
    suspend fun probe(url: String): String = withContext(Dispatchers.IO) {
        if (!valid(url)) return@withContext "只支持 http/https 链接"
        val target = safeTarget(url) ?: return@withContext "⛔ 地址未通过出站一致性校验（仅允许 HTTPS 或局域网私有地址）"
        if (!PythonRuntime.ensureStarted(context)) return@withContext "Python 运行时未就绪"
        val json = call("probe", target, true) ?: return@withContext "解析调用失败"
        if (!json.optBoolean("ok")) return@withContext "解析失败：${json.optString("error")}"
        val heights = json.optJSONArray("heights")?.let { arr ->
            (0 until arr.length()).joinToString(" / ") { "${arr.optInt(it)}p" }
        }.orEmpty()
        val size = json.optLong("size_hint", 0L)
        buildString {
            append("🎬 ${json.optString("title")}\n")
            append("作者：${json.optString("uploader")}\n")
            val duration = json.optInt("duration", 0)
            if (duration > 0) append("时长：${duration / 60}分${duration % 60}秒\n")
            if (heights.isNotBlank()) append("可选清晰度：$heights\n")
            if (size > 0) append("大小约：${size / 1024 / 1024} MB\n")
        }
    }

    /** 单文件下载（优先带音轨的 mp4）。 */
    suspend fun grab(url: String, mode: String = "single"): Grabbed = withContext(Dispatchers.IO) {
        if (!valid(url)) return@withContext Grabbed(false, "只支持 http/https 链接", emptyList())
        val target = safeTarget(url)
            ?: return@withContext Grabbed(false, "⛔ 地址未通过出站一致性校验（仅允许 HTTPS 或局域网私有地址）", emptyList())
        if (!PythonRuntime.ensureStarted(context)) {
            return@withContext Grabbed(false, "Python 运行时未就绪（当前 ABI 不支持）", emptyList())
        }
        val targetDir = File(dir(), "dl${System.currentTimeMillis()}").apply { mkdirs() }
        val json = call("grab", target, targetDir.absolutePath, mode, true)
            ?: return@withContext Grabbed(false, "下载调用失败", emptyList())
        if (!json.optBoolean("ok")) {
            return@withContext Grabbed(false, "下载失败：${json.optString("error")}", emptyList())
        }
        val files = ArrayList<File>()
        json.optJSONArray("files")?.let { arr ->
            for (i in 0 until arr.length()) {
                val f = File(arr.optString(i))
                if (f.isFile && f.length() > 0) files.add(f)
            }
        }
        if (files.isEmpty()) return@withContext Grabbed(false, "下载完成但没找到文件", emptyList())
        Grabbed(true, files.joinToString("\n") { "· ${it.name}（${it.length() / 1024} KB）" }, files)
    }

    /**
     * 分轨下载 + 无损封装：很多站点高清档是音视频分开的，
     * 用 MediaMuxer 搬样本比 ffmpeg 还快，也不损失画质。
     */
    suspend fun grabAndMux(url: String): Grabbed = withContext(Dispatchers.IO) {
        val video = grab(url, "video")
        if (!video.ok) return@withContext video
        val audio = grab(url, "audio")
        if (!audio.ok) {
            return@withContext Grabbed(
                false,
                "已拿到画面但音频下载失败：${audio.detail}\n画面在：${video.files.firstOrNull()?.absolutePath}",
                video.files
            )
        }
        val out = File(dir(), "mux-${System.currentTimeMillis()}.mp4")
        val merged = Muxer.merge(video.files.first(), audio.files.first(), out)
        if (!merged.ok) {
            return@withContext Grabbed(false, merged.detail, video.files + audio.files)
        }
        // 封装成功后清掉中间文件，省空间
        (video.files + audio.files).forEach { com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MediaGrabber") { it.delete() } }
        Grabbed(true, "${merged.detail}\n路径：${out.absolutePath}", listOf(out))
    }

    companion object {
        private const val TAG = "MediaGrabber"
    }
}
