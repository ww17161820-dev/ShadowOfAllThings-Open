package com.shadow.allthings.dialog

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.util.Log

/**
 * 播放 TTS 合成出来的 WAV，并在播放前过一遍低频共振滤波。
 *
 * 为什么要绕这一圈：系统 TTS 直接 speak() 时，音频走的是 TTS 服务进程，
 * 应用层拿不到 PCM，任何滤镜都插不进去。所以改为 synthesizeToFile → 自己解码 → 滤波 → AudioTrack。
 * 代价是多约 200–400ms 起播延迟，换来的是真正可控的声线。
 */
object WavPlayer {

    private const val TAG = "WavPlayer"

    @Volatile
    private var stopFlag = false

    fun stopAll() {
        stopFlag = true
    }

    /**
     * 同步播放（调用方放在后台线程）。返回 false 表示文件不是可解析的 16bit PCM WAV。
     */
    fun play(file: java.io.File, gainDb: Float = 4.5f, canceled: () -> Boolean = { stopFlag }): Boolean {
        stopFlag = false
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("WavPlayer") {
            val bytes = file.readBytes()
            val parsed = parseWav(bytes) ?: return false
            val filtered = MechaVoice.lowShelf(parsed.samples, parsed.sampleRate, gainDb)
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(parsed.sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(parsed.sampleRate / 2)
                .build()
            try {
                track.play()
                var offset = 0
                val chunk = parsed.sampleRate / 10
                while (offset < filtered.size && !canceled()) {
                    val len = minOf(chunk, filtered.size - offset)
                    val written = track.write(filtered, offset, len)
                    if (written <= 0) break
                    offset += written
                }
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("WavPlayer") { track.stop() }
                true
            } finally {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("WavPlayer") { track.release() }
            }
        }.onFailure { Log.w(TAG, "WAV 播放失败", it) }.getOrDefault(false)
    }

    data class Pcm(val samples: ShortArray, val sampleRate: Int)

    /** 只解析常见的 16bit PCM WAV（系统 TTS 默认产物）。 */
    fun parseWav(bytes: ByteArray): Pcm? {
        if (bytes.size < 44) return null
        if (bytes[0] != 'R'.code.toByte() || bytes[1] != 'I'.code.toByte() ||
            bytes[2] != 'F'.code.toByte() || bytes[3] != 'F'.code.toByte()
        ) return null

        var pos = 12
        var sampleRate = 22050
        var channels = 1
        var bits = 16
        var dataOffset = -1
        var dataLen = 0

        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4, Charsets.ISO_8859_1)
            val size = leInt(bytes, pos + 4)
            if (size < 0) break
            if (id == "fmt " && pos + 8 + 16 <= bytes.size) {
                channels = leShort(bytes, pos + 10)
                sampleRate = leInt(bytes, pos + 12)
                bits = leShort(bytes, pos + 22)
            } else if (id == "data") {
                dataOffset = pos + 8
                dataLen = minOf(size, bytes.size - dataOffset)
                break
            }
            pos += 8 + size + (size and 1)
        }
        if (dataOffset < 0 || dataLen <= 0) return null
        if (bits != 16) return null

        val frames = dataLen / 2 / channels
        val samples = ShortArray(frames)
        for (i in 0 until frames) {
            val at = dataOffset + i * 2 * channels
            samples[i] = ((bytes[at].toInt() and 0xFF) or (bytes[at + 1].toInt() shl 8)).toShort()
        }
        return Pcm(samples, sampleRate.coerceIn(8000, 48000))
    }

    private fun leInt(b: ByteArray, at: Int): Int =
        (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8) or
            ((b[at + 2].toInt() and 0xFF) shl 16) or ((b[at + 3].toInt() and 0xFF) shl 24)

    private fun leShort(b: ByteArray, at: Int): Int =
        (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)
}
