package com.shadow.allthings.core

import com.shadow.allthings.digital.BodySnapshot
import com.shadow.allthings.digital.LifeRhythm
import com.shadow.allthings.digital.RhythmReading
import com.shadow.allthings.life.MemoryLayer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.updateAndGet

/**
 * 全应用唯一权威数据源（单向数据流）。
 *
 * 设计约束（4.0.0）：
 *  1. 五个页面不再各自查询缓存、各自持有计数；只订阅 [state] 展示；
 *  2. 任何点击/授权/合成/入库/身体读数都封装成 [Action]，由 [GlobalUiActions] 回写业务层后再 reduce；
 *  3. 计数口径固定且可区分：自建技能 / 预置 9,581；全库 593,775 / 百科 420,000（派生总数 1,013,775）；职业卡 14,640；
 *  4. 数字身体快照与生理节律相位也归本唯一源，页面只读 [State.body]/[State.rhythm]；
 *  5. 纯 Kotlin（零 Android 依赖），可直接单元测试。
 */
object GlobalUiStateHub {

    /**
     * 2.1.0：能力卡总数（第 35 张为全中枢实时 3D 空间建模与黑曜星际战甲全息引擎）。
     * 唯一权威口径：必须与 CapabilityRegistry.all.size 始终保持一致。
     */
    const val CAPABILITY_CARD_COUNT = 35

    const val PRESET_SKILL_COUNT = 9581
    const val SEVEN_LIBRARY_COUNT = 593775
    const val ENCYCLOPEDIA_COUNT = 420000
    const val CAREER_CARD_COUNT = 14640

    enum class Phase { LOADING, SYNCING, READY, EMPTY, ERROR }

    /** 当前运行任务就绪态：页面只读这个，不再各自探测。 */
    data class TaskState(
        val label: String = "",
        val ready: Boolean = true,
        val detail: String = ""
    ) {
        val busy: Boolean get() = label.isNotBlank() && !ready
    }

    data class State(
        val phase: Phase = Phase.LOADING,
        val a11yGranted: Boolean = false,
        val a11yNote: String = "正在读取无障碍授权状态",
        // 2.0.3：首帧一律为 0，等真实读取完成后再落表，绝不先显示假满额数字
        val presetSkills: Int = 0,
        val selfSkills: Int = 0,
        val sevenLibraryCount: Int = 0,
        val encyclopediaCount: Int = 0,
        val careerCount: Int = 0,
        val task: TaskState = TaskState(),
        val error: String = "",
        val revision: Long = 0L,
        val syncedAt: Long = 0L,
        // 4.0.0 数字身体快照与生命节律相位（唯一权威源）
        val body: BodySnapshot = BodySnapshot(),
        val rhythm: RhythmReading? = null,
        // 5.1.0 跨页共享状态：记忆隐私模式与适配器运行态，五页统一订阅
        val memoryMode: String = "NORMAL",
        val adapterActive: Boolean = false,
        val lastAction: String = ""
    ) {
        val skillTotal: Int get() = presetSkills + selfSkills
        val knowledgeTotal: Int get() = sevenLibraryCount + encyclopediaCount
        val empty: Boolean get() = sevenLibraryCount <= 0 && encyclopediaCount <= 0
        val a11yLabel: String get() = if (a11yGranted) "已授权" else "未授权"
        val memoryModeLabel: String
            get() = when (memoryMode.uppercase()) {
                "INCOGNITO" -> "无痕模式"
                "WITHHOLD" -> "暂不引用"
                else -> "正常记忆"
            }
        val adapterLabel: String get() = if (adapterActive) "适配器运行中" else "适配器待命"
        val rhythmPhaseLabel: String get() = rhythm?.label ?: "平稳待机"
        val voiceLine: String get() = rhythm?.voiceLine ?: "正在读取身体状态"
        val reflectionBrief: String get() = rhythm?.reflectionBrief.orEmpty()
        val bodySummary: String get() = body.summary()
    }

    /** 页面动作 → 业务层回写 → 唯一状态源刷新。 */
    sealed interface Action {
        data class A11yChanged(val granted: Boolean, val note: String = "") : Action

        data class Counts(
            val selfSkills: Int? = null,
            val sevenLibrary: Int? = null,
            val encyclopedia: Int? = null,
            val careers: Int? = null,
            val presetSkills: Int? = null
        ) : Action

        data class Task(val label: String, val ready: Boolean, val detail: String = "") : Action

        /** 身体读数统一入口：电量/温度/充电/网络/无障碍/外设 → 身体快照 + 生命相位。 */
        data class Body(
            val batteryPercent: Int,
            val thermalStatus: Int = 0,
            val charging: Boolean = false,
            val online: Boolean = true,
            val accessibilityReady: Boolean = false,
            val availableMemMb: Long = 0L,
            val peripherals: List<String> = emptyList(),
            val hourOfDay: Int? = null,
            val recentMemories: List<String> = emptyList(),
            val memoryCounts: Map<MemoryLayer, Int> = emptyMap(),
            val at: Long = System.currentTimeMillis()
        ) : Action

        data class MemoryMode(val mode: String) : Action
        data class AdapterActive(val active: Boolean) : Action

        data object Syncing : Action
        data object Refresh : Action
        data class Fail(val message: String) : Action
        data object Reset : Action
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    val current: State get() = _state.value

    /** 纯状态归约：只接收 Action，不允许页面绕过它直接改状态。 */
    @Synchronized
    fun reduce(action: Action): State = _state.updateAndGet { s ->
        val next = when (action) {
            is Action.A11yChanged -> s.copy(
                a11yGranted = action.granted,
                a11yNote = action.note.ifBlank { if (action.granted) "看屏操控已授权" else "看屏操控未授权" }
            )
            is Action.Counts -> s.copy(
                selfSkills = action.selfSkills?.coerceAtLeast(0) ?: s.selfSkills,
                presetSkills = action.presetSkills?.coerceAtLeast(0)
                    ?: if (action.selfSkills != null && s.presetSkills == 0) PRESET_SKILL_COUNT else s.presetSkills,
                sevenLibraryCount = action.sevenLibrary?.coerceAtLeast(0) ?: s.sevenLibraryCount,
                encyclopediaCount = action.encyclopedia?.coerceAtLeast(0) ?: s.encyclopediaCount,
                careerCount = action.careers?.coerceAtLeast(0) ?: s.careerCount,
                // 真实计数落表即视为恢复：LOADING / SYNCING / ERROR 都允许回到 READY
                phase = Phase.READY,
                error = ""
            )
            is Action.Task -> s.copy(
                task = TaskState(action.label.take(80), action.ready, action.detail.take(160))
            )
            is Action.Body -> {
                val snapshot = s.body.copy(
                    batteryPercent = action.batteryPercent.coerceIn(0, 100),
                    thermalStatus = action.thermalStatus.coerceAtLeast(0),
                    charging = action.charging,
                    online = action.online,
                    accessibilityReady = action.accessibilityReady,
                    availableMemMb = action.availableMemMb.coerceAtLeast(0L),
                    peripherals = action.peripherals.distinct(),
                    measuredAt = action.at
                )
                val hour = action.hourOfDay ?: java.util.Calendar.getInstance().apply {
                    timeInMillis = action.at
                }.get(java.util.Calendar.HOUR_OF_DAY)
                val rhythm = LifeRhythm.derive(
                    body = snapshot,
                    hourOfDay = hour,
                    previousCharging = s.body.charging,
                    now = action.at,
                    recentMemories = action.recentMemories,
                    memoryCounts = action.memoryCounts
                )
                s.copy(body = snapshot, rhythm = rhythm)
            }
            is Action.MemoryMode -> s.copy(memoryMode = action.mode.uppercase().take(16))
            is Action.AdapterActive -> s.copy(adapterActive = action.active)
            Action.Syncing -> s.copy(phase = Phase.SYNCING, error = "")
            Action.Refresh -> s.copy(phase = Phase.SYNCING, error = "")
            is Action.Fail -> s.copy(phase = Phase.ERROR, error = action.message.take(240))
            Action.Reset -> State()
        }
        val actionTag = when (action) {
            is Action.A11yChanged -> "a11y"
            is Action.Counts -> "counts"
            is Action.Task -> "task"
            is Action.Body -> "body"
            is Action.MemoryMode -> "memory_mode"
            is Action.AdapterActive -> "adapter"
            Action.Syncing -> "syncing"
            Action.Refresh -> "refresh"
            is Action.Fail -> "fail"
            Action.Reset -> "reset"
        }
        val settled = next.copy(
            revision = s.revision + 1,
            lastAction = actionTag,
            syncedAt = if (action is Action.Reset) 0L else System.currentTimeMillis(),
            phase = when {
                action is Action.Reset -> Phase.LOADING
                next.phase == Phase.READY && next.empty -> Phase.EMPTY
                else -> next.phase
            }
        )
        settled
    }

    fun resetForTest() {
        _state.value = State()
    }
}
