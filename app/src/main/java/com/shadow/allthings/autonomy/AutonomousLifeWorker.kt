package com.shadow.allthings.autonomy

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.shadow.allthings.core.runtimeFrom
import com.shadow.allthings.core.GlobalUiStateHub
import com.shadow.allthings.digital.AutonomyLevel
import com.shadow.allthings.living.WorldOrgan
import java.util.concurrent.TimeUnit

/**
 * 4.5.0 跨时段低功耗后台心跳：每 15 分钟一次，只有 L3/L4 且显式开启长期自主、未急停、未熔断时执行。
 * 任务只做本地巡检（回顾未闭环承诺、外设状态变化），全部走 AutonomyGovernor 审批与审计记录。
 */
class AutonomousLifeWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val runtime = runtimeFrom(applicationContext)
        if (!runtime.ready) return Result.success()
        val commitments = runCatching {
            runtime.autobiography.store.snapshot().commitments
                .filter { it.status == com.shadow.allthings.life.autobiography.CommitmentStatus.OPEN }
        }.getOrDefault(emptyList())
        val engine = AutonomousLoopEngine(
            bodyProvider = { GlobalUiStateHub.current.body },
            candidateProvider = {
                buildList {
                    if (commitments.isNotEmpty()) {
                        add(
                            LoopCandidate(
                                action = "review_open_commitments",
                                domain = "self",
                                risk = 0.05,
                                reversible = true,
                                whitelisted = true,
                                source = "autobiography"
                            )
                        )
                    }
                    add(
                        LoopCandidate(
                            action = "peripheral_heartbeat",
                            domain = "hardware",
                            risk = 0.05,
                            reversible = true,
                            whitelisted = true,
                            source = "body"
                        )
                    )
                }
            },
            executor = { candidate ->
                when (candidate.action) {
                    "review_open_commitments" -> {
                        val summary = "回顾未闭环承诺 ${commitments.size} 项：" +
                            commitments.take(3).joinToString("；") { it.title.take(30) }
                        runCatching {
                            runtime.living.soul.record(
                                organ = WorldOrgan.BRAIN,
                                kind = "autonomous_loop",
                                summary = summary,
                                source = "autonomy",
                                verified = true,
                                payload = mapOf("action" to candidate.action, "count" to commitments.size.toString())
                            )
                        }
                        "✅ $summary"
                    }
                    "peripheral_heartbeat" -> {
                        val peripherals = GlobalUiStateHub.current.body.peripherals
                        "✅ 外设心跳巡检：${peripherals.size} 项在线" +
                            if (peripherals.isNotEmpty()) "（${peripherals.take(3).joinToString("、")}）" else ""
                    }
                    else -> "✅ 本地低功耗巡检完成"
                }
            }
        )
        val result = engine.tick()
        lastResult = result
        return Result.success()
    }

    companion object {
        const val WORK_NAME = "shadow_autonomous_life_loop"
        @Volatile var lastResult: LoopTickResult? = null
            private set
    }
}

/** 根据全局自治状态同步 WorkManager 周期任务；急停/关闭/降级时立即取消。 */
object AutonomousLoopScheduler {
    fun sync(context: Context) {
        runCatching {
            val wm = WorkManager.getInstance(context)
            val level = AutonomyStateHolder.level
            val shouldRun = AutonomyStateHolder.longTermEnabled &&
                !AutonomyStateHolder.killSwitch &&
                !AutonomyStateHolder.circuitOpen &&
                (level == AutonomyLevel.L3 || level == AutonomyLevel.L4)
            if (shouldRun) {
                val request = PeriodicWorkRequestBuilder<AutonomousLifeWorker>(15, TimeUnit.MINUTES)
                    .setConstraints(
                        Constraints.Builder()
                            .setRequiresBatteryNotLow(true)
                            .build()
                    )
                    .build()
                wm.enqueueUniquePeriodicWork(
                    AutonomousLifeWorker.WORK_NAME,
                    ExistingPeriodicWorkPolicy.UPDATE,
                    request
                )
            } else {
                wm.cancelUniqueWork(AutonomousLifeWorker.WORK_NAME)
            }
        }
    }
}
