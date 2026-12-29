package com.shadow.allthings.digital

/**
 * 统一屏幕观察结果：把无障碍节点、OCR 文本、截图指纹合成数字生命的「眼睛」输入。
 * 纯数据对象，不持 Context，便于单测和跨线程传递。
 */
data class ScreenObservation(
    val packageName: String,
    val pageName: String,
    val texts: List<String>,
    val elementCount: Int,
    val clickableCount: Int,
    val editableCount: Int,
    val fingerprint: String,
    val capturedAt: Long = System.currentTimeMillis()
) {
    val hasDialog: Boolean get() = UnifiedScreenState.looksLikeDialog(texts)
    val loading: Boolean get() = UnifiedScreenState.looksLikeLoading(texts)

    val summary: String
        get() = buildString {
            append(pageName.ifBlank { packageName.ifBlank { "未知页面" } })
            append(" · ").append(elementCount).append(" 个元素")
            append(" · ").append(clickableCount).append(" 可点")
            if (editableCount > 0) append(" · ").append(editableCount).append(" 输入框")
            if (hasDialog) append(" · 检测到弹窗")
            if (loading) append(" · 加载中")
        }

    fun contains(text: String): Boolean {
        if (text.isBlank()) return true
        val target = text.trim()
        return texts.any { it.contains(target, ignoreCase = true) }
    }
}

/** 一步动作的成功条件：包名/必须出现的文字/禁止出现的文字。 */
data class ScreenCriterion(
    val packageName: String? = null,
    val mustContain: List<String> = emptyList(),
    val forbidContain: List<String> = emptyList()
) {
    fun verify(obs: ScreenObservation?): Boolean {
        if (obs == null) return false
        if (!packageName.isNullOrBlank() && obs.packageName != packageName) return false
        if (forbidContain.any { it.isNotBlank() && obs.contains(it) }) return false
        if (mustContain.any { it.isNotBlank() && !obs.contains(it) }) return false
        return true
    }
}

object UnifiedScreenState {

    private val PAGE_NAMES = mapOf(
        "com.android.settings" to "系统设置",
        "com.android.systemui" to "系统界面",
        "com.tencent.mm" to "微信",
        "com.tencent.mobileqq" to "QQ",
        "com.android.chrome" to "Chrome",
        "com.android.browser" to "浏览器",
        "com.ss.android.ugc.aweme" to "抖音",
        "com.smile.gifmaker" to "快手",
        "com.eg.android.AlipayGphone" to "支付宝",
        "com.tencent.mm.ui.LauncherUI" to "微信",
        "com.android.vending" to "应用商店",
        "com.android.deskclock" to "时钟",
        "com.android.contacts" to "通讯录",
        "com.android.mms" to "信息",
        "com.android.gallery3d" to "相册"
    )

    private val DIALOG_WORDS = listOf(
        "允许", "拒绝", "取消", "确定", "关闭", "知道了", "暂不",
        "仅在使用中允许", "始终允许", "授予", "不再提示"
    )

    private val LOADING_WORDS = listOf(
        "加载中", "正在加载", "请稍候", "加载失败", "正在打开", "loading"
    )

    fun pageNameOf(pkg: String): String =
        PAGE_NAMES[pkg] ?: PAGE_NAMES.entries.firstOrNull { pkg.startsWith(it.key) }?.value ?: pkg

    fun looksLikeDialog(texts: List<String>): Boolean {
        val hits = texts.count { line ->
            val t = line.trim()
            t.isNotEmpty() && DIALOG_WORDS.any { t == it || t.contains(it) }
        }
        return hits >= 2
    }

    fun looksLikeLoading(texts: List<String>): Boolean =
        texts.any { line -> LOADING_WORDS.any { line.contains(it, ignoreCase = true) } }

    fun from(
        packageName: String,
        labels: List<String>,
        clickableCount: Int,
        editableCount: Int,
        fingerprint: String,
        capturedAt: Long = System.currentTimeMillis()
    ): ScreenObservation {
        val cleaned = labels.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(120)
            .toList()
        return ScreenObservation(
            packageName = packageName,
            pageName = pageNameOf(packageName),
            texts = cleaned,
            elementCount = cleaned.size,
            clickableCount = clickableCount.coerceAtLeast(0),
            editableCount = editableCount.coerceAtLeast(0),
            fingerprint = fingerprint,
            capturedAt = capturedAt
        )
    }
}
