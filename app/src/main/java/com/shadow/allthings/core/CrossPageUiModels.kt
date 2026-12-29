package com.shadow.allthings.core

/**
 * 5.1.0 五页 UI 展示模型（纯 Kotlin，可单测）。
 *
 * 首页、武器库、知识库、浏览器、适配器不再各自拼装状态文本，而是全部从
 * 唯一权威源 [GlobalUiStateHub.State] 派生；后台状态一变，五个页面一起刷新。
 */
object CrossPageUiModels {

    data class PageUiState(
        val pageId: String,
        val pageName: String,
        val a11yLabel: String,
        val taskLabel: String,
        val taskBusy: Boolean,
        val memoryMode: String,
        val memoryModeLabel: String,
        val adapterActive: Boolean,
        val adapterLabel: String,
        val knowledgeTotal: Int,
        val skillTotal: Int,
        val careerCount: Int,
        val capabilityCards: Int,
        val activeCapabilities: Int,
        val revision: Long,
        val lastAction: String
    ) {
        val summary: String
            get() = "看屏$a11yLabel · $memoryModeLabel · $adapterLabel · " +
                "任务${if (taskBusy) "执行中" else "待机"} · 全库$knowledgeTotal · 技能$skillTotal"
    }

    data class FivePageUiState(
        val home: PageUiState,
        val arsenal: PageUiState,
        val knowledge: PageUiState,
        val browser: PageUiState,
        val link: PageUiState
    ) {
        fun forPage(pageId: String): PageUiState = when (pageId) {
            "home" -> home
            "arsenal" -> arsenal
            "knowledge" -> knowledge
            "browser" -> browser
            "link" -> link
            else -> home
        }

        fun all(): List<PageUiState> = listOf(home, arsenal, knowledge, browser, link)
    }

    fun derive(
        state: GlobalUiStateHub.State,
        activeCapabilities: Int = defaultActiveCapabilities()
    ): FivePageUiState {
        fun page(id: String, name: String) = PageUiState(
            pageId = id,
            pageName = name,
            a11yLabel = state.a11yLabel,
            taskLabel = state.task.label,
            taskBusy = state.task.busy,
            memoryMode = state.memoryMode,
            memoryModeLabel = state.memoryModeLabel,
            adapterActive = state.adapterActive,
            adapterLabel = state.adapterLabel,
            knowledgeTotal = state.knowledgeTotal,
            skillTotal = state.skillTotal,
            careerCount = state.careerCount,
            capabilityCards = GlobalUiStateHub.CAPABILITY_CARD_COUNT,
            activeCapabilities = activeCapabilities,
            revision = state.revision,
            lastAction = state.lastAction
        )
        return FivePageUiState(
            home = page("home", "首页"),
            arsenal = page("arsenal", "武器库"),
            knowledge = page("knowledge", "知识库"),
            browser = page("browser", "浏览器"),
            link = page("link", "适配器")
        )
    }

    private fun defaultActiveCapabilities(): Int = runCatching {
        com.shadow.allthings.core.CapabilityRegistry.all.size
    }.getOrDefault(GlobalUiStateHub.CAPABILITY_CARD_COUNT)
}
