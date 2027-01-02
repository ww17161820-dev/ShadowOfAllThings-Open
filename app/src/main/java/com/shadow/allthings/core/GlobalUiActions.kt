package com.shadow.allthings.core

import android.content.Context
import com.shadow.allthings.automation.AccessibilityBridge
import com.shadow.allthings.diagnostics.ErrorCenter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 唯一权威数据源的业务层写入器。
 *
 * 页面只发 [GlobalUiStateHub.Action]；本对象负责把它回写到真实业务层
 * （无障碍服务 / 加密库 / 只读镜像 / 任务回执），再归约到 [GlobalUiStateHub.state]。
 * 绝不在这里伪造计数：读不到就返回 0 并给出错误态。
 */
object GlobalUiActions {

    /** 唯一写锁：所有计数写入串行化，消除「看板异步刷新」与「握手读取」并发双写竞态。 */
    private val writeLock = kotlinx.coroutines.sync.Mutex()

    /** 预置技能数以技能库真实总数动态读取（镜像 skills 计数 / skilldex 表），不再写死常量。 */
    private fun readPresetSkills(runtime: ShadowRuntime): Int =
        if (!runtime.ready) 0
        else ErrorCenter.runCatching("GlobalUiActions") { runtime.dex.total() }.getOrDefault(0)

    private suspend fun writeCounts(
        runtime: ShadowRuntime,
        selfSkills: Int,
        sevenLibrary: Int,
        encyclopedia: Int,
        careers: Int,
        presetSkills: Int = readPresetSkills(runtime)
    ): GlobalUiStateHub.State = writeLock.withLock {
        if (!runtime.ready) {
            // 读失败保持 ERROR：绝不用 0 掩盖「业务层未就绪」
            return@withLock GlobalUiStateHub.reduce(
                GlobalUiStateHub.Action.Fail("业务层未就绪：真实计数暂不可用")
            )
        }
        if (selfSkills <= 0 && sevenLibrary <= 0 && encyclopedia <= 0 && careers <= 0 && presetSkills <= 0) {
            // 三路真实读取全部为 0 → 视为读取失败，保持 ERROR 不掩盖
            return@withLock GlobalUiStateHub.reduce(
                GlobalUiStateHub.Action.Fail("真实计数读取失败：镜像/加密库/百科均返回 0")
            )
        }
        GlobalUiStateHub.reduce(
            GlobalUiStateHub.Action.Counts(
                selfSkills = selfSkills,
                sevenLibrary = sevenLibrary,
                encyclopedia = encyclopedia,
                careers = careers,
                // 预置技能卡：读取真实技能库总数后再落表
                presetSkills = presetSkills
            )
        )
    }

    /** 看板刷新入口（非挂起）：统一在这里写入，页面/ViewModel 不再直接 reduce 计数。 */
    fun publishCatalog(runtime: ShadowRuntime, stats: com.shadow.allthings.ui.controllers.StatsController.Stats, selfSkills: Int) {
        runtime.scope.launch(Dispatchers.Default) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("GlobalUiActions") {
                writeCounts(runtime, selfSkills, stats.knowledge, stats.chatbook, stats.careers)
            }
        }
    }

    /** 打开应用那一刻的握手读取：权限服务 + 本地加密库 + 1.16GB 只读镜像，三路并发结果一次落表。 */
    suspend fun handshake(context: Context, runtime: ShadowRuntime): GlobalUiStateHub.State = withContext(Dispatchers.IO) {
        GlobalUiStateHub.reduce(GlobalUiStateHub.Action.Syncing)
        val counts = readCounts(runtime)
        // 无障碍状态必须在耗时的三库读取「之后」再取：服务往往在冷启动这几秒内才连上，
        // 先取会拿到 false，随后把 onServiceConnected 写进来的 true 覆盖掉（真机已复现）。
        val a11y = ErrorCenter.runCatching("GlobalUiActions") { AccessibilityBridge.isReady() }.getOrDefault(false)
        GlobalUiStateHub.reduce(
            GlobalUiStateHub.Action.A11yChanged(
                a11y,
                if (a11y) "看屏操控已授权" else "看屏操控未授权：去系统设置开启无障碍"
            )
        )
        writeCounts(runtime, counts.selfSkills, counts.sevenLibrary, counts.encyclopedia, counts.careers)
        val state = GlobalUiStateHub.current
        if (state.phase == GlobalUiStateHub.Phase.ERROR) {
            // 首次握手若读取失败，保持 ERROR 并说明原因，绝不自动"恢复"成假 READY
            return@withContext state
        }
        if (state.empty) {
            GlobalUiStateHub.reduce(GlobalUiStateHub.Action.Fail("只读系统镜像未就绪：请确认安装包完整后重新安装"))
        }
        GlobalUiStateHub.current
    }

    data class Counts(
        val selfSkills: Int = 0,
        val sevenLibrary: Int = 0,
        val encyclopedia: Int = 0,
        val careers: Int = 0
    )

    /** 三路真实读取：任一失败只降级为 0，不抛异常、不编数。 */
    fun readCounts(runtime: ShadowRuntime): Counts {
        if (!runtime.ready) return Counts()
        val self = ErrorCenter.runCatching("GlobalUiActions") { runtime.memory.skills().size }.getOrDefault(0)
        val seven = ErrorCenter.runCatching("GlobalUiActions") {
            runtime.knowledge.mirrorTotalFast()
        }.getOrDefault(0).takeIf { it > 0 }
            ?: ErrorCenter.runCatching("GlobalUiActions") { runtime.knowledge.countOf(com.shadow.allthings.data.KnowledgeLibrary.TROUBLESHOOTING) }.getOrDefault(0)
        val encyclopedia = ErrorCenter.runCatching("GlobalUiActions") { runtime.chatbook.countNow() }.getOrDefault(0)
        val careers = ErrorCenter.runCatching("GlobalUiActions") { runtime.careers.total() }.getOrDefault(0)
        return Counts(self, seven, encyclopedia, careers)
    }

    suspend fun refresh(runtime: ShadowRuntime): GlobalUiStateHub.State = withContext(Dispatchers.IO) {
        val c = readCounts(runtime)
        writeCounts(runtime, c.selfSkills, c.sevenLibrary, c.encyclopedia, c.careers)
    }

    /** 5.1.0 跨页共享：记忆隐私模式回写到唯一 UI 状态源，五个页面同步刷新。 */
    fun publishMemoryMode(
        mode: String = ErrorCenter.runCatching("GlobalUiActions") {
            com.shadow.allthings.omni.MemoryControl.mode().name
        }.getOrDefault("NORMAL")
    ): GlobalUiStateHub.State = GlobalUiStateHub.reduce(GlobalUiStateHub.Action.MemoryMode(mode))

    /** 5.1.0 跨页共享：适配器扫描/运行状态回写，五页状态条实时一致。 */
    fun publishAdapterActive(active: Boolean): GlobalUiStateHub.State =
        GlobalUiStateHub.reduce(GlobalUiStateHub.Action.AdapterActive(active))

    /** 无障碍授权回写：业务层真实状态 → 唯一状态源。 */
    fun syncA11y(note: String = ""): GlobalUiStateHub.State {
        val granted = ErrorCenter.runCatching("GlobalUiActions") { AccessibilityBridge.isReady() }.getOrDefault(false)
        return GlobalUiStateHub.reduce(GlobalUiStateHub.Action.A11yChanged(granted, note))
    }

    /**
     * 显式授权回写：服务 onServiceConnected / onDestroy 里直接给出真值。
     * 不再二次查 isReady()，避免「刚 attach 完立刻读还是 false」把已授权的状态写成未授权。
     */
    fun syncA11y(granted: Boolean, note: String = ""): GlobalUiStateHub.State =
        GlobalUiStateHub.reduce(GlobalUiStateHub.Action.A11yChanged(granted, note))

    /**
     * 4.0.0 数字身体快照统一写入口：页面/系统只上报原始读数，
     * 由 GlobalUiStateHub 归约出身体快照、生命节律相位、晨昏反思简报与一句话心声。
     * 充电状态或电量变化同时作为硬件事件源进入 AutomationEventBus。
     */
    fun publishBody(
        runtime: ShadowRuntime,
        batteryPercent: Int,
        thermalStatus: Int,
        charging: Boolean,
        online: Boolean,
        accessibilityReady: Boolean,
        availableMemMb: Long = 0L,
        peripherals: List<String> = emptyList(),
        hourOfDay: Int? = null,
        now: Long = System.currentTimeMillis()
    ): GlobalUiStateHub.State {
        val previous = GlobalUiStateHub.current.body
        val memories = if (runtime.ready) {
            ErrorCenter.runCatching("GlobalUiActions") {
                runtime.living.soul.timeline(3).map { it.summary.take(48) }
            }.getOrDefault(emptyList())
        } else emptyList()
        val counts = if (runtime.ready) {
            ErrorCenter.runCatching("GlobalUiActions") { runtime.lifeMemory.counts() }.getOrNull().orEmpty()
        } else emptyMap()
        val state = GlobalUiStateHub.reduce(
            GlobalUiStateHub.Action.Body(
                batteryPercent = batteryPercent,
                thermalStatus = thermalStatus,
                charging = charging,
                online = online,
                accessibilityReady = accessibilityReady,
                availableMemMb = availableMemMb,
                peripherals = peripherals,
                hourOfDay = hourOfDay,
                recentMemories = memories,
                memoryCounts = counts,
                at = now
            )
        )
        // 真实状态变化才发事件，避免 UI 轮询造成事件风暴
        if (previous.charging != charging) {
            ErrorCenter.runCatching("GlobalUiActions") {
                com.shadow.allthings.bus.AutomationEventBus.emitBattery(batteryPercent, charging)
            }
        }
        // 4.5.0：桌面动态生命小组件随相位/心声变化刷新（仅状态变化时刷新）
        if (runtime.ready) {
            ErrorCenter.runCatching("GlobalUiActions") {
                com.shadow.allthings.widget.LifeWidgetProvider.refresh(runtime.appContext, state)
            }
        }
        // 4.3.0 P2：充电触发晨间/夜间章节反思（纯本地、幂等）
        val rhythmNow = state.rhythm
        if (rhythmNow != null && rhythmNow.reflectionDue && runtime.ready) {
            ErrorCenter.runCatching("GlobalUiActions") {
                val chapter = com.shadow.allthings.life.autobiography.AutobiographyReflector.onRhythm(
                    runtime.autobiography,
                    rhythmNow,
                    now
                )
                if (chapter != null) {
                    runtime.living.soul.record(
                        organ = com.shadow.allthings.living.WorldOrgan.BRAIN,
                        kind = "autobiography_reflection",
                        summary = "因果自传生成${chapter.kind.label}：${chapter.title}",
                        source = "autobiography",
                        verified = true,
                        payload = mapOf("chapterId" to chapter.id, "date" to chapter.dateKey, "phase" to rhythmNow.phase.name)
                    )
                }
            }
        }
        return state
    }

    /** 硬件连接变化写入身体外设清单，继续走同一单向数据流。 */
    fun publishPeripherals(runtime: ShadowRuntime, peripherals: List<String>) {
        val body = GlobalUiStateHub.current.body
        publishBody(
            runtime,
            batteryPercent = body.batteryPercent,
            thermalStatus = body.thermalStatus,
            charging = body.charging,
            online = body.online,
            accessibilityReady = body.accessibilityReady,
            availableMemMb = body.availableMemMb,
            peripherals = peripherals,
            now = System.currentTimeMillis()
        )
    }

    fun taskStart(label: String, detail: String = "") =
        GlobalUiStateHub.reduce(GlobalUiStateHub.Action.Task(label, ready = false, detail = detail))

    fun taskFinish(label: String, ok: Boolean, detail: String = "") =
        GlobalUiStateHub.reduce(
            GlobalUiStateHub.Action.Task(
                label,
                ready = true,
                detail = (if (ok) "完成：" else "结束：") + detail
            )
        )

    /** 动作统一入口：页面发什么，就在业务层落什么，再同步重绘。 */
    suspend fun perform(runtime: ShadowRuntime, action: GlobalUiStateHub.Action): GlobalUiStateHub.State = when (action) {
        is GlobalUiStateHub.Action.A11yChanged -> syncA11y(action.note)
        is GlobalUiStateHub.Action.Counts -> refresh(runtime)
        is GlobalUiStateHub.Action.Task -> GlobalUiStateHub.reduce(action)
        is GlobalUiStateHub.Action.Body -> GlobalUiStateHub.reduce(action)
        is GlobalUiStateHub.Action.MemoryMode -> GlobalUiStateHub.reduce(action)
        is GlobalUiStateHub.Action.AdapterActive -> GlobalUiStateHub.reduce(action)
        GlobalUiStateHub.Action.Syncing, GlobalUiStateHub.Action.Refresh -> refresh(runtime)
        is GlobalUiStateHub.Action.Fail -> GlobalUiStateHub.reduce(action)
        GlobalUiStateHub.Action.Reset -> GlobalUiStateHub.reduce(action)
    }
}
