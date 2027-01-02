package com.shadow.allthings.workflow

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.shadow.allthings.core.runtimeFrom

/**
 * WorkManager 可靠调度器（2.0.1）：闹钟/广播可能被系统杀掉，WorkManager 负责补齐，
 * 失败自动重试 3 次，进程被杀后重启仍会继续跑。
 */
class AutomationWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val id = inputData.getLong(KEY_WORKFLOW_ID, -1L)
        if (id <= 0L) return Result.failure()
        val runtime = runtimeFrom(applicationContext)
        runtime.ensureInit(applicationContext)
        if (!runtime.ready) {
            return if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
        val outcome = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AutomationWorker") {
            runtime.engine.runWorkflow(id)
        }.getOrElse {
            return if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
        return when (outcome.status) {
            // 条件未满足属于「正常跳过」：直接成功，不做 3 次无效重试
            WorkflowEngine.Status.SKIPPED -> Result.success()
            WorkflowEngine.Status.OK -> Result.success()
            WorkflowEngine.Status.FAILED ->
                if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
    }

    companion object {
        const val KEY_WORKFLOW_ID = "workflow_id"
        private const val PREFIX = "shadow-workflow-"

        /** 同一工作流已有排队/运行中的任务时保持现状（KEEP），防事件风暴反复打断重跑。 */
        fun enqueue(context: Context, workflowId: Long) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AutomationWorker") {
                val request = OneTimeWorkRequestBuilder<AutomationWorker>()
                    .setInputData(workDataOf(KEY_WORKFLOW_ID to workflowId))
                    .addTag("shadow")
                    .build()
                WorkManager.getInstance(context).enqueueUniqueWork(
                    "$PREFIX$workflowId",
                    ExistingWorkPolicy.KEEP,
                    request
                )
            }
        }
    }
}

/**
 * 事件 → 工作流匹配器：通知/时间/网络/电量/App 切换统一入口。
 * 只把「触发条件真实满足」的工作流排进 WorkManager；不满足就不吵。
 */
object AutomationEventRouter {

    /** 返回本轮被事件命中的工作流 id（纯逻辑，便于单测）。 */
    fun match(
        event: com.shadow.allthings.bus.AutomationEventBus.Event,
        workflows: List<com.shadow.allthings.data.WorkflowEntry>
    ): List<Long> = workflows.filter { wf ->
        wf.enabled && com.shadow.allthings.bus.AutomationEventBus.satisfied(wf.trigger, event)
    }.map { it.id }

    fun route(context: Context, event: com.shadow.allthings.bus.AutomationEventBus.Event) {
        val runtime = runtimeFrom(context)
        if (!runtime.ready) return
        val workflows = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AutomationEventRouter") {
            runtime.workflows.all()
        }.getOrDefault(emptyList())
        val hits = match(event, workflows)
        enqueueAll(context, event, hits)
    }

    /** 定时事件专用：只有显式写了 time=HH:mm 的工作流才参与，避免普通 tick 惊动全库。 */
    fun routeTime(context: Context, event: com.shadow.allthings.bus.AutomationEventBus.Event) {
        val runtime = runtimeFrom(context)
        if (!runtime.ready) return
        val workflows = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AutomationEventRouter") {
            runtime.workflows.all()
        }.getOrDefault(emptyList())
        val hits = workflows.asSequence()
            .filter { it.enabled && it.trigger.contains("time=", ignoreCase = true) }
            .filter { com.shadow.allthings.bus.AutomationEventBus.satisfied(it.trigger, event) }
            .map { it.id }
            .toList()
        enqueueAll(context, event, hits)
    }

    private fun enqueueAll(
        context: Context,
        event: com.shadow.allthings.bus.AutomationEventBus.Event,
        hits: List<Long>
    ) {
        hits.forEach { id ->
            AutomationWorker.enqueue(context, id)
            com.shadow.allthings.runtime.AuditFlow.record(
                "automation_event",
                "事件触发工作流 #$id",
                "${event.kind.name} · ${event.detail.take(60)}"
            )
        }
    }
}
