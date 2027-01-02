package com.shadow.allthings.diagnostics

import android.content.Context
import android.util.Log
import com.shadow.allthings.core.ShadowRuntime
import com.shadow.allthings.core.HeavyWork
import com.shadow.allthings.automation.ActionCodec
import com.shadow.allthings.data.ShadowDb
import com.shadow.allthings.data.SystemMirror
import com.shadow.allthings.security.HighRiskPolicy
import com.shadow.allthings.security.LanOnlyPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 应用内置自我全面体检与免疫自愈引擎（2.0.4）。
 *
 * 设计原则：
 *  1. **可单测**：所有判定集中在纯函数 [evaluate] 上，输入是不可变的 [Snapshot]，
 *     不触碰 Android / 数据库；[run] 只负责采集真实事实与执行修复；
 *  2. **只读体检**：体检本身绝不改业务数据；修复动作全部显式列在 [Heal.action] 里，
 *     逐条可审计、可解释；
 *  3. **自愈不崩溃**：索引损坏 / 状态图死路径 / 悬挂任务 / 失效技能卡 / Keystore 失效
 *     一律自动修复，修复结果写审计日志并生成《自我体检与修复报告》；
 *  4. **充电静默定期自检**：接入 Dreamkeeper 的充电休眠窗口，低优先级线程池执行，
 *     12 小时节流，首帧零阻塞。
 */
object SelfAuditAndHealEngine {

    enum class Severity { OK, WARN, ERROR }

    data class Check(
        val id: String,
        val title: String,
        val severity: Severity,
        val detail: String
    )

    /** 体检输入：全部为纯数据，便于在 JVM 单测里构造各种故障场景。 */
    data class Snapshot(
        val graphReady: Boolean = true,
        val mirrorReady: Boolean = false,
        val mirrorError: String = "",
        val mirrorBytes: Long = 0L,
        val mirrorExpected: Long = 0L,
        val dbEncrypted: Boolean = false,
        val dbOk: Boolean = false,
        val keystoreRecovered: Boolean = false,
        val a11yGranted: Boolean = false,
        val notifyListener: Boolean = false,
        val busSubscribers: Int = 0,
        val busDelivered: Long = 0L,
        val hungTasks: Int = 0,
        val pendingTasks: Int = 0,
        val skillCards: Int = 0,
        val brokenSkills: Int = 0,
        val worldStates: Int = 0,
        val worldDeadPaths: Int = 0,
        val fundsGuardOk: Boolean = true,
        val nonFundsGuardOk: Boolean = true,
        val egressGuardOk: Boolean = true,
        val hubPhase: String = "READY"
    )

    /** 一个可执行的修复动作。 */
    data class Heal(val id: String, val title: String)

    data class Result(
        val checks: List<Check>,
        val heals: List<Heal>,
        val score: Int
    ) {
        val errors: Int get() = checks.count { it.severity == Severity.ERROR }
        val warnings: Int get() = checks.count { it.severity == Severity.WARN }
        val healthy: Boolean get() = errors == 0
    }

    /** 体检 + 修复的完整报告。 */
    data class Report(
        val at: Long,
        val before: Result,
        val after: Result,
        val appliedHeals: List<String>,
        val failedHeals: List<String>,
        val note: String
    ) {
        val healed: Boolean get() = appliedHeals.isNotEmpty()
    }

    const val ACTION_REBUILD_INDEX = "rebuild_index"
    const val ACTION_CLEAR_HUNG_QUEUE = "clear_hung_queue"
    const val ACTION_ROLLBACK_WORLD = "rollback_world"
    const val ACTION_QUARANTINE_SKILLS = "quarantine_skills"
    const val ACTION_REFRESH_HUB = "refresh_hub"
    const val ACTION_RECOVER_KEYSTORE = "recover_keystore"

    private const val PREFS = "shadow_settings"
    private const val KEY_LAST_AUDIT = "self_audit_last_at"
    private const val KEY_LAST_SCORE = "self_audit_last_score"
    private const val IDLE_INTERVAL_MS = 12L * 60 * 60 * 1000

    private const val TAG = "SelfAudit"

    // ------------------------------------------------------------ 纯判定

    /**
     * 纯体检：把 [Snapshot] 翻译成若干条 [Check]，并给出需要执行的 [Heal] 计划。
     * 不读取任何外部状态，不做任何副作用，可在单测里任意构造。
     */
    fun evaluate(s: Snapshot): Result {
        val checks = ArrayList<Check>(10)

        // ① 1.16GB 只读镜像完整性 + SQLCipher 加密库索引完整性
        val mirrorBad = !s.mirrorReady || s.mirrorError.isNotBlank() ||
            (s.mirrorExpected > 0L && s.mirrorBytes != s.mirrorExpected)
        checks += when {
            !s.graphReady -> Check("mirror", "只读镜像与库索引", Severity.WARN, "装配未就绪，本轮跳过镜像校验")
            mirrorBad -> Check(
                "mirror", "只读镜像与库索引", Severity.ERROR,
                s.mirrorError.ifBlank {
                    if (!s.mirrorReady) "只读镜像未挂载（${s.mirrorBytes / 1048576} MB）"
                    else "镜像字节数不符：actual=${s.mirrorBytes} expected=${s.mirrorExpected}"
                }
            )
            else -> Check(
                "mirror", "只读镜像与库索引", Severity.OK,
                "镜像 ${s.mirrorBytes / 1048576} MB 校验通过，加密索引可用"
            )
        }
        checks += if (s.dbEncrypted && s.dbOk) {
            Check(
                "database", "SQLCipher 加密库", Severity.OK,
                if (s.keystoreRecovered) "Keystore 曾失效，已免疫自愈重建加密库" else "整库静态加密，口令由 Keystore 包裹"
            )
        } else {
            Check("database", "SQLCipher 加密库", Severity.ERROR, "加密库不可用，需重建")
        }

        // ② 无障碍 / 通知监听 / 事件总线 / 工作流队列
        checks += if (s.a11yGranted) {
            Check("a11y", "无障碍服务", Severity.OK, "看屏操控已授权")
        } else {
            Check("a11y", "无障碍服务", Severity.WARN, "无障碍未授权：点击/输入类动作不可用")
        }
        checks += if (s.notifyListener) {
            Check("notify", "通知监听", Severity.OK, "通知大脑已接入系统事件流")
        } else {
            Check("notify", "通知监听", Severity.WARN, "通知监听未连接：验证码/取件码捕获不可用")
        }
        checks += if (s.busSubscribers > 0) {
            Check(
                "bus", "事件总线", Severity.OK,
                "${s.busSubscribers} 个订阅者在线，累计投递 ${s.busDelivered} 条"
            )
        } else {
            Check("bus", "事件总线", Severity.WARN, "事件总线无订阅者，无人值守闭环降级")
        }
        checks += if (s.hungTasks > 0) {
            Check("queue", "工作流队列", Severity.ERROR, "发现 ${s.hungTasks} 条悬挂任务（长时间 RUNNING）")
        } else {
            Check("queue", "工作流队列", Severity.OK, "待办 ${s.pendingTasks} 条，无悬挂任务")
        }

        // ③ 技能卡与世界模型状态图
        checks += if (s.brokenSkills > 0) {
            Check("skills", "技能卡", Severity.ERROR, "${s.brokenSkills}/${s.skillCards} 张技能卡步骤损坏")
        } else {
            Check("skills", "技能卡", Severity.OK, "${s.skillCards} 张技能卡结构完整")
        }
        checks += when {
            s.worldDeadPaths > 0 -> Check("world", "世界模型状态图", Severity.ERROR, "发现 ${s.worldDeadPaths} 条悬挂死路径")
            s.worldStates == 0 -> Check("world", "世界模型状态图", Severity.WARN, "状态图为空，等待运行期采集")
            else -> Check("world", "世界模型状态图", Severity.OK, "${s.worldStates} 个状态节点连通")
        }

        // ④ 安全策略与隔离状态（活体金丝雀校验）
        checks += if (s.fundsGuardOk && s.nonFundsGuardOk && s.egressGuardOk) {
            Check("security", "安全策略与隔离", Severity.OK, "三类高危判定与局域网出网隔离均正常")
        } else {
            Check(
                "security", "安全策略与隔离", Severity.ERROR,
                buildString {
                    if (!s.fundsGuardOk) append("资金动作漏判；")
                    if (!s.nonFundsGuardOk) append("非资金语境误拦；")
                    if (!s.egressGuardOk) append("公网明文出网未拦截；")
                }.trimEnd('；')
            )
        }
        checks += if (s.hubPhase == "ERROR") {
            Check("hub", "全局状态源", Severity.WARN, "状态源处于 ERROR 态，本轮将强制刷新")
        } else {
            Check("hub", "全局状态源", Severity.OK, "状态源 $s.hubPhase")
        }

        // 修复计划：与异常逐条对应
        val heals = ArrayList<Heal>(4)
        if (mirrorBad && s.graphReady) heals += Heal(ACTION_REBUILD_INDEX, "重建只读镜像与倒排索引")
        if (s.hungTasks > 0) heals += Heal(ACTION_CLEAR_HUNG_QUEUE, "清理 ${s.hungTasks} 条悬挂任务")
        if (s.worldDeadPaths > 0) heals += Heal(ACTION_ROLLBACK_WORLD, "回滚世界模型原子快照并剪除死路径")
        if (s.brokenSkills > 0) heals += Heal(ACTION_QUARANTINE_SKILLS, "隔离 ${s.brokenSkills} 张失效技能卡")
        if (!s.dbEncrypted || !s.dbOk) heals += Heal(ACTION_RECOVER_KEYSTORE, "备份异常库并重建加密数据库")
        if (heals.isNotEmpty() || s.hubPhase == "ERROR") heals += Heal(ACTION_REFRESH_HUB, "刷新全局状态源")

        var penalty = 0
        checks.forEach { c ->
            penalty += when (c.severity) {
                Severity.ERROR -> 18
                Severity.WARN -> 5
                Severity.OK -> 0
            }
        }
        return Result(checks, heals, (100 - penalty).coerceIn(0, 100))
    }

    /** 生成人类可读的《自我体检与修复报告》。 */
    fun formatReport(r: Report): String = buildString {
        append("【自我体检与修复报告】\n")
        append("综合健康分：${r.after.score}/100（异常 ${r.after.errors} · 预警 ${r.after.warnings}）\n")
        r.after.checks.forEach { c ->
            val mark = when (c.severity) {
                Severity.OK -> "✓"
                Severity.WARN -> "!"
                Severity.ERROR -> "✗"
            }
            append("$mark ${c.title}：${c.detail}\n")
        }
        if (r.appliedHeals.isEmpty()) {
            append("免疫自愈：无需修复，系统状态良好。")
        } else {
            append("免疫自愈：已执行 ${r.appliedHeals.size} 项修复 → ${r.appliedHeals.joinToString("；")}")
            if (r.failedHeals.isNotEmpty()) append("｜失败：${r.failedHeals.joinToString("；")}")
        }
        if (r.note.isNotBlank()) append("\n$r.note")
    }.trim()

    // ------------------------------------------------------------ 真实采集

    /** 从装配图采集真实事实；任何单个模块异常只降级为该项异常，不击穿体检。 */
    fun collect(runtime: ShadowRuntime, context: Context? = null): Snapshot {
        if (!runtime.ready) return Snapshot(graphReady = false)
        val db = runCatching { runtime.db }.getOrNull()
        val mirrorBytes = runCatching {
            val dir = context?.applicationInfo?.nativeLibraryDir ?: return@runCatching 0L
            java.io.File(dir, "libshadow_system_ro.so").takeIf { it.isFile }?.length()
                ?: java.io.File(runtime.appContext.filesDir, "libshadow_system_ro.so").takeIf { it.isFile }?.length()
                ?: 0L
        }.getOrDefault(0L)
        val expected = runCatching {
            val raw = runtime.appContext.assets.open("system_mirror_manifest.json")
                .bufferedReader(Charsets.UTF_8).use { it.readText() }
            org.json.JSONObject(raw).optLong("bytes", 0L)
        }.getOrDefault(0L)
        val skills = runCatching { runtime.memory.skills() }.getOrDefault(emptyList())
        val broken = runCatching {
            skills.count { card ->
                runCatching { ActionCodec.decode(card.steps) }.getOrDefault(emptyList()).isEmpty() &&
                    card.goal.isBlank()
            }
        }.getOrDefault(0)
        val hung = runCatching { runtime.tasks.hungCount() }.getOrDefault(0)
        val pending = runCatching { runtime.tasks.pendingCount() }.getOrDefault(0)
        val deadPaths = runCatching { runtime.world.deadPaths() }.getOrDefault(0)
        val worldStates = runCatching { runtime.world.stats()["states"] ?: 0 }.getOrDefault(0)

        return Snapshot(
            graphReady = true,
            mirrorReady = runCatching { runtime.knowledge.isMirrorReady() }.getOrDefault(false),
            mirrorError = runCatching { SystemMirror.lastIntegrityError.orEmpty() }.getOrDefault(""),
            mirrorBytes = mirrorBytes,
            mirrorExpected = expected,
            dbEncrypted = db?.encrypted == true,
            dbOk = runCatching { db != null && db.count("knowledge") >= 0 }.getOrDefault(false),
            keystoreRecovered = db?.selfHealed == true,
            a11yGranted = runCatching { com.shadow.allthings.automation.AccessibilityBridge.isReady() }.getOrDefault(false),
            notifyListener = runCatching { com.shadow.allthings.care.NotificationBrainRuntime.listenerConnected }.getOrDefault(false),
            busSubscribers = runCatching { com.shadow.allthings.runtime.EventDispatcher.subscriberCount() }.getOrDefault(0),
            busDelivered = runCatching { com.shadow.allthings.bus.AutomationEventBus.deliveredCount }.getOrDefault(0L),
            hungTasks = hung,
            pendingTasks = pending,
            skillCards = skills.size,
            brokenSkills = broken,
            worldStates = worldStates,
            worldDeadPaths = deadPaths,
            fundsGuardOk = canaryFunds(),
            nonFundsGuardOk = canaryNonFunds(),
            egressGuardOk = canaryEgress(),
            hubPhase = runCatching { com.shadow.allthings.core.GlobalUiStateHub.current.phase.name }.getOrDefault("READY")
        )
    }

    /** 金丝雀：真实高危句必须命中；经典误杀必须绿灯。 */
    private fun canaryFunds(): Boolean =
        HighRiskPolicy.requiresConfirm("给张三转账100元") &&
            HighRiskPolicy.requiresConfirm("transfer 100 to Alice")

    private fun canaryNonFunds(): Boolean =
        !HighRiskPolicy.requiresConfirm("把文件转给张三") &&
            !HighRiskPolicy.requiresConfirm("查一下转账记录") &&
            !HighRiskPolicy.requiresConfirm("清空浏览器缓存")

    /** 金丝雀：公网明文必须拒绝，HTTPS 必须放行。 */
    private fun canaryEgress(): Boolean =
        !LanOnlyPolicy.isAllowed("http://8.8.8.8/health") &&
            !LanOnlyPolicy.isAllowed("http://example.com/a") &&
            LanOnlyPolicy.isAllowed("https://example.com/a")

    // ------------------------------------------------------------ 体检 + 自愈

    /** 一键全系统自我体检：采集 → 判定 → 逐项修复 → 复检 → 出报告。 */
    suspend fun run(context: Context, runtime: ShadowRuntime, heal: Boolean = true): Report = withContext(Dispatchers.IO) {
        val before = evaluate(collect(runtime, context))
        val applied = ArrayList<String>()
        val failed = ArrayList<String>()
        if (heal) {
            for (item in before.heals) {
                val ok = ErrorCenter.runCatching(TAG) { applyHeal(context, runtime, item.id) }.getOrDefault(false)
                if (ok) applied += item.title else failed += item.title
            }
        }
        val after = evaluate(collect(runtime, context))
        val note = if (!runtime.ready) "装配未就绪：本次仅做静态体检，未修复。" else ""
        val report = Report(System.currentTimeMillis(), before, after, applied, failed, note)
        ErrorCenter.runCatching(TAG) {
            runtime.memory.audit(
                "自我体检",
                "健康分 ${before.score}→${after.score}",
                if (applied.isEmpty()) "无需修复" else applied.joinToString("；")
            )
        }
        com.shadow.allthings.diagnostics.TraceLog.add(
            "selfcheck", "自我体检 ${after.score}/100，修复 ${applied.size} 项"
        )
        Log.i(TAG, "自我体检完成：${before.score} → ${after.score}，修复 ${applied.size} 项")
        persist(context, report)
        report
    }

    private suspend fun applyHeal(context: Context, runtime: ShadowRuntime, id: String): Boolean = when (id) {
        ACTION_REBUILD_INDEX -> ErrorCenter.runCatching(TAG) {
            runtime.knowledge.bootstrap()
            SystemMirror.clearMarker(context)
            true
        }.getOrDefault(false)

        ACTION_CLEAR_HUNG_QUEUE -> ErrorCenter.runCatching(TAG) {
            runtime.tasks.failHung()
            true
        }.getOrDefault(false)

        ACTION_ROLLBACK_WORLD -> ErrorCenter.runCatching(TAG) {
            // 先尝试回滚上一份原子快照，失败再原地剪除死路径并落盘
            if (!runtime.world.rollbackToSnapshot()) {
                runtime.world.pruneDeadPaths()
            }
            runtime.world.deadPaths() == 0
        }.getOrDefault(false)

        ACTION_QUARANTINE_SKILLS -> ErrorCenter.runCatching(TAG) {
            val broken = runtime.memory.skills().filter { card ->
                ActionCodec.decode(card.steps).isEmpty() && card.goal.isBlank()
            }
            broken.forEach { runtime.memory.deleteSkill(it.id) }
            broken.isNotEmpty()
        }.getOrDefault(false)

        ACTION_REFRESH_HUB -> ErrorCenter.runCatching(TAG) {
            com.shadow.allthings.core.GlobalUiActions.refresh(runtime)
            true
        }.getOrDefault(false)

        ACTION_RECOVER_KEYSTORE -> ErrorCenter.runCatching(TAG) {
            // 运行期再次尝试原地自愈：Keystore 失效时重建口令并重开加密库
            ShadowDb.recoverInPlace(
                context, runtime.vault,
                closeCurrent = { runCatching { runtime.db.close() } },
                onReopened = { runtime.replaceDb(it) }
            )
        }.getOrDefault(false)

        else -> false
    }

    // ------------------------------------------------------------ 充电静默定期自检

    /** 充电休眠窗口的静默自检：12 小时节流，低优先级线程池执行，绝不阻塞首帧。 */
    fun maybeRunOnChargingIdle(context: Context, runtime: ShadowRuntime) {
        if (!runtime.ready) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val last = prefs.getLong(KEY_LAST_AUDIT, 0L)
        val now = System.currentTimeMillis()
        if (now - last < IDLE_INTERVAL_MS) return
        if (!com.shadow.allthings.dream.Dreamkeeper.isCharging(context)) return
        prefs.edit().putLong(KEY_LAST_AUDIT, now).apply()
        runtime.scope.launch(HeavyWork.dispatcher) {
            ErrorCenter.runCatching(TAG) { run(context, runtime, heal = true) }
                .onFailure { Log.w(TAG, "充电静默自检失败", it) }
        }
    }

    fun lastScore(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_LAST_SCORE, -1)

    private fun persist(context: Context, report: Report) {
        ErrorCenter.runCatching(TAG) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putInt(KEY_LAST_SCORE, report.after.score)
                .putLong(KEY_LAST_AUDIT, report.at)
                .apply()
        }
    }

    fun resetForTest(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(KEY_LAST_AUDIT).remove(KEY_LAST_SCORE).apply()
    }
}
