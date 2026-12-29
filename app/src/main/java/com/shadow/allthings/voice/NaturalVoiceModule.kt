package com.shadow.allthings.voice

import com.shadow.allthings.digital.LifePhase
import com.shadow.allthings.digital.RhythmPhase
import java.util.TreeMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * v5.1 阶段 7B：拟人自然语音模块（自然声带 + 耳膜声学前端）。
 *
 * 1) 声学前端（纯手写算法，对标 WebRTC 级纯算法前端的核心环节，不引入任何第三方引擎）：
 *    - 自适应谱减降噪（噪声谱在线估计 + 过减因子 + 谱底保护 + 重叠相加重建）；
 *    - 自动增益控制 AGC（目标 RMS、攻/放包络、峰值保护）；
 *    - 多频段能量（低/中/高）+ 过零率双门限 VAD 端点检测；
 *    - 外放回声抑制状态机（播放 / 回声保护 / 尾音保护 / 双讲 / 打断）；
 *    - 10ms 帧 × 3 帧确认 = 30ms 级全双工随时打断（目标 ≤ 50ms）。
 * 2) ToBI 四级韵律边界（词内连读 / 短语微停 / 分句换气 / 句末长停）：
 *    - 疑问句尾音上扬、感叹句加重、数字与关键结论放慢强调；
 *    - 联动生命相位情绪声线、思考期自然口语暖场、个人口音同音词纠错。
 *
 * 所有算法纯 Kotlin、确定性、可在 JVM 单测复现；真机麦克风/扬声器时延需真机复核。
 */
data class FrameFeatures(
    val rms: Double,
    val zeroCrossingRate: Double,
    val lowPower: Double,
    val midPower: Double,
    val highPower: Double,
    val totalPower: Double,
    val speechBandRatio: Double,
    val speechLike: Boolean
) {
    fun line(): String =
        "RMS=${"%.1f".format(rms)} ZCR=${"%.3f".format(zeroCrossingRate)} " +
            "频带(低/中/高)=${"%.3f".format(lowPower)}/${"%.3f".format(midPower)}/${"%.3f".format(highPower)} " +
            "语音带占比=${"%.2f".format(speechBandRatio)}"
}

/** 纯时域频带 + 过零率特征提取：低通 300Hz / 2000Hz 一阶滤波切分低中高频带，避免每帧重 FFT。 */
object AcousticFeatures {
    private const val SAMPLE_RATE = 16000.0
    private val ALPHA_LOW = exp(-2.0 * PI * 300.0 / SAMPLE_RATE)
    private val ALPHA_MID = exp(-2.0 * PI * 2000.0 / SAMPLE_RATE)

    fun extract(pcm: ShortArray): FrameFeatures {
        if (pcm.isEmpty()) {
            return FrameFeatures(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, false)
        }
        var totalSq = 0.0
        var lowSq = 0.0
        var lowMidSq = 0.0
        var lowState = 0.0
        var lowMidState = 0.0
        var zeroCross = 0
        var lastNonNegative = pcm[0] >= 0
        for (i in pcm.indices) {
            val x = pcm[i] / 32768.0
            totalSq += x * x
            val nonNegative = pcm[i] >= 0
            if (i > 0 && nonNegative != lastNonNegative) zeroCross++
            lastNonNegative = nonNegative
            lowState = (1.0 - ALPHA_LOW) * x + ALPHA_LOW * lowState
            lowMidState = (1.0 - ALPHA_MID) * x + ALPHA_MID * lowMidState
            lowSq += lowState * lowState
            lowMidSq += lowMidState * lowMidState
        }
        val n = pcm.size.toDouble()
        val total = totalSq / n
        val low = (lowSq / n).coerceAtLeast(0.0)
        val lowMid = (lowMidSq / n).coerceAtLeast(0.0)
        val mid = (lowMid - low).coerceAtLeast(0.0)
        val high = (total - lowMid).coerceAtLeast(0.0)
        val zcr = if (pcm.size > 1) zeroCross.toDouble() / (pcm.size - 1) else 0.0
        val ratio = if (total > 1e-12) ((low + mid) / total).coerceIn(0.0, 1.0) else 0.0
        return FrameFeatures(
            rms = sqrt(total),
            zeroCrossingRate = zcr,
            lowPower = low,
            midPower = mid,
            highPower = high,
            totalPower = total,
            speechBandRatio = ratio,
            speechLike = false
        )
    }
}

/** 自适应谱减降噪：FFT 噪声谱在线估计 + 谱底保护 + Hann 窗重叠相加重建。 */
class AdaptiveSpectralDenoiser(
    private val fftSize: Int = 256,
    private val hopSize: Int = 128,
    private val overSubtraction: Float = 1.8f,
    private val floorRatio: Float = 0.02f,
    private val noiseAlpha: Float = 0.92f
) {
    private val window = FloatArray(fftSize) { i ->
        (0.5 - 0.5 * cos(2.0 * PI * i / (fftSize - 1))).toFloat()
    }
    private val bins = fftSize / 2 + 1
    private val noisePsd = FloatArray(bins)
    private var noiseReady = false
    private var frameCount = 0L

    fun framesProcessed(): Long = frameCount

    fun reset() {
        java.util.Arrays.fill(noisePsd, 0f)
        noiseReady = false
        frameCount = 0L
    }

    /**
     * 输入 16kHz 单声道 PCM，返回同长度降噪后 PCM。
     * speechHint=true 时冻结噪声谱估计（适合已确认含语音的整段输入）。
     */
    fun process(pcm: ShortArray, speechHint: Boolean = false): ShortArray {
        if (pcm.isEmpty()) return ShortArray(0)
        val out = FloatArray(pcm.size)
        val weight = FloatArray(pcm.size)
        val re = FloatArray(fftSize)
        val im = FloatArray(fftSize)
        var offset = 0
        while (offset < pcm.size) {
            var count = 0
            for (i in 0 until fftSize) {
                val idx = offset + i
                val sample = if (idx < pcm.size) {
                    count++
                    pcm[idx] / 32768f
                } else 0f
                re[i] = sample * window[i]
                im[i] = 0f
            }
            if (count == 0) break
            fftInPlace(re, im)
            if (!noiseReady) {
                for (k in 0 until bins) {
                    noisePsd[k] = re[k] * re[k] + im[k] * im[k]
                }
                noiseReady = true
            } else if (!speechHint) {
                for (k in 0 until bins) {
                    val power = re[k] * re[k] + im[k] * im[k]
                    noisePsd[k] = noiseAlpha * noisePsd[k] + (1f - noiseAlpha) * power
                }
            }
            for (k in 0 until bins) {
                val power = re[k] * re[k] + im[k] * im[k]
                val clean = max(power - overSubtraction * noisePsd[k], floorRatio * power)
                val gain = sqrt(clean / max(power, 1e-12f))
                val mag = sqrt(power)
                val targetMag = mag * gain
                val scale = if (mag > 1e-9f) targetMag / mag else 0f
                re[k] *= scale
                im[k] *= scale
                if (k in 1 until fftSize / 2) {
                    val mirror = fftSize - k
                    re[mirror] = re[k]
                    im[mirror] = -im[k]
                }
            }
            for (k in 0 until fftSize) im[k] = -im[k]
            fftInPlace(re, im)
            for (i in 0 until fftSize) {
                val idx = offset + i
                if (idx < pcm.size) {
                    val sample = (re[i] / fftSize) * window[i]
                    out[idx] += sample
                    weight[idx] += window[i] * window[i]
                }
            }
            offset += hopSize
            frameCount++
        }
        val result = ShortArray(pcm.size)
        for (i in pcm.indices) {
            val w = if (weight[i] > 1e-4f) weight[i] else 1f
            val value = (out[i] / w) * 32768f
            result[i] = value.coerceIn(-32768f, 32767f).toInt().toShort()
        }
        return result
    }
}

/** 自动增益控制：目标 RMS 包络跟踪 + 攻放平滑 + 峰值保护。 */
class AdaptiveGainControl(
    private val targetRms: Double = 5000.0,
    private val minGain: Float = 0.25f,
    private val maxGain: Float = 4.0f,
    private val attack: Float = 0.25f,
    private val release: Float = 0.02f,
    private val maxPeak: Float = 0.96f
) {
    @Volatile
    var lastGain: Float = 1.0f
        private set
    private var envelope: Double = 0.0

    fun reset() {
        lastGain = 1.0f
        envelope = 0.0
    }

    fun process(pcm: ShortArray): ShortArray {
        if (pcm.isEmpty()) return ShortArray(0)
        val rms = rmsOf(pcm)
        envelope = if (envelope <= 0.0) rms else envelope * 0.7 + rms * 0.3
        val desired: Float = if (envelope < 1.0) 1.0f
        else (targetRms / envelope).coerceIn(minGain.toDouble(), maxGain.toDouble()).toFloat()
        val coeff = if (desired > lastGain) attack else release
        lastGain = (lastGain + (desired - lastGain) * coeff).coerceIn(minGain, maxGain)
        val out = ShortArray(pcm.size)
        var rawPeak = 0f
        for (i in pcm.indices) {
            val scaled = (pcm[i] / 32768f) * lastGain
            rawPeak = max(rawPeak, abs(scaled))
            out[i] = (scaled.coerceIn(-maxPeak, maxPeak) * 32767f).toInt().toShort()
        }
        if (rawPeak > maxPeak) {
            // 下一帧主动回退，避免连续削波
            lastGain = (lastGain * 0.8f).coerceAtLeast(minGain)
        }
        return out
    }

    private fun rmsOf(pcm: ShortArray): Double {
        var sum = 0.0
        for (v in pcm) {
            val x = v.toDouble()
            sum += x * x
        }
        return sqrt(sum / pcm.size)
    }
}

enum class VadState(val label: String) { SILENCE("静音"), SPEECH("说话") }

data class VadResult(
    val features: FrameFeatures,
    val event: MultiBandVad.Event,
    val speechActive: Boolean,
    val threshold: Double,
    val noiseFloor: Double
)

/** 多频段能量 + 过零率双门限 VAD：能量、过零率、语音频带占比三条件同时满足才判为人声。 */
class MultiBandVad(
    val frameMs: Int = 10,
    private val calibrateFrames: Int = 8,
    private val minEnergy: Double = 0.0025,
    private val noiseMultiplier: Double = 3.0,
    private val maxZcr: Double = 0.32,
    private val minSpeechBandRatio: Double = 0.6,
    private val silenceHangoverMs: Long = 300L,
    private val minSpeechMs: Long = 60L
) {
    enum class Event(val label: String) { NONE("无"), SPEECH_START("开口"), SPEECH_END("句末") }

    @Volatile
    var noiseFloor: Double = 0.0008
        private set
    @Volatile
    var state: VadState = VadState.SILENCE
        private set
    @Volatile
    var calibratedFrames: Int = 0
        private set

    private var inSpeech = false
    private var speechStartedAt = 0L
    private var lastSpeechAt = 0L
    private var speechFrames = 0

    fun reset() {
        noiseFloor = 0.0008
        state = VadState.SILENCE
        calibratedFrames = 0
        inSpeech = false
        speechStartedAt = 0L
        lastSpeechAt = 0L
        speechFrames = 0
    }

    fun threshold(): Double = max(minEnergy, noiseFloor * noiseMultiplier)

    fun process(pcm: ShortArray, nowMs: Long): VadResult {
        val features = AcousticFeatures.extract(pcm)
        val speechLike = features.totalPower >= threshold() &&
            features.zeroCrossingRate <= maxZcr &&
            features.speechBandRatio >= minSpeechBandRatio
        if (calibratedFrames < calibrateFrames) {
            if (!speechLike) {
                noiseFloor = if (calibratedFrames == 0) features.totalPower.coerceAtLeast(0.0002)
                else noiseFloor * 0.7 + features.totalPower * 0.3
            }
            calibratedFrames++
            return VadResult(features, Event.NONE, inSpeech, threshold(), noiseFloor)
        }
        if (!speechLike && !inSpeech) {
            noiseFloor = noiseFloor * 0.92 + features.totalPower * 0.08
        }
        if (speechLike) {
            val start = !inSpeech
            if (start) {
                inSpeech = true
                state = VadState.SPEECH
                speechStartedAt = nowMs
                speechFrames = 0
            }
            lastSpeechAt = nowMs
            speechFrames++
            return VadResult(
                features,
                if (start) Event.SPEECH_START else Event.NONE,
                true,
                threshold(),
                noiseFloor
            )
        }
        if (inSpeech) {
            val silentMs = nowMs - lastSpeechAt
            if (silentMs >= silenceHangoverMs) {
                val duration = (lastSpeechAt - speechStartedAt) + frameMs
                inSpeech = false
                state = VadState.SILENCE
                speechFrames = 0
                return VadResult(
                    features,
                    if (duration >= minSpeechMs) Event.SPEECH_END else Event.NONE,
                    false,
                    threshold(),
                    noiseFloor
                )
            }
            return VadResult(features, Event.NONE, true, threshold(), noiseFloor)
        }
        return VadResult(features, Event.NONE, false, threshold(), noiseFloor)
    }
}

/** 全双工打断：10ms 帧连续 3 帧（30ms）确认，目标 ≤ 50ms。 */
class FullDuplexInterrupt(
    val frameMs: Int = 10,
    val requiredFrames: Int = 3,
    private val energyThreshold: Double = 0.010,
    private val maxZcr: Double = 0.35,
    private val minSpeechBandRatio: Double = 0.55
) {
    private var hotFrames = 0
    @Volatile
    var lastLatencyMs: Long = 0L
        private set
    @Volatile
    var triggers: Long = 0L
        private set

    val targetMs: Int = 50
    val configuredLatencyMs: Int get() = frameMs * requiredFrames

    fun reset() {
        hotFrames = 0
        lastLatencyMs = 0L
    }

    fun feed(pcm: ShortArray): Boolean {
        val f = AcousticFeatures.extract(pcm)
        val voiceLike = f.totalPower >= energyThreshold &&
            f.zeroCrossingRate <= maxZcr &&
            f.speechBandRatio >= minSpeechBandRatio
        if (voiceLike) {
            hotFrames++
            if (hotFrames >= requiredFrames) {
                lastLatencyMs = hotFrames.toLong() * frameMs
                hotFrames = 0
                triggers++
                return true
            }
        } else {
            hotFrames = 0
        }
        return false
    }
}

enum class EchoState(val label: String) {
    IDLE("空闲"),
    PLAYBACK("播报中"),
    ECHO_GUARD("回声保护"),
    TAIL_GUARD("尾音保护"),
    DOUBLE_TALK("双讲"),
    INTERRUPTED("已打断")
}

data class EchoDecision(
    val state: EchoState,
    val suppress: Boolean,
    val allowUserSpeech: Boolean,
    val interrupted: Boolean,
    val reason: String
)

/** 回声抑制状态机：播放期抑制自播声、尾音保护窗兜底，用户持续开口则按 30ms 级打断。 */
class EchoSuppressionMachine(
    val interrupt: FullDuplexInterrupt = FullDuplexInterrupt(),
    private val echoTailMs: Long = 800L,
    private val echoOverlapThreshold: Double = 0.6
) {
    @Volatile
    var state: EchoState = EchoState.IDLE
        private set
    @Volatile
    var playing: Boolean = false
        private set

    private var lastSpoken: String = ""
    private var playbackStartedAt: Long = 0L
    private var playbackEndedAt: Long = 0L
    private val transitions = ArrayDeque<EchoState>()

    fun transitions(): List<EchoState> = transitions.toList()

    private fun move(next: EchoState) {
        if (state == next) return
        state = next
        transitions.addLast(next)
        while (transitions.size > 64) transitions.removeFirst()
    }

    fun onPlaybackStart(text: String, nowMs: Long) {
        playing = true
        lastSpoken = text.filter { it.isLetterOrDigit() }
        playbackStartedAt = nowMs
        interrupt.reset()
        move(EchoState.PLAYBACK)
    }

    fun onPlaybackStop(nowMs: Long) {
        playing = false
        playbackEndedAt = nowMs
        interrupt.reset()
        move(EchoState.TAIL_GUARD)
    }

    fun forceInterrupt(nowMs: Long) {
        playing = false
        playbackEndedAt = nowMs
        interrupt.reset()
        move(EchoState.INTERRUPTED)
    }

    fun onCaptureFrame(pcm: ShortArray, nowMs: Long): EchoDecision {
        val features = AcousticFeatures.extract(pcm)
        if (playing) {
            if (interrupt.feed(pcm)) {
                playing = false
                playbackEndedAt = nowMs
                move(EchoState.INTERRUPTED)
                return EchoDecision(
                    state = state,
                    suppress = false,
                    allowUserSpeech = true,
                    interrupted = true,
                    reason = "检测到用户持续开口，${interrupt.lastLatencyMs}ms 打断播报"
                )
            }
            move(EchoState.ECHO_GUARD)
            return EchoDecision(
                state = state,
                suppress = true,
                allowUserSpeech = false,
                interrupted = false,
                reason = "播报期回声抑制（能量=${"%.4f".format(features.totalPower)}，待 ${interrupt.requiredFrames} 帧确认打断）"
            )
        }
        val inTail = nowMs - playbackEndedAt <= echoTailMs
        if (inTail) {
            move(EchoState.TAIL_GUARD)
            val clearlyUser = features.totalPower >= 0.02 &&
                features.zeroCrossingRate <= 0.35 &&
                features.speechBandRatio >= 0.55
            return if (!clearlyUser) {
                EchoDecision(state, suppress = true, allowUserSpeech = false, interrupted = false, reason = "播报尾音保护窗内抑制")
            } else {
                move(EchoState.IDLE)
                EchoDecision(state, suppress = false, allowUserSpeech = true, interrupted = false, reason = "尾音窗内检测到明确用户语音，放行")
            }
        }
        move(EchoState.IDLE)
        return EchoDecision(state, suppress = false, allowUserSpeech = true, interrupted = false, reason = "回声窗口结束")
    }

    fun onTranscript(text: String, nowMs: Long): EchoDecision {
        val clean = text.filter { it.isLetterOrDigit() }
        val tail = !playing && nowMs - playbackEndedAt <= echoTailMs
        if (!playing && !tail) {
            move(EchoState.IDLE)
            return EchoDecision(state, suppress = false, allowUserSpeech = true, interrupted = false, reason = "无播放回声窗口")
        }
        val overlap = if (lastSpoken.isEmpty() || clean.isEmpty()) 0.0
        else clean.count { it in lastSpoken }.toDouble() / clean.length
        val echoLike = clean.isNotEmpty() && overlap >= echoOverlapThreshold
        if (playing) {
            if (echoLike) {
                move(EchoState.ECHO_GUARD)
                return EchoDecision(state, suppress = true, allowUserSpeech = false, interrupted = false, reason = "转写与播报内容重合 ${"%.0f".format(overlap * 100)}%，判定为回声")
            }
            playing = false
            playbackEndedAt = nowMs
            interrupt.reset()
            move(EchoState.INTERRUPTED)
            return EchoDecision(state, suppress = false, allowUserSpeech = true, interrupted = true, reason = "播报期收到非回声人声，立即打断")
        }
        if (echoLike) {
            move(EchoState.TAIL_GUARD)
            return EchoDecision(state, suppress = true, allowUserSpeech = false, interrupted = false, reason = "尾音保护窗内转写为回放内容，抑制")
        }
        move(EchoState.IDLE)
        return EchoDecision(state, suppress = false, allowUserSpeech = true, interrupted = false, reason = "尾音保护窗内收到新语音，放行")
    }
}

// ------------------------------------------------------------ ToBI 四级韵律

enum class TobiBoundary(val breakIndex: Int, val label: String, val defaultPauseMs: Int) {
    WORD_INTERNAL(1, "词内连读", 0),
    PHRASE_MICRO(2, "短语微停", 60),
    CLAUSE_BREATH(3, "分句换气", 140),
    SENTENCE_FINAL(4, "句末长停", 320)
}

data class ProsodyBoundary(
    val charIndex: Int,
    val boundary: TobiBoundary,
    val pauseMs: Int,
    val reason: String
)

data class ProsodySegment(
    val text: String,
    val boundaryAfter: TobiBoundary?,
    val pauseMs: Int,
    val rate: Float,
    val pitch: Float,
    val volume: Float,
    val emphasized: Boolean
)

/** ToBI 四级韵律边界自动标注：标点定分句/句末，长短语插微停，词间标词内连读。 */
object TobiProsodyAnnotator {
    private val CLAUSE_PUNCT = setOf('，', ',', '；', ';', '：', ':', '、')
    private val FINAL_PUNCT = setOf('。', '！', '？', '!', '?', '…')
    private val BREAK_WORDS = listOf(
        "以及", "并且", "但是", "所以", "因为", "如果", "那么", "此外", "同时",
        "另外", "比如", "其中", "通过", "对于", "然后", "接着", "而且", "不过", "还有"
    )
    private const val PHRASE_LIMIT = 10

    fun annotate(text: String): List<ProsodyBoundary> {
        if (text.isBlank()) return emptyList()
        val map = TreeMap<Int, ProsodyBoundary>()
        for (i in text.indices) {
            val c = text[i]
            when {
                c in FINAL_PUNCT -> {
                    if (c == '…' && i >= 2 && text[i - 1] == '…' && text[i - 2] == '…') continue
                    putBoundary(
                        map, text.length, i + 1, TobiBoundary.SENTENCE_FINAL,
                        TobiBoundary.SENTENCE_FINAL.defaultPauseMs, "句末标点 $c"
                    )
                }
                c in CLAUSE_PUNCT -> putBoundary(
                    map, text.length, i + 1, TobiBoundary.CLAUSE_BREATH,
                    TobiBoundary.CLAUSE_BREATH.defaultPauseMs, "分句标点 $c"
                )
            }
        }
        var clauseStart = 0
        var i = 0
        while (i <= text.length) {
            val atEnd = i == text.length
            val punct = !atEnd && (text[i] in FINAL_PUNCT || text[i] in CLAUSE_PUNCT)
            if (atEnd || punct) {
                if (i > clauseStart) addClauseBoundaries(text, clauseStart, i, map)
                while (i < text.length && (text[i] in FINAL_PUNCT || text[i] in CLAUSE_PUNCT)) i++
                clauseStart = i
                if (i >= text.length) break
            } else {
                i++
            }
        }
        val last = map.lastEntry()?.value
        if (last == null || last.charIndex < text.length) {
            putBoundary(
                map, text.length, text.length, TobiBoundary.SENTENCE_FINAL,
                TobiBoundary.SENTENCE_FINAL.defaultPauseMs, "句尾收束长停"
            )
        }
        return map.values.toList()
    }

    private fun putBoundary(
        map: TreeMap<Int, ProsodyBoundary>,
        textLength: Int,
        index: Int,
        boundary: TobiBoundary,
        pauseMs: Int,
        reason: String
    ) {
        if (index <= 0) return
        val at = index.coerceAtMost(textLength)
        val existing = map[at]
        if (existing == null || boundary.breakIndex >= existing.boundary.breakIndex) {
            map[at] = ProsodyBoundary(at, boundary, pauseMs, reason)
        }
    }

    private fun addClauseBoundaries(
        text: String,
        start: Int,
        end: Int,
        map: TreeMap<Int, ProsodyBoundary>
    ) {
        val clause = text.substring(start, end)
        val meaningful = clause.count { it.isLetterOrDigit() }
        if (meaningful < 3) return
        var pos = start + 2
        while (pos < end) {
            if (text[pos - 1].isLetterOrDigit() && text[pos].isLetterOrDigit()) {
                putBoundary(map, text.length, pos, TobiBoundary.WORD_INTERNAL, 0, "词间连读")
            }
            pos += 2
        }
        if (meaningful > PHRASE_LIMIT) {
            var cut = -1
            for (word in BREAK_WORDS) {
                val idx = clause.indexOf(word)
                if (idx in 3 until clause.length - 1) {
                    cut = start + idx
                    break
                }
            }
            if (cut < 0) {
                cut = start + ((PHRASE_LIMIT / 2) * 2).coerceAtMost(clause.length - 1)
                while (cut > start + 3 && text.getOrNull(cut - 1)?.isLetterOrDigit() != true) cut--
            }
            if (cut in (start + 1) until end) {
                map[cut] = ProsodyBoundary(
                    cut, TobiBoundary.PHRASE_MICRO,
                    TobiBoundary.PHRASE_MICRO.defaultPauseMs, "长短语微停"
                )
            }
        }
    }
}

data class AccentCorrection(
    val original: String,
    val corrected: String,
    val changes: List<String>
) {
    val changed: Boolean get() = corrected != original
}

/** 个人口音/同音词纠错：只修正常见错写口语词，避免误伤正常句子，幂等可重复调用。 */
object AccentHomophoneFixer {
    private data class Rule(val label: String, val regex: Regex, val replacement: String)

    private val RULES: List<Rule> = listOf(
        Rule("因该→应该", Regex("(?<!原)因该"), "应该"),
        Rule("以经→已经", Regex("(?<![可所加以])以经(?!过|常|典|验)"), "已经"),
        Rule("在次→再次", Regex("(?<!现)在次"), "再次"),
        Rule("在说一遍→再说一遍", Regex("在说一遍"), "再说一遍"),
        Rule("即然→既然", Regex("即然"), "既然"),
        Rule("既使→即使", Regex("既使(?!用)"), "即使"),
        Rule("布署→部署", Regex("布署"), "部署"),
        Rule("辩别→辨别", Regex("辩别"), "辨别"),
        Rule("做业→作业", Regex("做业(?!务)"), "作业"),
        Rule("做文→作文", Regex("做文(?!案|件|章|档)"), "作文"),
        Rule("座佑铭→座右铭", Regex("座佑铭"), "座右铭"),
        Rule("迫不急待→迫不及待", Regex("迫不急待"), "迫不及待"),
        Rule("按耐不住→按捺不住", Regex("按耐不住"), "按捺不住"),
        Rule("甘败下风→甘拜下风", Regex("甘败下风"), "甘拜下风"),
        Rule("走头无路→走投无路", Regex("走头无路"), "走投无路"),
        Rule("你号→你好", Regex("你号(?!码|称)"), "你好"),
        Rule("次饭→吃饭", Regex("(?<![一二三四五六七八九十这那每])次饭"), "吃饭"),
        Rule("老丝→老师", Regex("老丝(?!绸)"), "老师"),
        Rule("那怕→哪怕", Regex("那怕"), "哪怕")
    )

    val knownCorrections: List<Pair<String, String>> = RULES.map { rule ->
        val sample = when {
            rule.label.contains("→") -> rule.label.substringBefore("→")
            else -> rule.label
        }
        sample to rule.replacement
    }

    fun fix(text: String): AccentCorrection {
        var current = text
        val changes = ArrayList<String>()
        for (rule in RULES) {
            val replaced = rule.regex.replace(current, rule.replacement)
            if (replaced != current) {
                changes.add("${rule.label}×${rule.regex.findAll(current).count()}")
                current = replaced
            }
        }
        return AccentCorrection(text, current, changes)
    }
}

data class VoiceMood(
    val rate: Float,
    val pitch: Float,
    val volume: Float,
    val pauseScale: Float,
    val label: String
)

/** 生命相位情绪声线：把节律/生命阶段映射为语速、音高、音量与停顿倍率。 */
object LifePhaseVoice {
    fun mood(lifePhase: LifePhase?, rhythm: RhythmPhase?): VoiceMood = when {
        rhythm == RhythmPhase.THERMAL_THROTTLE || lifePhase == LifePhase.TIRED ->
            VoiceMood(0.88f, 0.94f, 0.82f, 1.15f, "降载低耗柔和声线")
        rhythm == RhythmPhase.POWER_SAVE ->
            VoiceMood(0.86f, 0.93f, 0.80f, 1.18f, "省电轻语声线")
        rhythm == RhythmPhase.MORNING_REFLECTION ->
            VoiceMood(1.02f, 1.04f, 1.00f, 0.95f, "晨间清亮声线")
        rhythm == RhythmPhase.NIGHT_REFLECTION ->
            VoiceMood(0.90f, 0.95f, 0.88f, 1.12f, "夜间安静声线")
        rhythm == RhythmPhase.CHARGING ->
            VoiceMood(0.98f, 1.02f, 0.96f, 1.00f, "充电回暖声线")
        lifePhase == LifePhase.LISTENING -> VoiceMood(1.00f, 1.00f, 0.92f, 1.00f, "倾听轻缓声线")
        lifePhase == LifePhase.THINKING -> VoiceMood(0.95f, 0.98f, 0.95f, 1.05f, "思考沉稳声线")
        lifePhase == LifePhase.SPEAKING -> VoiceMood(0.96f, 1.00f, 1.00f, 1.00f, "发言清晰声线")
        lifePhase == LifePhase.ERROR -> VoiceMood(0.92f, 0.96f, 0.98f, 1.05f, "异常克制度声线")
        lifePhase == LifePhase.ACTING -> VoiceMood(1.00f, 1.00f, 1.05f, 0.92f, "执行利落声线")
        else -> VoiceMood(1.00f, 1.00f, 1.00f, 1.00f, "平稳自然声线")
    }
}

data class NaturalProsodyPlan(
    val original: String,
    val text: String,
    val correctedText: String,
    val accentChanges: List<String>,
    val boundaries: List<ProsodyBoundary>,
    val segments: List<ProsodySegment>,
    val baseRate: Float,
    val basePitch: Float,
    val baseVolume: Float,
    val tailPitchScale: Float,
    val questionRise: Boolean,
    val exclamation: Boolean,
    val emphasisTokens: List<String>,
    val lifePhaseLine: String,
    val thinkingWarmup: String,
    val note: String
) {
    fun boundaryCounts(): Map<TobiBoundary, Int> = boundaries.groupingBy { it.boundary }.eachCount()

    fun summary(): String = buildString {
        append("自然韵律：$note")
        append("｜分段 ").append(segments.size)
        append("｜基频×").append("%.2f".format(baseRate))
        append(" 音高×").append("%.2f".format(basePitch))
        append(" 音量×").append("%.2f".format(baseVolume))
        append(" 句尾×").append("%.2f".format(tailPitchScale))
        if (thinkingWarmup.isNotBlank()) append("｜暖场=").append(thinkingWarmup)
    }
}

data class CapturePipelineResult(
    val cleaned: ShortArray,
    val features: FrameFeatures,
    val vadEvent: MultiBandVad.Event,
    val vadSpeechActive: Boolean,
    val echo: EchoDecision,
    val agcGain: Float,
    val denoised: Boolean,
    val echoSuppressed: Boolean,
    val interruptTriggered: Boolean,
    val interruptLatencyMs: Long
)

data class TranscriptDecision(
    val correction: AccentCorrection,
    val echoSuppressed: Boolean,
    val accepted: Boolean,
    val interrupted: Boolean,
    val note: String
)

data class NaturalVoiceStats(
    val ready: Boolean,
    val captureFrames: Long,
    val analyzeFrames: Long,
    val denoiseFrames: Long,
    val vadStarts: Long,
    val vadEnds: Long,
    val interrupts: Long,
    val echoSuppressed: Long,
    val prosodyPlans: Long,
    val accentFixes: Long,
    val lastInterruptMs: Long,
    val echoState: EchoState
) {
    fun line(): String = buildString {
        append("自然语音=").append(if (ready) "就绪" else "停用")
        append("｜采集帧 ").append(captureFrames).append("（分析 ").append(analyzeFrames).append("）")
        append("｜谱减帧 ").append(denoiseFrames)
        append("｜VAD 开口/句末 ").append(vadStarts).append("/").append(vadEnds)
        append("｜打断 ").append(interrupts).append(" 次（最近 ").append(lastInterruptMs).append("ms）")
        append("｜回声抑制 ").append(echoSuppressed).append(" 次（状态 ").append(echoState.label).append("）")
        append("｜韵律 ").append(prosodyPlans).append(" 次｜口音纠错 ").append(accentFixes).append(" 处")
    }
}

class NaturalVoiceModule(
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    val denoiser = AdaptiveSpectralDenoiser()
    val agc = AdaptiveGainControl()
    val vad = MultiBandVad()
    val echo = EchoSuppressionMachine()

    @Volatile
    var ready: Boolean = true

    val isReady: Boolean get() = ready

    private val captureFrames = AtomicLong(0)
    private val analyzeFrames = AtomicLong(0)
    private val vadStarts = AtomicLong(0)
    private val vadEnds = AtomicLong(0)
    private val interrupts = AtomicLong(0)
    private val echoSuppressed = AtomicLong(0)
    private val prosodyPlans = AtomicLong(0)
    private val accentFixes = AtomicLong(0)
    @Volatile
    private var lastInterruptMs: Long = 0L

    fun beginPlayback(text: String, nowMs: Long = clock()) {
        echo.onPlaybackStart(text, nowMs)
    }

    fun endPlayback(nowMs: Long = clock()) {
        echo.onPlaybackStop(nowMs)
    }

    fun forceInterrupt(nowMs: Long = clock()): Boolean {
        if (!echo.playing && echo.state != EchoState.PLAYBACK && echo.state != EchoState.ECHO_GUARD) return false
        echo.forceInterrupt(nowMs)
        echo.interrupt.reset()
        interrupts.incrementAndGet()
        lastInterruptMs = 0L
        return true
    }

    /** 完整采集流水线：谱减降噪 → 回声/打断判定 → AGC → VAD。 */
    fun processCapture(pcm: ShortArray, nowMs: Long = clock(), speechHint: Boolean = false): CapturePipelineResult {
        captureFrames.incrementAndGet()
        val cleanedByDenoise = denoiser.process(pcm, speechHint)
        val echoDecision = echo.onCaptureFrame(cleanedByDenoise, nowMs)
        if (echoDecision.suppress) echoSuppressed.incrementAndGet()
        if (echoDecision.interrupted) {
            interrupts.incrementAndGet()
            lastInterruptMs = echo.interrupt.lastLatencyMs
        }
        val leveled = if (echoDecision.suppress) ShortArray(0) else agc.process(cleanedByDenoise)
        val features = AcousticFeatures.extract(if (leveled.isEmpty()) cleanedByDenoise else leveled)
        val vadResult = if (echoDecision.suppress || leveled.isEmpty()) {
            VadResult(features, MultiBandVad.Event.NONE, vad.state == VadState.SPEECH, vad.threshold(), vad.noiseFloor)
        } else {
            vad.process(leveled, nowMs).also { result ->
                if (result.event == MultiBandVad.Event.SPEECH_START) vadStarts.incrementAndGet()
                if (result.event == MultiBandVad.Event.SPEECH_END) vadEnds.incrementAndGet()
            }
        }
        return CapturePipelineResult(
            cleaned = leveled,
            features = features,
            vadEvent = vadResult.event,
            vadSpeechActive = vadResult.speechActive,
            echo = echoDecision,
            agcGain = agc.lastGain,
            denoised = true,
            echoSuppressed = echoDecision.suppress,
            interruptTriggered = echoDecision.interrupted,
            interruptLatencyMs = if (echoDecision.interrupted) echo.interrupt.lastLatencyMs else 0L
        )
    }

    /** 轻量逐帧分析（10ms/20ms 帧）：不做谱减，直接回声/打断 + VAD，适合常驻监听。 */
    fun analyzeFrame(pcm: ShortArray, nowMs: Long = clock()): CapturePipelineResult {
        analyzeFrames.incrementAndGet()
        val echoDecision = echo.onCaptureFrame(pcm, nowMs)
        if (echoDecision.suppress) echoSuppressed.incrementAndGet()
        if (echoDecision.interrupted) {
            interrupts.incrementAndGet()
            lastInterruptMs = echo.interrupt.lastLatencyMs
        }
        val features = AcousticFeatures.extract(pcm)
        val vadResult = if (echoDecision.suppress) {
            VadResult(features, MultiBandVad.Event.NONE, vad.state == VadState.SPEECH, vad.threshold(), vad.noiseFloor)
        } else {
            vad.process(pcm, nowMs).also { result ->
                if (result.event == MultiBandVad.Event.SPEECH_START) vadStarts.incrementAndGet()
                if (result.event == MultiBandVad.Event.SPEECH_END) vadEnds.incrementAndGet()
            }
        }
        return CapturePipelineResult(
            cleaned = if (echoDecision.suppress) ShortArray(0) else pcm,
            features = features,
            vadEvent = vadResult.event,
            vadSpeechActive = vadResult.speechActive,
            echo = echoDecision,
            agcGain = agc.lastGain,
            denoised = false,
            echoSuppressed = echoDecision.suppress,
            interruptTriggered = echoDecision.interrupted,
            interruptLatencyMs = if (echoDecision.interrupted) echo.interrupt.lastLatencyMs else 0L
        )
    }

    /** 用户转写回传：先做回声文本抑制，再做口音同音词纠错。 */
    fun handleTranscript(text: String, nowMs: Long = clock()): TranscriptDecision {
        val echoDecision = echo.onTranscript(text, nowMs)
        if (echoDecision.suppress) {
            echoSuppressed.incrementAndGet()
            return TranscriptDecision(
                correction = AccentCorrection(text, text, emptyList()),
                echoSuppressed = true,
                accepted = false,
                interrupted = false,
                note = echoDecision.reason
            )
        }
        if (echoDecision.interrupted) {
            interrupts.incrementAndGet()
            lastInterruptMs = 0L
        }
        val correction = AccentHomophoneFixer.fix(text)
        if (correction.changed) accentFixes.addAndGet(correction.changes.size.toLong())
        return TranscriptDecision(
            correction = correction,
            echoSuppressed = false,
            accepted = true,
            interrupted = echoDecision.interrupted,
            note = if (correction.changed) "口音同音词纠正 ${correction.changes.size} 处" else "文本通过，无需口音纠正"
        )
    }

    /** 生成 ToBI 四级韵律与声线调制计划。 */
    fun planUtterance(
        text: String,
        nowMs: Long = clock(),
        lifePhase: LifePhase? = null,
        rhythm: RhythmPhase? = null,
        thinking: Boolean = false,
        urgent: Boolean = false
    ): NaturalProsodyPlan {
        val original = text.trim()
        val correction = AccentHomophoneFixer.fix(original)
        val corrected = correction.corrected
        val effectiveRhythm = rhythm ?: runCatching {
            com.shadow.allthings.core.GlobalUiStateHub.current.rhythm?.phase
        }.getOrNull()
        val mood = LifePhaseVoice.mood(lifePhase, effectiveRhythm)
        val question = isQuestion(corrected)
        val exclamation = isExclamation(corrected)
        val digits = DIGIT_REGEX.findAll(corrected).map { it.value }.toList()
        val keywords = EMPHASIS_WORDS.filter { corrected.contains(it) }
        val emphasisTokens = (digits + keywords).distinct().take(12)

        val rawBoundaries = TobiProsodyAnnotator.annotate(corrected)
        val boundaries = rawBoundaries.map { boundary ->
            if (boundary.boundary == TobiBoundary.WORD_INTERNAL) boundary
            else {
                val scaled = (boundary.pauseMs * mood.pauseScale).toInt()
                    .coerceAtLeast(boundary.boundary.defaultPauseMs / 2)
                boundary.copy(pauseMs = scaled)
            }
        }
        val baseRate = clampRate(mood.rate)
        val basePitch = clampPitch(mood.pitch)
        val baseVolume = clampVolume(mood.volume)

        val splitAt = boundaries.filter { it.pauseMs > 0 && it.charIndex > 0 && it.charIndex <= corrected.length }
        val segments = ArrayList<ProsodySegment>()
        var cursor = 0
        for (boundary in splitAt) {
            if (boundary.charIndex <= cursor) continue
            val piece = corrected.substring(cursor, boundary.charIndex).trim()
            if (piece.isNotEmpty()) {
                segments.add(
                    ProsodySegment(piece, boundary.boundary, boundary.pauseMs, baseRate, basePitch, baseVolume, false)
                )
            }
            cursor = boundary.charIndex
        }
        if (cursor < corrected.length) {
            val tail = corrected.substring(cursor).trim()
            if (tail.isNotEmpty()) {
                segments.add(ProsodySegment(tail, null, 0, baseRate, basePitch, baseVolume, false))
            }
        }
        if (segments.isEmpty() && corrected.isNotEmpty()) {
            segments.add(ProsodySegment(corrected, null, 0, baseRate, basePitch, baseVolume, false))
        }

        val width = segments.size
        val modulated = segments.mapIndexed { index, segment ->
            var rate = segment.rate
            var pitch = segment.pitch
            var volume = segment.volume
            val hasDigit = DIGIT_REGEX.containsMatchIn(segment.text)
            val hasKeyword = keywords.any { segment.text.contains(it) }
            val emphasized = hasDigit || hasKeyword
            if (emphasized) {
                rate *= 0.82f
                pitch *= 1.03f
                volume *= 1.10f
            }
            if (exclamation) {
                volume *= 1.15f
                pitch *= 1.05f
                rate *= 1.03f
            }
            if (question && index == width - 1) {
                pitch *= 1.12f
                rate *= 0.98f
            }
            segment.copy(
                rate = clampRate(rate),
                pitch = clampPitch(pitch),
                volume = clampVolume(volume),
                emphasized = emphasized
            )
        }

        val warmup = if (thinking && !urgent && corrected.isNotEmpty()) {
            THINKING_WARMUPS[(corrected.hashCode() and Int.MAX_VALUE) % THINKING_WARMUPS.size]
        } else ""
        val tailScale = when {
            question -> 1.12f
            exclamation -> 1.05f
            else -> 1.00f
        }
        val counts = boundaries.groupingBy { it.boundary }.eachCount()
        val note = buildString {
            append("ToBI ")
            append(TobiBoundary.values().joinToString("/") { "${it.label}${counts[it] ?: 0}" })
            append("｜语调")
            append(if (question) "问句尾音上扬" else if (exclamation) "感叹加重" else "陈述平稳")
            append("｜数字/关键结论慢读强调 ").append(emphasisTokens.size).append(" 处")
            append("｜声线=").append(mood.label)
            if (correction.changed) append("｜口音同音词纠正 ").append(correction.changes.size).append(" 处")
            if (warmup.isNotBlank()) append("｜思考期自然暖场")
        }
        prosodyPlans.incrementAndGet()
        if (correction.changed) accentFixes.addAndGet(correction.changes.size.toLong())
        return NaturalProsodyPlan(
            original = original,
            text = corrected,
            correctedText = corrected,
            accentChanges = correction.changes,
            boundaries = boundaries,
            segments = modulated,
            baseRate = baseRate,
            basePitch = basePitch,
            baseVolume = baseVolume,
            tailPitchScale = tailScale,
            questionRise = question,
            exclamation = exclamation,
            emphasisTokens = emphasisTokens,
            lifePhaseLine = mood.label,
            thinkingWarmup = warmup,
            note = note
        )
    }

    fun stats(): NaturalVoiceStats = NaturalVoiceStats(
        ready = ready,
        captureFrames = captureFrames.get(),
        analyzeFrames = analyzeFrames.get(),
        denoiseFrames = denoiser.framesProcessed(),
        vadStarts = vadStarts.get(),
        vadEnds = vadEnds.get(),
        interrupts = interrupts.get(),
        echoSuppressed = echoSuppressed.get(),
        prosodyPlans = prosodyPlans.get(),
        accentFixes = accentFixes.get(),
        lastInterruptMs = lastInterruptMs,
        echoState = echo.state
    )

    fun summary(): String = stats().line()

    fun resetForTest() {
        denoiser.reset()
        agc.reset()
        vad.reset()
        echo.interrupt.reset()
        echo.onPlaybackStop(-(echoTailMsForReset()) - 10000L)
        echo.interrupt.reset()
        captureFrames.set(0)
        analyzeFrames.set(0)
        vadStarts.set(0)
        vadEnds.set(0)
        interrupts.set(0)
        echoSuppressed.set(0)
        prosodyPlans.set(0)
        accentFixes.set(0)
        lastInterruptMs = 0L
        ready = true
    }

    private fun echoTailMsForReset(): Long = 10000L

    companion object {
        private val DIGIT_REGEX = Regex("\\d+(?:\\.\\d+)?%?")
        private val QUESTION_HINTS = listOf(
            "为什么", "怎么", "如何", "是否", "多少", "哪里", "哪个", "能不能", "可不可以", "是不是", "几时"
        )
        private val EXCLAMATION_HINTS = listOf(
            "太好了", "太棒", "非常", "极其", "立刻", "立即", "马上", "务必", "警告", "危险", "紧急", "千万"
        )
        private val EMPHASIS_WORDS = listOf(
            "结论", "总计", "一共", "合计", "结果", "答案", "关键", "最终", "等于", "必须", "注意", "警告"
        )
        private val THINKING_WARMUPS = listOf(
            "让我先理一下思路，", "我想一想，", "我先核对一下关键信息，", "稍等，我理一理，"
        )

        fun isQuestion(text: String): Boolean {
            val t = text.trim()
            if (t.isEmpty()) return false
            if (t.contains("？") || t.contains("?")) return true
            if (Regex("(吗|呢|么|嘛)[。.!！\\s]*$").containsMatchIn(t)) return true
            return QUESTION_HINTS.any { t.contains(it) }
        }

        fun isExclamation(text: String): Boolean {
            val t = text.trim()
            if (t.isEmpty()) return false
            if (t.contains("！") || t.contains("!")) return true
            return EXCLAMATION_HINTS.any { t.contains(it) }
        }

        fun clampRate(value: Float): Float = value.coerceIn(0.65f, 1.40f)
        fun clampPitch(value: Float): Float = value.coerceIn(0.80f, 1.25f)
        fun clampVolume(value: Float): Float = value.coerceIn(0.60f, 1.30f)
    }
}

/** 原地基 2 FFT，供谱减降噪使用；与 speech.ChineseSpeechDsp 同源算法但保持本模块独立。 */
private fun fftInPlace(re: FloatArray, im: FloatArray) {
    val n = re.size
    var j = 0
    for (i in 1 until n) {
        var bit = n shr 1
        while (j and bit != 0) {
            j = j xor bit
            bit = bit shr 1
        }
        j = j xor bit
        if (i < j) {
            val tr = re[i]; re[i] = re[j]; re[j] = tr
            val ti = im[i]; im[i] = im[j]; im[j] = ti
        }
    }
    var len = 2
    while (len <= n) {
        val angle = -2.0 * PI / len
        val wr = cos(angle).toFloat()
        val wi = kotlin.math.sin(angle).toFloat()
        var i = 0
        while (i < n) {
            var curR = 1f
            var curI = 0f
            for (k in 0 until len / 2) {
                val uR = re[i + k]
                val uI = im[i + k]
                val vR = re[i + k + len / 2] * curR - im[i + k + len / 2] * curI
                val vI = re[i + k + len / 2] * curI + im[i + k + len / 2] * curR
                re[i + k] = uR + vR
                im[i + k] = uI + vI
                re[i + k + len / 2] = uR - vR
                im[i + k + len / 2] = uI - vI
                val nextR = curR * wr - curI * wi
                curI = curR * wi + curI * wr
                curR = nextR
            }
            i += len
        }
        len = len shl 1
    }
}
