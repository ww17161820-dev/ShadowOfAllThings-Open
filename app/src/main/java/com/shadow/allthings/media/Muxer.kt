package com.shadow.allthings.media

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import java.io.File
import java.nio.ByteBuffer

/**
 * 无损封装：把「只有画面」和「只有声音」两份文件合进一个 mp4。
 *
 * 这是 ffmpeg `-c copy` 的替代品——MediaMuxer 只搬样本、不重编码，几秒完成且零画质损失。
 * 明确边界：**不做转码**（改分辨率、换编码需要 ffmpeg，本项目不打包）。
 */
object Muxer {

    private const val TAG = "ShadowMuxer"

    data class MergeResult(val ok: Boolean, val detail: String)

    fun merge(video: File, audio: File, out: File): MergeResult {
        if (!video.isFile) return MergeResult(false, "视频文件不存在：${video.name}")
        if (!audio.isFile) return MergeResult(false, "音频文件不存在：${audio.name}")
        out.parentFile?.mkdirs()
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("Muxer") { out.delete() }

        val buffer = ByteBuffer.allocateDirect(2 * 1024 * 1024)
        val info = MediaCodec.BufferInfo()
        var muxer: MediaMuxer? = null
        try {
            val m = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = m
            // 源轨清单：文件 / 源轨索引 / 输出轨索引
            val pending = ArrayList<Triple<File, Int, Int>>()
            listOf(video, audio).forEach { file ->
                val extractor = MediaExtractor()
                try {
                    extractor.setDataSource(file.absolutePath)
                    for (i in 0 until extractor.trackCount) {
                        val format = extractor.getTrackFormat(i)
                        val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                        if (!mime.startsWith("video/") && !mime.startsWith("audio/")) continue
                        val outTrack = m.addTrack(format)
                        pending.add(Triple(file, i, outTrack))
                    }
                } finally {
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("Muxer") { extractor.release() }
                }
            }
            if (pending.isEmpty()) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("Muxer") { m.release() }
                muxer = null
                return MergeResult(false, "两份文件里都没有可封装的音视频轨")
            }

            m.start()
            pending.forEach { (file, srcTrack, outTrack) ->
                val extractor = MediaExtractor()
                try {
                    extractor.setDataSource(file.absolutePath)
                    extractor.selectTrack(srcTrack)
                    while (true) {
                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0) break
                        info.offset = 0
                        info.size = size
                        info.presentationTimeUs = extractor.sampleTime
                        info.flags = extractor.sampleFlags
                        buffer.position(0)
                        buffer.limit(size)
                        m.writeSampleData(outTrack, buffer, info)
                        extractor.advance()
                    }
                } finally {
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("Muxer") { extractor.release() }
                }
            }
            m.stop()
            val mb = out.length() / 1024.0 / 1024.0
            return MergeResult(true, "已封装 ${out.name}（%.1f MB，%d 条轨）".format(mb, pending.size))
        } catch (t: Throwable) {
            Log.w(TAG, "封装失败", t)
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("Muxer") { out.delete() }
            return MergeResult(false, "封装失败：${t.message ?: t.javaClass.simpleName}")
        } finally {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("Muxer") { muxer?.release() }
        }
    }
}
