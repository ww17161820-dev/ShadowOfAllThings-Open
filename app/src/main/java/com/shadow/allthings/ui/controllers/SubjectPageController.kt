package com.shadow.allthings.ui.controllers

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.shadow.allthings.core.ShadowRuntime
import com.shadow.allthings.core.expert.ExpertCenterRepository
import com.shadow.allthings.core.expert.ExpertEntry
import com.shadow.allthings.core.expert.ExpertEvidence
import com.shadow.allthings.core.expert.ExpertWorkbench
import com.shadow.allthings.data.ChatMessage
import com.shadow.allthings.digital.DigitalTask
import com.shadow.feature.subject.SubjectUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 批次 E：按 feature 边界拆 ShadowViewModel —— 互动主页（Subject）专属状态控制器。
 *
 * 互动主页的读取状态（对话消息 / 输入框 / 思考态 / 思维链 / 语音提示 / 免提态 /
 * 数字生命任务与屏幕观察提示 / 议会圆桌与目录弹层 / 专家中心与召唤芯片 / 无障碍中心）
 * 全部归本控制器持有；专家域引擎交互（`ExpertCenterRepository` 本地目录检索、
 * `runWorkbench` / `runTeam` 执行器）迁入本控制器。
 *
 * - 页面只读 [uiState] 产出的不可变 `SubjectUiState`；
 * - 动作经 `SubjectActions` 由 ViewModel 转发到本控制器（发送主链路、语音免提、议会导航
 *   属于跨模块主流程，仍由 ViewModel 编排并回写本控制器状态）；
 * - 对话留痕通过 [onShadow] 回调注入，不反向引用 ViewModel。
 *
 * 模块依赖方向：本类位于 app 层，可使用 app 引擎与 :feature:subject 的只读契约；
 * :feature:subject 不依赖本类。
 */
class SubjectPageController(
    private val scope: CoroutineScope,
    private val context: () -> Context,
    private val runtime: () -> ShadowRuntime,
    private val onShadow: (String) -> Unit
) {

    // ---------- 对话主流程读取状态（由 ViewModel 主链路写入） ----------
    var messages by mutableStateOf<List<ChatMessage>>(emptyList())
    var input by mutableStateOf("")
    var thinking by mutableStateOf<Boolean>(false)
    var partialText by mutableStateOf("")
    var voiceHint by mutableStateOf<String?>(null)
    var chainSteps by mutableStateOf<List<String>>(emptyList())
    var chainExpanded by mutableStateOf(false)
    var chainTitle by mutableStateOf("思维链 · 待命")

    // ---------- 数字生命任务与屏幕观察提示 ----------
    var digitalTask by mutableStateOf<DigitalTask?>(null)
    var digitalScreenNote by mutableStateOf("尚未观察屏幕")

    // ---------- 免提 / 议会圆桌 / 无障碍中心弹层开关 ----------
    var handsFreeOn by mutableStateOf(com.shadow.allthings.voice.HandsFreeService.running)
    var councilRoundOpen by mutableStateOf(false)
    var councilCatalogAutoOpen by mutableStateOf(false)
    var universalA11yOpen by mutableStateOf(false)

    // ---------- 万物专家中心与专家召唤芯片 ----------
    var expertCenterOpen by mutableStateOf(false)
    var expertCenterQuery by mutableStateOf("")
    var expertTeamReport by mutableStateOf("")
    var expertTeamRunning by mutableStateOf(false)
    var pinnedExpert by mutableStateOf<ExpertEntry?>(null)
    var expertPickerOpen by mutableStateOf(false)

    private val expertCenterRepo: ExpertCenterRepository by lazy {
        ExpertCenterRepository(context(), runtime())
    }

    /** 互动主页单一不可变 UiState 投影（状态下流）。 */
    fun uiState(): SubjectUiState = SubjectUiState(
        messages = messages,
        thinking = thinking,
        chainSteps = chainSteps,
        chainTitle = chainTitle,
        chainExpanded = chainExpanded,
        digitalTask = digitalTask,
        digitalScreenNote = digitalScreenNote,
        input = input,
        partialText = partialText,
        voiceHint = voiceHint,
        handsFreeOn = handsFreeOn,
        councilRoundOpen = councilRoundOpen,
        councilCatalogAutoOpen = councilCatalogAutoOpen,
        expertCenterOpen = expertCenterOpen,
        universalA11yOpen = universalA11yOpen,
        pinnedExpertName = pinnedExpert?.name,
        expertPickerOpen = expertPickerOpen
    )

    /** 输入框文字变化（受控输入）。 */
    fun onInputChange(value: String) {
        input = value
    }

    /** 深度思考折叠块展开 / 收起。 */
    fun toggleChainExpanded() {
        chainExpanded = !chainExpanded
    }

    fun openExpertPicker() {
        expertPickerOpen = true
    }

    fun closeExpertPicker() {
        expertPickerOpen = false
    }

    fun openExpertCenter(query: String = "") {
        expertCenterQuery = query
        expertCenterOpen = true
    }

    fun closeExpertCenter() {
        expertCenterOpen = false
    }

    /** 召唤专家进对话（医院式：叫号入会，随时可摘）。 */
    fun pinExpert(entry: ExpertEntry) {
        pinnedExpert = entry
        expertPickerOpen = false
        onShadow("🧑‍⚕️ 已召唤「${entry.name}」进对话；绑定能力：${entry.bindingLabel}。接下来你说的话由它的真实本地执行器接单。")
    }

    /** 摘掉专家芯片，回归主脑接单。 */
    fun clearPinnedExpert() {
        val n = pinnedExpert?.name ?: return
        pinnedExpert = null
        onShadow("「$n」已退出对话，回归主脑接单。")
    }

    /** 专家选择器检索（常驻目录，轻量）。 */
    fun searchExpertsForPicker(query: String): List<ExpertEntry> =
        runCatching { expertCenterRepo.catalog().searchResident(query, limit = 12).map { it.entry } }
            .getOrDefault(emptyList())

    /** 已召唤专家优先接单：走它绑定的真实本地执行器（不经主脑分流）。 */
    fun sendToPinnedExpert(text: String) {
        val expert = pinnedExpert ?: return
        messages = messages + ChatMessage(0, ChatMessage.ROLE_USER, "【${expert.name}】$text", System.currentTimeMillis())
        thinking = true
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching { expertCenterRepo.runWorkbench(expert, text) }.getOrElse {
                    ExpertWorkbench.Outcome(
                        false, "工作台异常",
                        "${it.javaClass.simpleName}: ${it.message.orEmpty().take(120)}",
                        ExpertEvidence.UNVERIFIED
                    )
                }
            }
            thinking = false
            onShadow("【${expert.name} · ${outcome.executor}】\n${outcome.render()}")
        }
    }

    /** 专家团串行编排（本地目录 + 执行器）。 */
    fun runExpertTeam(goal: String, teamId: String? = null) {
        val g = goal.trim()
        if (g.isEmpty()) {
            expertTeamReport = "请先输入目标，例如：叫测试专家检查应用。"
            return
        }
        if (expertTeamRunning) return
        expertTeamRunning = true
        expertTeamReport = "专家团串行执行中…"
        scope.launch {
            val run = withContext(Dispatchers.IO) {
                runCatching { expertCenterRepo.runTeam(g, teamId) }.getOrNull()
            }
            expertTeamReport = run?.report
                ?: "专家团运行失败：本地目录不可用或执行异常，未执行任何步骤。"
            expertTeamRunning = false
        }
    }
}
