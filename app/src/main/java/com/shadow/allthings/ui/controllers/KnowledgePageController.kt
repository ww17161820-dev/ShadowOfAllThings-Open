package com.shadow.allthings.ui.controllers

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.shadow.allthings.core.GlobalUiStateHub
import com.shadow.allthings.data.KnowledgeEntry
import com.shadow.allthings.data.KnowledgeLibrary
import com.shadow.allthings.data.KnowledgeStage
import com.shadow.feature.knowledge.KnowledgeUiState
import com.shadow.feature.knowledge.QuickLab
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 批次 E：按 feature 边界拆 ShadowViewModel —— 知识库（Knowledge）页专属状态控制器。
 *
 * 拥有知识库页全部读取状态（七库切换 / 四阶筛选 / 检索 / 条目详情 / 蒸馏闭环）
 * 与全部引擎交互（`ShadowRuntime.knowledge` 七库检索与计数、`KnowledgeDistiller` 蒸馏）；
 * - 页面只读 [uiState] 产出的不可变 `KnowledgeUiState`；
 * - 动作经 `KnowledgeActions` 由 ViewModel 转发到本控制器；
 * - 全库口径由 app 侧 hub 注入、全量总计通过 [onTotals] 回写 ViewModel，
 *   刷新武器库与对话留痕通过回调注入，不反向引用 ViewModel。
 *
 * 模块依赖方向：本类位于 app 层，可使用 app 引擎与 :feature:knowledge 的只读契约；
 * :feature:knowledge 不依赖本类。
 */
class KnowledgePageController(
    private val scope: CoroutineScope,
    private val runtime: () -> com.shadow.allthings.core.ShadowRuntime,
    private val onShadow: (String) -> Unit,
    private val onArsenalChanged: () -> Unit,
    private val onTotals: (libraryTotal: Int, overallTotal: Int) -> Unit,
    private val globalKnowledgeTotal: () -> Int
) {

    var library by mutableStateOf(KnowledgeLibrary.TROUBLESHOOTING)
        private set
    var stage by mutableStateOf<KnowledgeStage?>(null)
        private set
    var subTag by mutableStateOf<String?>(null)
        private set
    var kbQuery by mutableStateOf("")
        private set
    var kbResults by mutableStateOf<List<KnowledgeEntry>>(emptyList())
        private set
    var selectedEntry by mutableStateOf<KnowledgeEntry?>(null)
        private set
    var kbLoading by mutableStateOf(false)
        private set
    var kbNote by mutableStateOf("")
        private set
    var kbTrusted by mutableIntStateOf(0)
        private set
    var kbTiers by mutableStateOf<Map<Int, Int>>(emptyMap())
        private set

    // 知识蒸馏闭环
    var distillTopic by mutableStateOf("")
        private set
    var distillBusy by mutableStateOf(false)
        private set
    var distillLines by mutableStateOf<List<String>>(emptyList())
        private set
    var showDistill by mutableStateOf(false)
        private set

    /** 页面唯一不可变投影：全库口径由 app 侧 hub 扁平注入，实验室总闸与入口由 app 能力表投影。 */
    fun uiState(hub: GlobalUiStateHub.State, capabilityOn: (String) -> Boolean): KnowledgeUiState {
        val labOn = capabilityOn(com.shadow.allthings.lab.OmniDisciplineLab.CARD_ID)
        return KnowledgeUiState(
            library = library,
            stage = stage,
            subTag = subTag,
            query = kbQuery,
            results = kbResults,
            selectedEntry = selectedEntry,
            loading = kbLoading,
            note = kbNote,
            trusted = kbTrusted,
            tiers = kbTiers,
            distillTopic = distillTopic,
            distillBusy = distillBusy,
            distillLines = distillLines,
            distillOpen = showDistill,
            hubLoading = hub.phase == GlobalUiStateHub.Phase.LOADING ||
                hub.phase == GlobalUiStateHub.Phase.SYNCING,
            hubError = hub.error,
            sevenLibraryCount = hub.sevenLibraryCount,
            encyclopediaCount = hub.encyclopediaCount,
            knowledgeTotal = hub.knowledgeTotal,
            labEnabled = labOn,
            labs = if (labOn) {
                com.shadow.allthings.lab.OmniDisciplineLab.enginesFor(library)
                    .map { QuickLab(it.id, it.index, it.name) }
            } else {
                emptyList()
            }
        )
    }

    // ---------- 动作（由 ShadowViewModel 的 KnowledgeActions 转发） ----------

    fun selectLibrary(lib: KnowledgeLibrary) {
        library = lib
        stage = null
        subTag = null
        // 切库清洗查询条件：旧库的表单/选择题关键词不许串到新库（历史选择题彻底隔离）
        kbQuery = ""
        kbNote = ""
        reloadKb()
        loadLibraryPack(lib)
    }

    fun selectStage(value: KnowledgeStage?) {
        stage = value
        reloadKb()
    }

    fun selectSubTag(value: String?) {
        subTag = value
        reloadKb()
    }

    /** 按需加载：只在用户打开该库时把四阶语料包解压入库，缺失则显示【暂无记录】。 */
    /** 只读镜像已直挂：彻底删除按库/分卷灌库链路，切库只在后台按需查询。 */
    private fun loadLibraryPack(lib: KnowledgeLibrary) {
        if (!runtime().ready) return
        kbLoading = false
        kbNote = ""
        reloadKb()
    }

    fun onKbQueryChange(value: String) {
        kbQuery = value
    }

    fun selectEntry(entry: KnowledgeEntry) {
        selectedEntry = entry
    }

    fun clearSelectedEntry() {
        selectedEntry = null
    }

    fun searchKb() {
        reloadKb()
    }

    fun reloadKb() {
        if (!runtime().ready) return
        scope.launch(Dispatchers.IO) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { reloadKbSync() }
        }
    }

    private fun reloadKbSync() {
        val list = with(runtime().knowledge) {
            if (kbQuery.isBlank()) list(library, stage, subTag)
            else search(kbQuery, library, stage, 40, subTag)
        }
        val total = runtime().knowledge.countOf(library)
        val trusted = runtime().knowledge.countTrusted(library)
        val tiers = runtime().knowledge.tierCounts(library)
        kbResults = list
        kbTrusted = trusted
        kbTiers = tiers
        onTotals(total, maxOf(globalKnowledgeTotal(), total))
    }

    /** 只读镜像模式不再需要重灌；保留兼容入口只刷新视图。 */
    fun forceReload() {
        kbNote = "只读系统镜像已直挂，无需重灌知识分卷"
        reloadKb()
    }

    // ---------- 知识蒸馏闭环 ----------

    fun openDistill() {
        showDistill = true
        if (distillTopic.isBlank() && kbQuery.isNotBlank()) distillTopic = kbQuery
    }

    /** 关闭蒸馏弹窗（蒸馏进行中不允许关闭）。 */
    fun closeDistill() {
        if (!distillBusy) showDistill = false
    }

    fun onDistillTopicChange(value: String) {
        distillTopic = value
    }

    /** 对话指令「蒸馏 …」：把剩余主题写入蒸馏输入；未给主题时沿用手头检索词。 */
    fun onDistillCommand(text: String) {
        distillTopic = text
            .replace("知识蒸馏", "").replace("蒸馏", "").replace("采集知识", "")
            .replace("知识闭环", "").trim()
            .ifBlank { kbQuery }
    }

    fun runKnowledgeDistill() {
        val raw = distillTopic.trim()
        if (raw.isBlank() || distillBusy || !runtime().ready) return
        val topics = raw.split('，', ',', '、', ' ', '\n')
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .take(5)
        if (topics.isEmpty()) return
        distillBusy = true
        distillLines = listOf("正在按 ${library.label} · ${(stage ?: KnowledgeStage.L2).label} 规划…")
        scope.launch {
            val report = withContext(Dispatchers.IO) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                    val distiller = com.shadow.allthings.knowledge.KnowledgeDistiller(
                        collector = com.shadow.allthings.knowledge.WikipediaCollector(),
                        verifier = com.shadow.allthings.knowledge.ShadowLabVerifier(),
                        sink = com.shadow.allthings.knowledge.KnowledgeSink(runtime().knowledge) { action, detail ->
                            runtime().memory.audit("knowledge", action, detail)
                        }
                    )
                    distiller.run(
                        com.shadow.allthings.knowledge.DistillPlan(
                            library = library,
                            stage = stage ?: KnowledgeStage.L2,
                            subTags = listOfNotNull(subTag),
                            topics = topics
                        )
                    )
                }.getOrNull()
            }
            distillBusy = false
            distillLines = if (report == null) {
                listOf("蒸馏失败：网络或解析异常（已留审计，可稍后重试）")
            } else {
                listOf(report.summary) + report.lines + report.rejected.take(6).map { "· $it" }
            }
            reloadKb()
            onShadow("知识蒸馏：${report?.summary ?: "失败"}")
            onArsenalChanged()
        }
    }

    // ---------- 自动蒸馏（后台整轮）共用的展开口径 ----------

    /** 自动蒸馏开跑：置忙态（蒸馏按钮与弹窗据此锁定）。 */
    fun beginAutoDistill() {
        distillBusy = true
    }

    /** 自动蒸馏收尾：解除忙态、把整轮回执写入蒸馏行、并刷新当前库检索结果。 */
    fun endAutoDistill(receipt: String) {
        distillBusy = false
        distillLines = listOf(receipt)
        reloadKb()
    }
}
