package com.shadow.allthings.vision

/** 画面里识别出的一段文字及其在屏幕上的像素包围盒。 */
data class VisionBlock(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val confidence: Float = 0f
) {
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

/**
 * 一帧真实屏幕的 OCR 结果。
 * 坐标为屏幕原生像素，可直接交给无障碍 dispatchGesture 点击。
 */
data class VisionFrame(
    val width: Int,
    val height: Int,
    val blocks: List<VisionBlock>,
    val capturedAt: Long = System.currentTimeMillis(),
    val packageName: String = "",
    /** 端侧视觉语言模型对画面的真实语义描述；未启用时为空，绝不编造。 */
    val sceneDescription: String = "",
    /** 端侧目标检测模型识别到的物体标签；未启用时为空。 */
    val detectedObjects: List<String> = emptyList()
) {

    fun plainText(): String = blocks.joinToString("\n") { it.text }

    fun contains(text: String): Boolean {
        if (text.isBlank()) return true
        val needle = normalize(text)
        return blocks.any { normalize(it.text).contains(needle) }
    }

    /** 精确 → 包含 → 去符号包含，三级匹配，避免 OCR 空格/标点差异导致点不中。 */
    fun find(query: String): VisionBlock? {
        val q = query.trim()
        if (q.isEmpty()) return null
        val nq = normalize(q)
        return blocks.firstOrNull { it.text.trim() == q }
            ?: blocks.firstOrNull { it.text.contains(q) }
            ?: blocks.firstOrNull { normalize(it.text).contains(nq) }
            ?: blocks.firstOrNull { nq.contains(normalize(it.text)) && normalize(it.text).length >= 2 }
    }

    fun near(x: Int, y: Int, radius: Int = 160): VisionBlock? =
        blocks.filter {
            kotlin.math.abs(it.centerX - x) <= radius && kotlin.math.abs(it.centerY - y) <= radius
        }.minByOrNull {
            val dx = (it.centerX - x).toLong()
            val dy = (it.centerY - y).toLong()
            dx * dx + dy * dy
        }

    /** 画面文字指纹：文字内容 + 几何位置，用于判断点击后画面是否真的变了。 */
    fun signature(): String {
        val raw = blocks.joinToString("|") {
            "${normalize(it.text)}@${it.left},${it.top},${it.right},${it.bottom}"
        }
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(16)
    }

    companion object {
        private val noise = Regex("[\\s\\p{Punct}，。！？、；：“”‘’（）《》【】·…—]+")

        fun normalize(text: String): String = text
            .replace(noise, "")
            .lowercase()
    }
}
