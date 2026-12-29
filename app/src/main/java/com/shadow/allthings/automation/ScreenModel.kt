package com.shadow.allthings.automation

import java.security.MessageDigest

/** 屏幕上的一个可操作元素（已脱离 AccessibilityNodeInfo，便于跨线程与测试）。 */
data class UiElement(
    val text: String,
    val desc: String,
    val viewId: String,
    val className: String,
    val clickable: Boolean,
    val editable: Boolean,
    val focused: Boolean,
    val enabled: Boolean,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val depth: Int,
    /** 系统标记的密码输入框：打码与日志脱敏都靠它。 */
    val password: Boolean = false
) {
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
    val label: String get() = text.ifBlank { desc }.ifBlank { viewId.substringAfterLast('/') }
}

data class ScreenSnapshot(
    val packageName: String,
    val elements: List<UiElement>,
    val fingerprint: String,
    val capturedAt: Long = System.currentTimeMillis()
) {
    fun contains(text: String): Boolean {
        if (text.isBlank()) return true
        return elements.any {
            it.text.contains(text, true) || it.desc.contains(text, true)
        }
    }

    fun findText(text: String): UiElement? =
        elements.firstOrNull { it.text.equals(text, true) || it.desc.equals(text, true) }
            ?: elements.firstOrNull { it.text.contains(text, true) || it.desc.contains(text, true) }
}

object ScreenFingerprint {

    /** 结构指纹：包名 + 每个可见元素的身份与几何位置，任一变化都会改变哈希。 */
    fun of(packageName: String, elements: List<UiElement>): String {
        val signature = buildString {
            append(packageName)
            elements.sortedWith(
                compareBy({ it.left }, { it.top }, { it.text }, { it.viewId })
            ).forEach { e ->
                append('|').append(e.text).append('~').append(e.desc).append('~')
                    .append(e.viewId).append('~').append(e.className).append('~')
                    .append(e.left).append(',').append(e.top).append(',')
                    .append(e.right).append(',').append(e.bottom).append('~')
                    .append(if (e.focused) 'F' else '-')
                    .append(if (e.clickable) 'C' else '-')
            }
        }
        return sha256(signature).take(16)
    }

    private fun sha256(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val bytes = digest.digest(text.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
