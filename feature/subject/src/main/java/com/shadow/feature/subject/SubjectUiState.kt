package com.shadow.feature.subject

import com.shadow.allthings.data.ChatMessage
import com.shadow.allthings.digital.DigitalTask

/**
 * 批次 F4：Subject（互动主页）单一不可变 UiState。
 *
 * 对照 Now in Android 的「状态下流、事件上行」：
 * 页面只读这里的状态，不再散读 ViewModel 里的零散 mutableStateOf；
 * 需要改状态时调用 SubjectActions 的方法（事件上行），由 ViewModel 自己改。
 * 跨页全局口径（例如 pinnedExpert 的完整对象）由 app 侧扁平投影，页面模块不反向依赖 app。
 */
data class SubjectUiState(
    val messages: List<ChatMessage> = emptyList(),
    val thinking: Boolean = false,
    val chainSteps: List<String> = emptyList(),
    val chainTitle: String = "思维链 · 待命",
    val chainExpanded: Boolean = false,
    val digitalTask: DigitalTask? = null,
    val digitalScreenNote: String = "尚未观察屏幕",
    val input: String = "",
    val partialText: String = "",
    val voiceHint: String? = null,
    val handsFreeOn: Boolean = false,
    val councilRoundOpen: Boolean = false,
    val councilCatalogAutoOpen: Boolean = false,
    val expertCenterOpen: Boolean = false,
    val universalA11yOpen: Boolean = false,
    val pinnedExpertName: String? = null,
    val expertPickerOpen: Boolean = false
) {
    /** 深度思考折叠块是否可见：有步骤或正在思考。 */
    val chainVisible: Boolean get() = chainSteps.isNotEmpty() || thinking

    /** 空态：既没有消息也没有在思考。 */
    val isEmpty: Boolean get() = messages.isEmpty() && !thinking

    /** 深度思考标题（把内部叫法换成用户能看懂的词）。 */
    val chainDisplayTitle: String get() = chainTitle.replace("思维链", "深度思考")
}
