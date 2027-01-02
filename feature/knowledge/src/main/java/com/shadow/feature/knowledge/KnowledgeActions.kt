package com.shadow.feature.knowledge

import com.shadow.allthings.data.KnowledgeEntry
import com.shadow.allthings.data.KnowledgeLibrary
import com.shadow.allthings.data.KnowledgeStage

/**
 * 批次 F4：知识库页对外动作契约，由 app 侧 ViewModel 实现。
 * feature 只声明意图，不直接持有 ViewModel / 运行时 / 持久化实现。
 */
interface KnowledgeActions {
    /** 切换七大主馆。 */
    fun selectLibrary(lib: KnowledgeLibrary)

    /** 切换四阶筛选（null = 全部）。 */
    fun selectStage(value: KnowledgeStage?)

    /** 切换 OECD 细分标签（null = 全部）。 */
    fun selectSubTag(value: String?)

    /** 检索词变更（页面不直接写状态）。 */
    fun onKbQueryChange(value: String)

    /** 执行七库检索。 */
    fun searchKb()

    /** 打开条目详情。 */
    fun selectEntry(entry: KnowledgeEntry)

    /** 关闭条目详情。 */
    fun clearSelectedEntry()

    /** 朗读整篇正文（本地 TTS）。 */
    fun speakText(text: String)

    /** 向对话流下发一条指令（如「查知识库：…」「全学科实验室」）。 */
    fun sendText(text: String)

    /** 打开知识蒸馏弹窗。 */
    fun openDistill()

    /** 关闭知识蒸馏弹窗。 */
    fun closeDistill()

    /** 蒸馏主题输入变更。 */
    fun onDistillTopicChange(value: String)

    /** 启动知识蒸馏闭环。 */
    fun runKnowledgeDistill()
}
