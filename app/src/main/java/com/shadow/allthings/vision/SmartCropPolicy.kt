package com.shadow.allthings.vision

/** 与 Android 无关的矩形，便于 JVM 单测。 */
data class CropBox(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val isEmpty: Boolean get() = width <= 0 || height <= 0
}

/** 屏幕上的一块控件区域（已脱离 AccessibilityNodeInfo）。 */
data class FieldHint(
    val label: String,
    val hint: String,
    val editable: Boolean,
    val password: Boolean,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
)

/**
 * 隐私打码与局部裁剪的判定策略（纯函数，零 Android 依赖）。
 *
 * 打码原则：
 *  - 系统标记为 password 的输入框一律涂黑；
 *  - 可编辑且标签命中「密码/验证码/卡号/身份证/支付」等词，一律涂黑；
 *  - 非输入框但整行是「验证码 123456」这类一次性口令，也涂黑。
 * 宁可比对方多遮一块，也不让敏感内容进入 OCR 文本或任何外发通道。
 */
object SmartCropPolicy {

    private val SENSITIVE_WORDS = listOf(
        "密码", "验证码", "校验码", "动态码", "卡号", "银行卡", "信用卡",
        "身份证", "cvv", "安全码", "支付密码", "支付金额", "余额", "尾号"
    )

    private val OTP_LINE = Regex("(验证码|动态码|校验码)[：: ]*\\d{4,8}")

    fun isSensitive(field: FieldHint): Boolean {
        if (field.password) return true
        val text = (field.label + " " + field.hint).lowercase()
        if (field.editable && SENSITIVE_WORDS.any { text.contains(it) }) return true
        return OTP_LINE.containsMatchIn(field.label)
    }

    /** 计算需要涂黑的矩形（含外扩，避免字被遮一半反而更醒目）。 */
    fun maskBoxes(
        fields: List<FieldHint>,
        width: Int,
        height: Int,
        pad: Int = 6
    ): List<CropBox> {
        return fields.asSequence()
            .filter { isSensitive(it) }
            .map {
                clamp(
                    CropBox(it.left - pad, it.top - pad, it.right + pad, it.bottom + pad),
                    width, height
                )
            }
            .filter { !it.isEmpty }
            .toList()
    }

    /** 以文字块为中心外扩裁剪，供小字二次识图。 */
    fun cropAround(block: CropBox, width: Int, height: Int, pad: Int = 48): CropBox =
        clamp(
            CropBox(block.left - pad, block.top - pad, block.right + pad, block.bottom + pad),
            width, height
        )

    /** 裁剪后的放大倍数：小字最多 2 倍，大区域按 maxSide 缩回去。 */
    fun scaleFor(box: CropBox, maxSide: Int = 1280): Float {
        val long = maxOf(box.width, box.height)
        if (long <= 0) return 1f
        return when {
            long < maxSide / 2 -> 2f
            long > maxSide -> maxSide.toFloat() / long
            else -> 1f
        }
    }

    fun clamp(box: CropBox, width: Int, height: Int): CropBox = CropBox(
        box.left.coerceIn(0, width),
        box.top.coerceIn(0, height),
        box.right.coerceIn(0, width),
        box.bottom.coerceIn(0, height)
    )
}
