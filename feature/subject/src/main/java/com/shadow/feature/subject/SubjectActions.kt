package com.shadow.feature.subject

/**
 * 批次 F4：Subject（互动主页）事件上行契约。
 *
 * 页面只声明「用户想做什么」，具体实现（指令链、语音、专家绑定、跨页状态）由 app 侧注入。
 */
interface SubjectActions {
    /** 发送输入框当前内容（或显式指定文本）。 */
    fun send()

    /** 输入框文字变化（受控输入，状态仍归 ViewModel）。 */
    fun onInputChange(value: String)

    /** 深度思考折叠块展开 / 收起。 */
    fun toggleChainExpanded()

    /** 免提模式开关。 */
    fun toggleHandsFree()

    /** 议会圆桌展开 / 收起。 */
    fun toggleCouncilRoundtable()

    /** 打开议会圆桌目录弹层。 */
    fun openCouncilCatalog()

    /** 打开自传舞台。 */
    fun openAutobiographyStage()

    /** 打开万物专家中心。 */
    fun openExpertCenter()

    /** 关闭万物专家中心。 */
    fun closeExpertCenter()

    /** 打开无障碍功能中心。 */
    fun openUniversalA11yCenter()

    /** 关闭无障碍功能中心。 */
    fun closeUniversalA11yCenter()

    /** 清除已召唤（置顶）的专家。 */
    fun clearPinnedExpert()

    /** 打开专家选择器。 */
    fun openExpertPicker()

    /** 关闭专家选择器。 */
    fun closeExpertPicker()
}
