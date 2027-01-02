package com.shadow.feature.browser

/**
 * 批次 F4：浏览器页对外动作契约，由 app 侧 ViewModel 实现。
 * feature 只声明意图，不直接持有 ViewModel / 运行时 / 持久化实现。
 */
interface BrowserActions {
    /** 网页正文入库（查重 + 提纯 + 反哺职业卡索引）。 */
    fun ingestWebPage(url: String, title: String, text: String)

    /** 向对话流追加一条可见提示（如正文不足 40 字无法入库）。 */
    fun note(text: String)
}
