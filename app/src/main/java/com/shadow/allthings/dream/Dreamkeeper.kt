package com.shadow.allthings.dream

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.shadow.allthings.automation.ActionCodec
import com.shadow.allthings.core.ShadowRuntime
import com.shadow.allthings.core.HeavyWork
import com.shadow.allthings.core.ShadowApp
import com.shadow.allthings.core.runtimeFrom
import com.shadow.allthings.data.ActionStep
import com.shadow.allthings.data.ActionType
import com.shadow.allthings.data.MistakeEntry
import kotlinx.coroutines.launch

/**
 * 夜间梦境反思：充电静置时复盘白天的错题本，把高频失败"反哺"回技能卡。
 *
 * 不做凭空造卡：只给已存在的技能卡打补丁（前置等待 / 前置读屏校验），
 * 无法定位到具体卡的失败只写进复盘报告，不污染技能库。
 */
object Dreamkeeper {

    private const val TAG = "Dreamkeeper"
    private const val REQUEST_CODE = 6201

    data class Lesson(
        val goal: String,
        val hits: Int,
        val reason: String,
        val patch: String,
        val advice: String
    )

    /** 纯逻辑：把错题本按目标聚合成可执行的修补建议，便于单测。 */
    fun analyze(mistakes: List<MistakeEntry>): List<Lesson> =
        mistakes.groupBy { it.goal.ifBlank { "未命名目标" } }
            .map { (goal, list) ->
                val reason = list.maxByOrNull { it.createdAt }?.reason ?: ""
                val (patch, advice) = when {
                    reason.contains("超时") || reason.contains("未出现") || reason.contains("等待") ->
                        "wait" to "在动作链最前面插入 600ms 等待，给画面加载留时间"
                    reason.contains("找不到") || reason.contains("未命中") ||
                        reason.contains("点不中") || reason.contains("没有节点") ->
                        "vision" to "在动作链最前面插入读屏校验，先确认画面再动手"
                    reason.contains("无障碍") || reason.contains("授权") ->
                        "permission" to "属于权限问题，不改卡：需要先开启无障碍/截图授权"
                    else -> "review" to "原因不明确，保留在错题本里继续观察"
                }
                Lesson(goal, list.sumOf { it.hits.coerceAtLeast(1) }, reason, patch, advice)
            }
            .sortedByDescending { it.hits }
            .take(5)

    fun isCharging(context: Context): Boolean {
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val status = battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        return status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
    }

    /**
     * 真跑一遍复盘。[force] 为 true 时忽略充电条件（用户在设置里手动点"立即复盘"）。
     * 返回人类可读的复盘报告。
     */
    fun run(context: Context, runtime: ShadowRuntime, force: Boolean = false): String {
        if (!force && !isCharging(context)) return "未在充电，按休眠铁律跳过本次梦境复盘。"
        if (!runtime.ready) return "装配未就绪，无法复盘。"
        // 2.0.4：充电静默窗口内顺带跑一次全系统自我体检与免疫自愈（12 小时节流，低优先级）
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("Dreamkeeper") {
            com.shadow.allthings.diagnostics.SelfAuditAndHealEngine.maybeRunOnChargingIdle(context, runtime)
        }.onFailure { Log.w(TAG, "自我体检调度失败", it) }
        val lessons = analyze(runtime.memory.mistakes())
        if (lessons.isEmpty() && !com.shadow.allthings.core.CapabilityGuard.isOn("skill_tournament")) {
            return "错题本是空的，今晚没有需要反思的失败。"
        }

        var patched = 0
        val lines = ArrayList<String>()
        // 战绩优胜劣汰：低胜率且失败样本足够的技能卡，夜间复盘时真实淘汰
        if (com.shadow.allthings.core.CapabilityGuard.isOn("skill_tournament")) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("Dreamkeeper") {
                val tournament = runtime.tournament
                val weak = tournament.weak(threshold = 0.25, minUses = 5)
                var pruned = 0
                val cards = runtime.memory.skills()
                weak.forEach { stat ->
                    val card = cards.firstOrNull { it.id == stat.id || it.name == stat.name }
                    if (card != null && card.failCount >= 5 && card.reliability < 20) {
                        runtime.db.exec("DELETE FROM skills WHERE id=?", arrayOf(card.id))
                        pruned++
                    }
                }
                lines.add("· 战绩复盘：${tournament.reviewSummary()}" + if (pruned > 0) "；已淘汰 $pruned 张" else "")
                // SkillForge 夜间回放锦标赛：候选技能必须「回放可验证 + 步骤不膨胀」才准入库
                val forged = com.shadow.allthings.data.SkillForge.forgeAll(
                    runtime.dex.search("", limit = 200), limit = 60
                )
                val survivors = com.shadow.allthings.data.SkillForge.tournament(forged) { candidate ->
                    candidate.steps.isNotEmpty() &&
                        candidate.steps.size <= 6 &&
                        com.shadow.allthings.skill.SkillBinder.unresolved(candidate.steps).isEmpty()
                }
                var promoted = 0
                survivors.forEach { candidate ->
                    val exists = runtime.memory.skills().any { it.name == candidate.name }
                    if (!exists) {
                        runtime.memory.saveSkill(
                            name = candidate.name,
                            goal = candidate.goal,
                            keywords = candidate.keywords,
                            steps = ActionCodec.encode(candidate.steps),
                            successCount = 0,
                            failCount = 0,
                            avgMs = 0
                        )
                        promoted++
                    }
                }
                lines.add("· 回放锦标赛：${forged.size} 张候选，${survivors.size} 张晋级，新入库 $promoted 张")
            }.onFailure { Log.w(TAG, "战绩复盘失败", it) }
        }
        lessons.forEach { lesson ->
            lines.add("· ${lesson.goal}（失败 ${lesson.hits} 次）：${lesson.advice}")
            if (lesson.patch == "wait" || lesson.patch == "vision") {
                val cards = runtime.memory.skills().filter {
                    it.goal == lesson.goal || it.name.contains(lesson.goal) || lesson.goal.contains(it.name)
                }
                cards.forEach { card ->
                    val steps = ActionCodec.decode(card.steps).toMutableList()
                    val changed = when (lesson.patch) {
                        "wait" -> if (steps.firstOrNull()?.type != ActionType.WAIT) {
                            steps.add(0, ActionStep(ActionType.WAIT, durationMs = 600)); true
                        } else false
                        else -> if (steps.none { it.type == ActionType.VISION_READ }) {
                            steps.add(0, ActionStep(ActionType.VISION_READ)); true
                        } else false
                    }
                    if (changed) {
                        runtime.db.exec(
                            "UPDATE skills SET steps=? WHERE id=?",
                            arrayOf(ActionCodec.encode(steps), card.id)
                        )
                        patched++
                    }
                }
            }
        }
        val report = "梦境复盘：${lessons.size} 类高频失败，修补 $patched 张技能卡。\n" + lines.joinToString("\n")
        if (lessons.isEmpty() && lines.isEmpty()) return "错题本是空的，今晚没有需要反思的失败。"
        notifyReport(context, patched, lessons.size)
        Log.i(TAG, report)
        return report
    }

    private fun notifyReport(context: Context, patched: Int, lessons: Int) {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("Dreamkeeper") {
            val notification = NotificationCompat.Builder(context, ShadowApp.CHANNEL_ALERTS)
                .setSmallIcon(android.R.drawable.ic_popup_sync)
                .setContentTitle("梦境反思完成")
                .setContentText("复盘 $lessons 类失败，修补 $patched 张技能卡")
                .setAutoCancel(true)
                .build()
            NotificationManagerCompat.from(context).notify(6201, notification)
        }.onFailure { Log.w(TAG, "复盘通知失败（可能未授予通知权限）", it) }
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
        val next = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, 3)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
            if (timeInMillis <= System.currentTimeMillis()) add(java.util.Calendar.DAY_OF_YEAR, 1)
        }.timeInMillis
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("Dreamkeeper") {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || manager.canScheduleExactAlarms()) {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, intent)
            } else {
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, intent)
            }
        }.onFailure { Log.w(TAG, "梦境排程失败", it) }
    }

    class Receiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val pending = goAsync()
            val runtime = runtimeFrom(context)
            runtime.scope.launch(HeavyWork.dispatcher) {
                try {
                    if (runtime.ensureInit(context)) run(context, runtime, force = false)
                } finally {
                    schedule(context, runtime.settings.dreamEnabled)
                    pending.finish()
                }
            }
        }
    }
}
