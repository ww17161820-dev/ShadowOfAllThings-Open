package com.shadow.allthings.speech

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max

/**
 * 端侧中文语音识别引擎（NativeChineseAsrEngine）。
 *
 * 全链路纯端侧：AudioRecord 16kHz 实时采集 → 能量 VAD 端点检测 → MFCC 声学特征 →
 * 内置中文声学频谱字典（短语 + 410 音节模板）DTW 解码 → 中文文字。
 * 与系统可用 SpeechRecognizer 并轨运行，不依赖 Google 服务、不需要导入或下载任何外部文件。
 */
class NativeChineseAsrEngine(private val context: Context) {

    var onPartial: ((String) -> Unit)? = null
    var onFinal: ((String) -> Unit)? = null
    var onError: ((String) -> Unit)? = null
    /** 播报期间检测到用户开口：≤100ms 触发打断，通知上层立即停播。 */
    var onBargeIn: (() -> Unit)? = null

    @Volatile
    var lastError: String? = null
        private set

    @Volatile
    private var running = false

    val isListening: Boolean get() = running

    private var audioRecord: AudioRecord? = null
    private var aec: AcousticEchoCanceler? = null
    private var worker: Thread? = null
    private val main = Handler(Looper.getMainLooper())
    private val decodePool = Executors.newSingleThreadExecutor { r -> Thread(r, "shadow-asr-decode").apply { isDaemon = true } }
    private val decoding = AtomicBoolean(false)

    fun isReady(): Boolean {
        NativeChineseLexicon.ensureLoaded(context)
        return NativeChineseLexicon.charMap().isNotEmpty()
    }

    fun status(): String =
        if (isReady()) "端侧中文语音识别引擎已就绪（内置声学频谱字典 · 离线开箱即用）"
        else "端侧中文语音识别引擎初始化中"

    /** 预构建声学频谱模板（后台调用，避免首次说话才解码）。 */
    fun warmup(): Boolean = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("NativeChineseAsrEngine") {
        NativeChineseSpeechDecoder.ensureBuilt(context)
    }.getOrDefault(false)

    fun ensureLoaded(): Boolean = isReady() && warmup()

    fun startListening(): Boolean {
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("voice_dialog")) {
            lastError = "语音对话能力卡已关闭"
            onError?.invoke(lastError!!)
            return false
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            lastError = "缺少麦克风权限"
            onError?.invoke(lastError!!)
            return false
        }
        if (running) return true
        if (!ensureLoaded()) {
            lastError = "端侧声学字典初始化失败"
            onError?.invoke(lastError!!)
            return false
        }
        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuffer <= 0) {
            lastError = "设备不支持 16kHz 单声道录音"
            onError?.invoke(lastError!!)
            return false
        }
        val record = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("NativeChineseAsrEngine") {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                max(minBuffer * 2, 16384)
            )
        }.getOrElse {
            lastError = "无法创建录音器：${it.message}"
            onError?.invoke(lastError!!)
            return false
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { record.release() }
            lastError = "录音器初始化失败（检查麦克风权限）"
            onError?.invoke(lastError!!)
            return false
        }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("NativeChineseAsrEngine") {
            if (AcousticEchoCanceler.isAvailable()) {
                aec = AcousticEchoCanceler.create(record.audioSessionId)
                aec?.enabled = true
            }
        }
        audioRecord = record
        running = true
        lastError = null
        runCatching { record.startRecording() }.onFailure {
            running = false
            runCatching { record.release() }
            audioRecord = null
            lastError = "开始录音失败：${it.message}"
            onError?.invoke(lastError!!)
            return false
        }
        worker = Thread({ captureLoop(record) }, "shadow-native-asr").apply { start() }
        return true
    }

    fun stopListening() {
        if (!running && worker == null) return
        running = false
        runCatching { audioRecord?.stop() }
        runCatching { worker?.join(500) }
        runCatching { aec?.enabled = false; aec?.release() }
        aec = null
        runCatching { audioRecord?.release() }
        audioRecord = null
        worker = null
    }

    /** 媒体文件/视频音轨的离线转写入口（16k 单声道 PCM）。 */
    fun transcribePcm(pcm: ShortArray): String {
        if (!NativeChineseSpeechDecoder.ensureBuilt(context)) return ""
        val n = pcm.size
        if (n < 3200) return ""
        val chunk = 16000 * 4
        val sb = StringBuilder()
        var pos = 0
        while (pos < n) {
            val end = minOf(n, pos + chunk)
            val slice = pcm.copyOfRange(pos, end)
            val r = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("NativeChineseAsrEngine") {
                NativeChineseSpeechDecoder.decode(slice, context)
            }.getOrNull()
            if (r != null && r.text.isNotBlank()) sb.append(r.text)
            pos = end
        }
        return sb.toString().trim()
    }

    private fun captureLoop(record: AudioRecord) {
        val frame = ShortArray(320)             // 20ms
        val segment = ArrayList<Short>(16000 * 3)
        val preRoll = ArrayDeque<ShortArray>()
        var speaking = false
        var speechFrames = 0
        var silenceFrames = 0
        var noiseFloor = 260.0
        var lastPartialAt = 0L
        var lastPartialText = ""
        var startedAt = 0L
        var bargeFrames = 0
        var bargeCooldownUntil = 0L

        fun reset() {
            segment.clear()
            preRoll.clear()
            speaking = false
            speechFrames = 0
            silenceFrames = 0
            lastPartialAt = 0L
            lastPartialText = ""
            startedAt = 0L
        }

        try {
            while (running) {
                val read = record.read(frame, 0, frame.size)
                if (read <= 0) continue
                // v3.1.1 热更新配置：每帧实时读取，语音灵敏度/打断阈值/静音收句 0 秒生效
                val liveCfg = com.shadow.allthings.debug.LiveRuntimeConfig.current()
                val sensitivity = liveCfg.asrSensitivity.coerceIn(0.2f, 2.5f)
                val bargeThreshold = max(noiseFloor * 4.0, liveCfg.bargeInThreshold)
                val bargeRequired = liveCfg.bargeInFrames.coerceIn(2, 20)
                val silenceLimit = (liveCfg.asrSilenceMs.coerceIn(120, 2000) / 20).coerceIn(3, 150)
                // 播报期间：默认丢弃麦克风采样防止自听；但持续高能量人声达到门限帧数触发插嘴打断
                if (VoicePlaybackState.speaking) {
                    if (speaking) reset()
                    preRoll.clear()
                    speechFrames = 0
                    val playRms = ChineseSpeechDsp.rms(frame, 0, read)
                    val nowMs = System.currentTimeMillis()
                    // 播报刚启动的 120ms 内不判断，避开扬声器起音回声
                    val onsetGuard = nowMs - VoicePlaybackState.lastSpokenAt < 120L
                    if (!onsetGuard && nowMs > bargeCooldownUntil && playRms > bargeThreshold) {
                        bargeFrames++
                        if (bargeFrames >= bargeRequired) {
                            bargeFrames = 0
                            bargeCooldownUntil = nowMs + 450L
                            main.post { onBargeIn?.invoke() }
                        }
                    } else {
                        bargeFrames = 0
                    }
                    noiseFloor = (noiseFloor * 0.98 + 180.0 * 0.02).coerceAtLeast(80.0)
                    continue
                }
                bargeFrames = 0
                val rms = ChineseSpeechDsp.rms(frame, 0, read)
                val threshold = max(noiseFloor * 2.5, 520.0) / sensitivity
                if (!speaking) {
                    if (rms > threshold) {
                        speechFrames++
                        preRoll.addLast(frame.copyOf(read))
                        while (preRoll.size > 22) preRoll.removeFirst()
                        if (speechFrames >= 2) {
                            speaking = true
                            silenceFrames = 0
                            startedAt = System.currentTimeMillis()
                            segment.clear()
                            for (fr in preRoll) for (v in fr) segment.add(v)
                            preRoll.clear()
                        }
                    } else {
                        speechFrames = 0
                        preRoll.clear()
                        noiseFloor = (noiseFloor * 0.96 + rms * 0.04).coerceAtLeast(80.0)
                    }
                } else {
                    for (i in 0 until read) segment.add(frame[i])
                    if (rms < threshold * 0.55) {
                        silenceFrames++
                    } else {
                        silenceFrames = 0
                    }
                    val tooLong = segment.size > SAMPLE_RATE * 8
                    val tooLongSilence = silenceFrames >= silenceLimit
                    if (tooLongSilence || tooLong) {
                        val copy = segment.toShortArray()
                        reset()
                        submitDecode(copy, final = true)
                    } else {
                        val now = System.currentTimeMillis()
                        if (now - lastPartialAt >= 420 && segment.size >= 2880 && decoding.compareAndSet(false, true)) {
                            lastPartialAt = now
                            val copy = segment.toShortArray()
                            val prev = lastPartialText
                            decodePool.execute {
                                try {
                                    val r = NativeChineseSpeechDecoder.decodePartial(copy, context)
                                    if (r.text.isNotBlank() && r.text != prev && speaking && running) {
                                        lastPartialText = r.text
                                        main.post { onPartial?.invoke(r.text) }
                                    }
                                } catch (t: Throwable) {
                                    Log.w(TAG, "partial decode failed", t)
                                } finally {
                                    decoding.set(false)
                                }
                            }
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "端侧语音采集中断", t)
            if (running) {
                lastError = "端侧语音采集中断：${t.message}"
                main.post { onError?.invoke(lastError!!) }
            }
        } finally {
            if (speaking && segment.size >= 1600) {
                val tail = segment.toShortArray()
                submitDecode(tail, final = true)
            }
        }
    }

    private fun submitDecode(pcm: ShortArray, final: Boolean) {
        decodePool.execute {
            try {
                val r = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("NativeChineseAsrEngine") {
                    NativeChineseSpeechDecoder.decode(pcm, context)
                }.getOrNull()
                val fallback = if (r?.text.isNullOrBlank()) {
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("NativeChineseAsrEngine") {
                        NativeChineseSpeechDecoder.decodePartial(pcm, context)
                    }.getOrNull()
                } else null
                val text = r?.text?.takeIf { it.isNotBlank() } ?: fallback?.text.orEmpty()
                main.post {
                    if (text.isNotBlank()) {
                        onPartial?.invoke("")
                        onFinal?.invoke(text)
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "decode failed", t)
            }
        }
    }

    companion object {
        private const val TAG = "NativeChineseAsr"
        private const val SAMPLE_RATE = 16000
    }
}
