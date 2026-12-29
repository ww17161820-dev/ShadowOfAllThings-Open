package com.shadow.allthings

import com.shadow.allthings.dialog.MechaVoice
import com.shadow.allthings.dialog.WavPlayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 声线管线单测：低频搁架滤波 + WAV 解析。
 * 这两块是纯算法，不依赖 Android 运行时，必须在 JVM 上锁死行为。
 */
class VoicePipelineTest {

    private fun rms(a: ShortArray, skip: Int = 0): Double {
        if (a.size <= skip) return 0.0
        var sum = 0.0
        for (i in skip until a.size) {
            val v = a[i].toDouble()
            sum += v * v
        }
        return sqrt(sum / (a.size - skip))
    }

    private fun sine(freq: Double, sampleRate: Int, amp: Double, n: Int): ShortArray =
        ShortArray(n) { i -> (sin(2 * PI * freq * i / sampleRate) * amp).toInt().toShort() }

    @Test
    fun lowShelf_keepsLengthAndRange() {
        val input = sine(220.0, 16000, 9000.0, 800)
        val out = MechaVoice.lowShelf(input, 16000)
        assertEquals(input.size, out.size)
        // Short 天然不越界，这里确认真的是有内容而不是静音
        assertTrue(rms(out, 200) > 0.0)
    }

    @Test
    fun lowShelf_emptyInputReturnsEmpty() {
        val out = MechaVoice.lowShelf(ShortArray(0), 16000)
        assertEquals(0, out.size)
    }

    @Test
    fun lowShelf_boostsLowAndCutsHigh() {
        val sr = 16000
        val low = sine(100.0, sr, 2500.0, 3200)
        val high = sine(6000.0, sr, 2500.0, 3200)

        val lowOut = MechaVoice.lowShelf(low, sr)
        val highOut = MechaVoice.lowShelf(high, sr)

        // 跳过滤波器建立期，低频应被明显抬起
        assertTrue(
            "低频应被提升，实际 in=${rms(low, 400)} out=${rms(lowOut, 400)}",
            rms(lowOut, 400) > rms(low, 400) * 1.1
        )
        // 高频应被压低（软限幅本身也带一点整体增益损失）
        assertTrue(
            "高频应被压低，实际 in=${rms(high, 400)} out=${rms(highOut, 400)}",
            rms(highOut, 400) < rms(high, 400)
        )
    }

    // ---------------------------------------------------------- WAV 解析

    /** 造一个标准 44 字节头的单声道 16bit WAV。 */
    private fun wav(samples: ShortArray, sampleRate: Int = 16000, channels: Int = 1): ByteArray {
        val dataLen = samples.size * 2
        val bytes = ByteArray(44 + dataLen)
        fun putAscii(at: Int, s: String) {
            for (i in s.indices) bytes[at + i] = s[i].code.toByte()
        }
        fun putInt(at: Int, v: Int) {
            bytes[at] = (v and 0xFF).toByte()
            bytes[at + 1] = ((v shr 8) and 0xFF).toByte()
            bytes[at + 2] = ((v shr 16) and 0xFF).toByte()
            bytes[at + 3] = ((v shr 24) and 0xFF).toByte()
        }
        fun putShort(at: Int, v: Int) {
            bytes[at] = (v and 0xFF).toByte()
            bytes[at + 1] = ((v shr 8) and 0xFF).toByte()
        }
        putAscii(0, "RIFF")
        putInt(4, 36 + dataLen)
        putAscii(8, "WAVE")
        putAscii(12, "fmt ")
        putInt(16, 16)
        putShort(20, 1)                     // PCM
        putShort(22, channels)
        putInt(24, sampleRate)
        putInt(28, sampleRate * channels * 2)
        putShort(32, channels * 2)
        putShort(34, 16)
        putAscii(36, "data")
        putInt(40, dataLen)
        for (i in samples.indices) putShort(44 + i * 2, samples[i].toInt())
        return bytes
    }

    @Test
    fun parseWav_readsSamplesAndRate() {
        val src = shortArrayOf(0, 1000, -1000, 32767, -32768)
        val pcm = WavPlayer.parseWav(wav(src))
        assertTrue(pcm != null)
        assertEquals(16000, pcm!!.sampleRate)
        assertEquals(src.size, pcm.samples.size)
        for (i in src.indices) assertEquals(src[i], pcm.samples[i])
    }

    @Test
    fun parseWav_takesFirstChannelOfStereo() {
        // 左 111 / 右 -111 交错
        val interleaved = shortArrayOf(111, -111, 222, -222, 333, -333)
        val pcm = WavPlayer.parseWav(wav(interleaved, sampleRate = 22050, channels = 2))
        assertTrue(pcm != null)
        assertEquals(22050, pcm!!.sampleRate)
        assertEquals(3, pcm.samples.size)
        assertEquals(111.toShort(), pcm.samples[0])
        assertEquals(222.toShort(), pcm.samples[1])
        assertEquals(333.toShort(), pcm.samples[2])
    }

    @Test
    fun parseWav_rejectsGarbage() {
        assertNull(WavPlayer.parseWav(ByteArray(0)))
        assertNull(WavPlayer.parseWav(ByteArray(43)))
        assertNull(WavPlayer.parseWav(ByteArray(200) { 0x7F }))
    }

    @Test
    fun parseWav_rejectsNon16Bit() {
        val bytes = wav(shortArrayOf(1, 2, 3))
        bytes[34] = 8  // 把位深改成 8bit
        bytes[35] = 0
        assertNull(WavPlayer.parseWav(bytes))
    }

    @Test
    fun parseWav_coercesSampleRateIntoSupportedRange() {
        val pcm = WavPlayer.parseWav(wav(shortArrayOf(1, 2), sampleRate = 1000))
        assertTrue(pcm != null)
        assertEquals(8000, pcm!!.sampleRate)
    }
}
