package com.shadow.allthings.knowledge

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.shadow.allthings.core.ShadowRuntime
import com.shadow.allthings.core.HeavyWork
import com.shadow.allthings.core.ShadowApp
import com.shadow.allthings.core.runtimeFrom
import com.shadow.allthings.data.KnowledgeLibrary
import com.shadow.allthings.data.KnowledgeStage
import com.shadow.allthings.data.OecdTaxonomy
import com.shadow.allthings.dream.Dreamkeeper
import kotlinx.coroutines.launch

/**
 * 定时自动蒸馏：夜间充电静置时，按七大知识库 × 四阶轮转跑一轮真实蒸馏闭环。
 *
 * 铁律：
 *  1. 只发公开主题关键词（走 [PublicTopicGuard]），不外传任何本地路径 / 源码 / 沙盘数据；
 *  2. 采集为 0（网络不可达 / 来源失效）就**暂停**自动任务并审计上报，绝不用旧数据假装成功；
 *  3. 每一轮的规划、采集、复核、入库都写进 audit 表，可回查。
 */
object AutoDistiller {

    private const val TAG = "AutoDistiller"
    private const val REQUEST_CODE = 6301

    /** 联网空闲自动追新节流：同一设备每 30 分钟最多追一轮。 */
    const val AUTO_TRACK_INTERVAL_MS = 30 * 60 * 1000L

    /**
     * 联网空闲自动追新：网络哨兵检测到在线、且设备不处于高负载时，
     * 按 OECD 七大知识库 × 四阶轮询追一轮最新结果。
     *
     * 发现新条目后的处理完全复用 [KnowledgeDistiller]：
     * 信息蒸馏去重 → 无头仿真预检 → ShadowLab 真机复核（医疗/法律同步权威溯源）→ 增量入库 + 刷新 FTS5。
     * 返回 null 表示本轮条件不满足（未在线 / 高负载 / 未到节流窗口 / 用户关闭自动蒸馏）。
     */
    fun maybeRunOnNetwork(context: Context, runtime: ShadowRuntime, now: Long = System.currentTimeMillis()): String? {
        if (!runtime.ready) return null
        val settings = runtime.settings
        if (!settings.distillAutoEnabled) return null
        if (now - settings.lastAutoDistillAt < AUTO_TRACK_INTERVAL_MS) return null
        val online = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AutoDistiller") { runtime.network.isOnline() }.getOrDefault(false)
        if (!online) return null
        val policy = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AutoDistiller") { runtime.guard.currentPolicy() }.getOrNull()
        val snapshot = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AutoDistiller") { runtime.guard.snapshot() }.getOrNull()
        if (policy == null || snapshot == null) return null
        if (!policy.allowAutomation) return null
        if (!snapshot.charging && snapshot.batteryPercent <= 20) return null
        if (snapshot.thermalStatus >= 3) return null

        settings.lastAutoDistillAt = now
        runtime.memory.audit(
            "auto-track", "联网空闲自动追新",
            "七库轮询下一轮（${policy.note}）；网络=${runtime.network.state.value.label}"
        )
        // force=true：联网空闲即追新，不再要求充电（充电铁律只约束夜间定时蒸馏）
        return run(context, runtime, force = true)
    }

    /** 按轮转序号为某个库规划主题；纯函数，便于单测锁定。 */
    fun planFor(library: KnowledgeLibrary, stage: KnowledgeStage, turn: Int): DistillPlan {
        val pool = OecdTaxonomy.subTags(library).ifEmpty { listOf(library.label) }
        val start = ((turn % pool.size) + pool.size) % pool.size
        val rotated = pool.drop(start) + pool.take(start)
        return DistillPlan(
            library = library,
            stage = stage,
            subTags = rotated.take(2),
            topics = rotated.distinct().take(3)
        )
    }

    /**
     * 真跑一轮。[force] 为 true 时忽略充电条件（用户在设置里手动点「立即蒸馏」）。
     * 返回人类可读结果；失败会明确写出原因，不返回"成功"字样。
     */
    fun run(context: Context, runtime: ShadowRuntime, force: Boolean = false): String {
        if (!force && !Dreamkeeper.isCharging(context)) return "未在充电，按休眠铁律跳过本次自动蒸馏。"
        if (!runtime.ready) return "装配未就绪，无法自动蒸馏。"

        val libraries = KnowledgeLibrary.entries
        val rotation = runtime.settings.distillRotation
        val library = libraries[((rotation % libraries.size) + libraries.size) % libraries.size]
        val stage = KnowledgeStage.of(rotation % 4 + 1)
        val plan = planFor(library, stage, rotation)

        val outcome = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AutoDistiller") {
            KnowledgeDistiller(
                collector = WikipediaCollector(),
                verifier = ShadowLabVerifier(),
                sink = KnowledgeSink(runtime.knowledge) { action, detail ->
                    runtime.memory.audit("auto-distill", action, detail)
                }
            ).run(plan)
        }
        val failure = outcome.exceptionOrNull()
        if (failure != null) {
            val message = "自动蒸馏异常：${failure.message ?: failure.javaClass.simpleName}" +
                "（已留审计，未写入任何条目）"
            runtime.memory.audit(
                "自动蒸馏异常",
                "${library.label} · ${stage.label} → ${failure.javaClass.simpleName}: ${failure.message}"
            )
            notify(context, "自动蒸馏失败", message)
            return message
        }
        val report = outcome.getOrThrow()

        runtime.settings.distillRotation = (rotation + 1) % (libraries.size * 4)

        val detail = "自动蒸馏（${library.label} · ${stage.label}）：${report.summary}"
        if (report.collected == 0) {
            // 采集为 0 说明网络或来源不可达：暂停自动任务，不遮盖失败
            runtime.settings.distillAutoEnabled = false
            runtime.memory.audit("自动蒸馏暂停", "${library.label} 本轮采集为 0，已自动暂停后续自动蒸馏")
            notify(context, "自动蒸馏已暂停", "${library.label} 本轮采集为 0，请检查网络后手动恢复")
            Log.w(TAG, detail)
            return "自动蒸馏已暂停：${library.label} 本轮采集为 0（网络或来源不可达），任务已停止并留痕。"
        }
        runtime.memory.audit("自动蒸馏", detail)
        notify(context, "自动蒸馏完成", detail)
        Log.i(TAG, detail)
        return detail
    }

    private fun notify(context: Context, title: String, text: String) {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AutoDistiller") {
            val notification = NotificationCompat.Builder(context, ShadowApp.CHANNEL_ALERTS)
                .setSmallIcon(android.R.drawable.ic_popup_sync)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .build()
            NotificationManagerCompat.from(context).notify(6301, notification)
        }.onFailure { Log.w(TAG, "自动蒸馏通知失败（可能未授予通知权限）", it) }
    }

    // ------------------------------------------------------------ 夜间排程

    fun schedule(context: Context, enabled: Boolean) {
        val manager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = PendingIntent.getBroadcast(
            context, REQUEST_CODE, Intent(context, Receiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        if (!enabled) {
            manager.cancel(intent)
            return
        }
        // 03:40 启动，错开 03:00 的错题复盘，避免两路同时抢网与写库
        val next = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, 3)
            set(java.util.Calendar.MINUTE, 40)
            set(java.util.Calendar.SECOND, 0)
            if (timeInMillis <= System.currentTimeMillis()) add(java.util.Calendar.DAY_OF_YEAR, 1)
        }.timeInMillis
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AutoDistiller") {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || manager.canScheduleExactAlarms()) {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, intent)
            } else {
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, intent)
            }
        }.onFailure { Log.w(TAG, "自动蒸馏排程失败", it) }
    }

    class Receiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val pending = goAsync()
            val runtime = runtimeFrom(context)
            runtime.scope.launch(HeavyWork.dispatcher) {
                try {
                    if (runtime.ensureInit(context)) run(context, runtime, force = false)
                } finally {
                    schedule(context, runtime.settings.distillAutoEnabled)
                    pending.finish()
                }
            }
        }
    }
}
