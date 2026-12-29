package com.shadow.allthings.swarm

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

data class SwarmOutcome(
    val plan: TaskPlan,
    val outputs: List<String>,
    val policy: ResourcePolicy,
    val elapsedMs: Long
)

/**
 * 蜂群协调器：拆解 → 按资源上限并行 → 汇总。
 * 单个分身失败不影响其它分身，失败原因如实回传。
 */
class SwarmCoordinator(
    private val planner: TaskPlanner,
    private val guard: ResourceGuard
) {

    suspend fun run(
        goal: String,
        handler: suspend (SubTask) -> String
    ): SwarmOutcome = coroutineScope {
        val started = System.currentTimeMillis()
        val policy = guard.currentPolicy()
        val plan = planner.plan(goal)
        val semaphore = Semaphore(policy.maxParallel.coerceAtLeast(1))
        val results = plan.subtasks.map { subtask ->
            async(Dispatchers.Default) {
                semaphore.withPermit {
                    withTimeoutOrNull(120_000) {
                        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SwarmCoordinator") { handler(subtask) }.getOrElse {
                            "分身#${subtask.index + 1} 失败：${it.message ?: it.javaClass.simpleName}"
                        }
                    } ?: "分身#${subtask.index + 1} 超时"
                }
            }
        }.awaitAll()
        SwarmOutcome(plan, results, policy, System.currentTimeMillis() - started)
    }
}
