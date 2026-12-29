package com.shadow.allthings.vision

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.shadow.allthings.core.CapabilityGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 第 27 卡：动眼 · 纯本地长视频时间轴理解。
 *
 * 纯算法部分负责把场景抽帧、OCR 文本与离线语音字幕合并为带时间戳的结构化索引；
 * Android 侧复用 MediaMetadataRetriever / MediaExtractor / MediaCodec + OcrEngine + NativeChineseAsrEngine 真实解析。
 * 解析结果只存在内存（用完即焚），只有经 StoragePolicy 判定为专业知识的片段才允许另行入库。
 */
data class VideoFrameSample(
    val timeMs: Long,
    val luma: IntArray? = null,
    val ocrText: String = "",
    val sceneScore: Float = 0f
)

data class SpeechCue(val startMs: Long, val endMs: Long, val text: String)

data class VideoSegment(
    val index: Int,
    val startMs: Long,
    val endMs: Long,
    val sceneScore: Float,
    val ocrText: String,
    val speechText: String
) {
    fun plainText(): String = listOf(ocrText, speechText)
        .filter { it.isNotBlank() }
        .joinToString(" / ")

    fun summary(): String {
        val body = plainText().ifBlank { "（无文字/语音）" }.take(120)
        return "[${VideoTimelineEngine.formatTimestamp(startMs)}-${VideoTimelineEngine.formatTimestamp(endMs)}] $body"
    }
}

data class VideoTimelineResult(
    val title: String,
    val durationMs: Long,
    val segments: List<VideoSegment>,
    val sceneCuts: List<Long>,
    val speechAvailable: Boolean,
    val elapsedMs: Long = 0,
    val ephemeral: Boolean = true
) {
    fun brief(): String = segments.joinToString("\n") { it.summary() }
}

object VideoTimelineEngine {

    fun formatTimestamp(ms: Long): String {
        val total = (ms.coerceAtLeast(0) / 1000).toInt()
        val m = total / 60
        val s = total % 60
        return "%02d:%02d".format(m, s)
    }

    /** 帧间亮度网格平均绝对差，作为场景突变分数（0f~1f）。 */
    fun sceneScore(prev: IntArray?, curr: IntArray): Float {
        if (prev == null || prev.isEmpty() || prev.size != curr.size) return 0f
        var diff = 0L
        for (i in curr.indices) diff += kotlin.math.abs(curr[i] - prev[i])
        return (diff.toDouble() / (curr.size * 255.0)).toFloat().coerceIn(0f, 1f)
    }

    fun build(
        durationMs: Long,
        frames: List<VideoFrameSample>,
        cues: List<SpeechCue>,
        sceneThreshold: Float = 0.16f,
        title: String = "",
        elapsedMs: Long = 0L
    ): VideoTimelineResult {
        val duration = durationMs.coerceAtLeast(0)
        val sortedFrames = frames.sortedBy { it.timeMs }
        val sortedCues = cues.filter { it.text.isNotBlank() }.sortedBy { it.startMs }
        val cutSet = LinkedHashSet<Long>()
        cutSet.add(0L)
        for (f in sortedFrames) {
            if (f.timeMs > 0 && f.sceneScore >= sceneThreshold) cutSet.add(f.timeMs)
        }
        if (duration > 0) cutSet.add(duration)
        val orderedCuts = cutSet.sorted()
        val boundaries = if (orderedCuts.size >= 2) orderedCuts else listOf(0L, duration.coerceAtLeast(1L))
        val segments = ArrayList<VideoSegment>()
        for (i in 0 until boundaries.size - 1) {
            val start = boundaries[i]
            val end = boundaries[i + 1]
            if (end <= start && boundaries.size > 2) continue
            val segFrames = sortedFrames.filter { it.timeMs >= start && (it.timeMs < end || (i == boundaries.size - 2 && it.timeMs <= end)) }
            val ocr = segFrames.map { it.ocrText.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(" / ")
            val speech = sortedCues.filter { it.endMs > start && it.startMs < end }
                .map { it.text.trim() }.filter { it.isNotEmpty() }.joinToString(" ")
            val score = segFrames.maxOfOrNull { it.sceneScore } ?: 0f
            segments.add(VideoSegment(segments.size + 1, start, end, score, ocr, speech))
        }
        if (segments.isEmpty()) {
            segments.add(VideoSegment(1, 0, duration, 0f, "", ""))
        }
        val sceneCuts = sortedFrames.filter { it.timeMs > 0 && it.sceneScore >= sceneThreshold }.map { it.timeMs }
        return VideoTimelineResult(
            title = title.ifBlank { "本地视频" },
            durationMs = duration,
            segments = segments,
            sceneCuts = sceneCuts,
            speechAvailable = sortedCues.isNotEmpty(),
            elapsedMs = elapsedMs,
            ephemeral = true
        )
    }

    fun queryAt(result: VideoTimelineResult, timeMs: Long): String {
        if (result.segments.isEmpty()) return "时间轴为空"
        val t = timeMs.coerceIn(0, result.durationMs.coerceAtLeast(0))
        val seg = result.segments.firstOrNull { t >= it.startMs && t < it.endMs }
            ?: result.segments.last()
        val body = seg.plainText().ifBlank { "该时间点没有识别到文字或语音" }
        return "${formatTimestamp(t)}（片段 ${seg.index}，${formatTimestamp(seg.startMs)}-${formatTimestamp(seg.endMs)}）：$body"
    }

    fun search(result: VideoTimelineResult, keyword: String): List<VideoSegment> {
        val k = keyword.trim()
        if (k.isEmpty()) return result.segments
        return result.segments.filter {
            it.ocrText.contains(k, ignoreCase = true) || it.speechText.contains(k, ignoreCase = true)
        }
    }
}

object VideoTimelineAnalyzer {

    @Volatile
    var latest: VideoTimelineResult? = null
        private set

    @Volatile
    var lastError: String? = null
        private set

    fun clear() {
        latest = null
        lastError = null
    }

    /**
     * 真实解析本地视频：MediaMetadataRetriever 取帧 → 场景突变评分 → OcrEngine 识屏 →
     * NativeChineseAsrEngine 端侧离线听写。全过程在 IO 线程，结果仅驻留内存。
     */
    suspend fun analyze(
        context: Context,
        uri: Uri,
        maxSamples: Int = 18,
        onProgress: (Int) -> Unit = {}
    ): Result<VideoTimelineResult> = withContext(Dispatchers.IO) {
        if (!CapabilityGuard.isOn("video_timeline")) {
            return@withContext Result.failure(IllegalStateException("动眼·长视频时间轴能力卡已关闭"))
        }
        val started = System.nanoTime()
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("VideoTimeline") {
            val retriever = MediaMetadataRetriever()
            val duration: Long
            val frames = ArrayList<VideoFrameSample>()
            try {
                retriever.setDataSource(context, uri)
                duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull() ?: 0L
                if (duration > 0) {
                    val count = maxSamples.coerceIn(4, 48)
                    var prev: IntArray? = null
                    for (i in 0 until count) {
                        val timeMs = if (count == 1) 0L else duration * i / (count - 1)
                        val bmp = retriever.getFrameAtTime(timeMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        if (bmp != null) {
                            val luma = lumaGrid(bmp, 24)
                            val score = VideoTimelineEngine.sceneScore(prev, luma)
                            prev = luma
                            val ocr = if (CapabilityGuard.isOn("vision_ocr")) {
                                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("VideoTimeline") {
                                    OcrEngine.recognize(bmp).blocks.joinToString(" ") { it.text }
                                }.getOrDefault("")
                            } else ""
                            frames.add(VideoFrameSample(timeMs, luma, ocr, score))
                            if (bmp.width > 256) com.shadow.allthings.diagnostics.ErrorCenter.runCatching("VideoTimeline") { bmp.recycle() }
                        }
                        onProgress((i + 1) * 100 / count)
                    }
                }
            } finally {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("VideoTimeline") { retriever.release() }
            }
            val cues = if (CapabilityGuard.isOn("voice_dialog")) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("VideoTimeline") { transcribeNative(context, uri) }.getOrDefault(emptyList())
            } else emptyList()
            val elapsed = (System.nanoTime() - started) / 1_000_000
            val result = VideoTimelineEngine.build(
                durationMs = duration,
                frames = frames,
                cues = cues,
                title = uri.lastPathSegment ?: "本地视频",
                elapsedMs = elapsed
            )
            latest = result
            lastError = null
            onProgress(100)
            result
        }.onFailure { lastError = it.message ?: it.javaClass.simpleName }
    }

    /** 把视频解析出的专业知识点经 StoragePolicy 过滤后交给知识库。 */
    fun professionalSegments(result: VideoTimelineResult): List<String> =
        result.segments.map { it.plainText().trim() }.filter { text ->
            text.length >= 20 &&
                com.shadow.allthings.core.StoragePolicy.decide(
                    com.shadow.allthings.core.StoreKind.KNOWLEDGE, text
                ) == com.shadow.allthings.core.StoreDecision.STORE
        }

    private fun lumaGrid(bitmap: Bitmap, size: Int): IntArray {
        val scaled = Bitmap.createScaledBitmap(bitmap, size, size, true)
        val pixels = IntArray(size * size)
        scaled.getPixels(pixels, 0, size, 0, 0, size, size)
        if (scaled !== bitmap) com.shadow.allthings.diagnostics.ErrorCenter.runCatching("VideoTimeline") { scaled.recycle() }
        return IntArray(pixels.size) { i ->
            val p = pixels[i]
            ((p shr 16 and 0xFF) * 299 + (p shr 8 and 0xFF) * 587 + (p and 0xFF) * 114) / 1000
        }
    }

    /** 用 MediaExtractor/MediaCodec 解码音轨为 16k 单声道 PCM，再喂端侧 NativeChineseAsrEngine 离线听写。 */
    private fun transcribeNative(context: Context, uri: Uri): List<SpeechCue> {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            var trackIndex = -1
            var mime = ""
            for (i in 0 until extractor.trackCount) {
                val m = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: ""
                if (m.startsWith("audio/")) {
                    trackIndex = i
                    mime = m
                    break
                }
            }
            if (trackIndex < 0 || mime.isBlank()) return emptyList()
            extractor.selectTrack(trackIndex)
            val format = extractor.getTrackFormat(trackIndex)
            var sampleRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE))
                format.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 16000
            var channels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT))
                format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 1
            val decoder = MediaCodec.createDecoderByType(mime)
            codec = decoder
            decoder.configure(format, null, null, 0)
            decoder.start()
            val info = MediaCodec.BufferInfo()
            val out = ArrayList<SpeechCue>()
            var inputDone = false
            var idle = 0
            val pending = ArrayList<Short>(64000)
            var chunkStartMs = 0L
            var lastCueMs = 0L
            fun flushChunk(endMs: Long) {
                if (pending.isEmpty()) return
                val pcm = pending.toShortArray()
                pending.clear()
                val text = com.shadow.allthings.speech.NativeChineseSpeechDecoder.decode(pcm, context).text.trim()
                if (text.isNotBlank()) {
                    out.add(SpeechCue(chunkStartMs, endMs.coerceAtLeast(chunkStartMs + 1000), text))
                    lastCueMs = endMs
                }
            }
            while (true) {
                if (!inputDone) {
                    val inIdx = decoder.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val buffer: ByteBuffer? = decoder.getInputBuffer(inIdx)
                        val size = if (buffer != null) extractor.readSampleData(buffer, 0) else -1
                        if (size < 0) {
                            decoder.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                var outIdx = decoder.dequeueOutputBuffer(info, 10_000)
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = decoder.outputFormat
                    if (f.containsKey(MediaFormat.KEY_SAMPLE_RATE)) sampleRate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    if (f.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    outIdx = decoder.dequeueOutputBuffer(info, 10_000)
                }
                if (outIdx >= 0) {
                    idle = 0
                    val nowMs = info.presentationTimeUs / 1000
                    val buffer = decoder.getOutputBuffer(outIdx)
                    if (buffer != null && info.size > 0) {
                        val raw = ByteArray(info.size)
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        buffer.get(raw)
                        val pcmBytes = resampleMono16k(raw, sampleRate, channels)
                        val bb = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
                        if (pending.isEmpty()) chunkStartMs = nowMs
                        while (bb.remaining() >= 2) pending.add(bb.short)
                        if (pending.size >= 64000) {
                            flushChunk(nowMs)
                            chunkStartMs = nowMs
                        }
                    }
                    val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    decoder.releaseOutputBuffer(outIdx, false)
                    if (eos) break
                } else if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    idle++
                    if (inputDone && idle > 80) break
                }
            }
            flushChunk(lastCueMs + 1000)
            return out
        } finally {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("VideoTimeline") { codec?.stop() }
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("VideoTimeline") { codec?.release() }
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("VideoTimeline") { extractor.release() }
        }
    }

    private fun resampleMono16k(raw: ByteArray, sampleRate: Int, channels: Int): ByteArray {
        val ch = channels.coerceAtLeast(1)
        if (raw.size < 2 * ch) return ByteArray(0)
        val bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        val frames = raw.size / (2 * ch)
        val mono = ShortArray(frames)
        for (i in 0 until frames) {
            var sum = 0
            for (c in 0 until ch) sum += bb.short.toInt()
            mono[i] = (sum / ch).toShort()
        }
        val srcRate = sampleRate.coerceAtLeast(8000)
        val outSamples = if (srcRate == 16000) mono.copyOf() else {
            val n = (mono.size.toLong() * 16000 / srcRate).toInt().coerceAtLeast(1)
            ShortArray(n) { i ->
                val pos = i.toDouble() * srcRate / 16000.0
                val i0 = pos.toInt().coerceIn(0, mono.size - 1)
                val i1 = (i0 + 1).coerceAtMost(mono.size - 1)
                val frac = pos - pos.toInt()
                (mono[i0] * (1 - frac) + mono[i1] * frac).toInt().toShort()
            }
        }
        val out = ByteArray(outSamples.size * 2)
        val bbOut = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        for (s in outSamples) bbOut.putShort(s)
        return out
    }
}
