package com.shadow.allthings.dialog

/**
 * 大脑统一契约。
 *
 * 实现只有两类：
 * 1. [LocalBrain]：纯规则/知识库大脑，任何情况下都可用的兜底；
 * 2. [ModelBrain]：在白名单模型可用时接管自然语言生成，模型不可用/输出不合规时立即回落 1。
 *
 * 所有调用点只依赖本接口，因此换模型、换推理端不改 UI 与工作流。
 */
interface Brain {

    /** 同步回答。调用方负责放到 IO 线程（现有调用点均在 Dispatchers.IO / 工作流线程内）。 */
    fun reply(input: String): BrainReply

    /** 只做意图解析，不产生回答（定时/探测等前置取槽位用）。 */
    fun parseForUi(input: String): NluResult

    /** 多轮追问中待补充的问题；无追问返回 null。 */
    fun pendingQuestion(): String?

    /** 重置多轮对话状态。 */
    fun resetDialogue()

    /**
     * 毫秒级打断：正在流式生成时立即停止，返回是否真的打断了。
     * 默认实现返回 false（纯规则大脑没有可打断的生成过程）。
     */
    fun bargeIn(): Boolean = false
}
