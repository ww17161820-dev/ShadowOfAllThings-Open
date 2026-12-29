package com.shadow.allthings

import com.shadow.allthings.speech.ChineseSpeechDsp
import com.shadow.allthings.speech.NativeChineseLexicon
import com.shadow.allthings.speech.NativeChineseSpeechDecoder
import com.shadow.allthings.speech.NativeChineseTtsSynthesizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * v2.3.4 自包含语音引擎体检：内置中文声学频谱字典、纯端侧 ASR/TTS 解码与合成、无 Vosk/无模型导入概念。
 */
class NativeChineseVoiceEngineTest {

    @Test
    fun builtInChineseSpeechDictionaryAssetsExistAndLoad() {
        for (name in listOf("pinyin_chars.tsv", "zh_phonetic_dict.tsv", "syllable_common.tsv")) {
            val f = listOf(File("src/main/assets/speech/$name"), File("app/src/main/assets/speech/$name")).firstOrNull { it.isFile }
            assertTrue("缺少内置声学字典 $name", f != null && f.length() > 100)
        }
        assertTrue(NativeChineseLexicon.ensureLoaded())
        assertTrue(NativeChineseLexicon.charMap().size >= 20000)
        assertTrue(NativeChineseLexicon.phraseMap().size >= 150)
        assertTrue(NativeChineseLexicon.syllableCommonMap().size >= 400)
        val tokens = NativeChineseLexicon.segment("博士你好，打开微信")
        val pinyin = tokens.flatMap { it.pinyin }
        assertEquals("bo2", pinyin.first())
        assertTrue(pinyin.contains("ni3"))
        assertTrue(pinyin.contains("wei1"))
    }

    @Test
    fun nativeChineseSynthesizerProducesAudibleMandarinWaveform() {
        val pcm = NativeChineseTtsSynthesizer.synthesize("博士你好，我能帮你做什么？")
        assertTrue("合成波形过短", pcm.size > 16000)
        val peak = pcm.maxOfOrNull { kotlin.math.abs(it.toInt()) } ?: 0
        assertTrue("合成波形无有效振幅", peak > 1500)
        val rms = ChineseSpeechDsp.rms(pcm)
        assertTrue("合成波形 RMS 过低：$rms", rms > 250.0)
        val first = NativeChineseTtsSynthesizer.parseSyllable("zhuang4")
        assertEquals("zh", first.initial)
        assertTrue(first.final.isNotBlank())
        assertEquals(4, first.tone)
    }

    @Test
    fun builtInAcousticDictionaryDecodesNativeMandarinUtterance() {
        assertTrue(NativeChineseSpeechDecoder.ensureBuilt())
        assertTrue("短语声学模板不足：${NativeChineseSpeechDecoder.templateCount()}", NativeChineseSpeechDecoder.templateCount() >= 150)
        val probes = listOf("你好", "打开微信", "今天天气", "现在几点", "全学科总览")
        for (phrase in probes) {
            val pcm = NativeChineseTtsSynthesizer.synthesize(phrase)
            val result = NativeChineseSpeechDecoder.decode(pcm)
            assertEquals(
                "端侧声学解码未命中：$phrase -> text='${result.text}' mode=${result.mode} conf=${result.confidence} (${NativeChineseSpeechDecoder.diagnostics()})",
                phrase, result.text
            )
        }
        assertTrue(NativeChineseSpeechDecoder.syllableCount() >= 400)
    }

    @Test
    fun noVoskOrModelImportConceptRemainsInUiAndBuild() {
        val root = File("src/main/java/com/shadow/allthings/ui/RootScreen.kt").readText()
        assertFalse(root.contains("导入 Vosk"))
        assertFalse(root.contains("模型包"))
        assertFalse(root.contains("下载模型"))
        assertFalse(root.contains("优先离线语音模型"))
        val build = File("build.gradle.kts").readText()
        assertFalse(build.contains("vosk-android"))
        assertFalse(File("src/main/java/com/shadow/allthings/speech/VoskVoice.kt").exists())
        assertTrue(File("src/main/java/com/shadow/allthings/speech/NativeChineseAsrEngine.kt").isFile)
        assertTrue(File("src/main/java/com/shadow/allthings/speech/NativeChineseTtsEngine.kt").isFile)
    }
}
