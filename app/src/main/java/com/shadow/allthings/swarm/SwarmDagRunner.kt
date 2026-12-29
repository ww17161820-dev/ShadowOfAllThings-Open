package com.shadow.allthings.swarm

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

data class NodeResult(val ok: Boolean, val text: String)

/**
 * DAG 执行器：按依赖调度，无依赖的节点并行，有依赖的等上游 DONE。
 *
 * 与"一股脑并行"的区别：
 * · 上游失败 → 下游级联 SKIPPED，不会拿着错误输入继续跑出假结果
 * · 每完成一批就把整张图落盘（checkpoint），进程被杀也能续跑
 * · 汇总节点由执行器自己算，不交给上层，避免"汇总了个寂寞"
 */
class SwarmDagRunner(private val policyProvider: () -> ResourcePolicy) {

    suspend fun run(
        dag: SwarmDag,
        checkpoint: File? = null,
        handler: suspend (DagNode) -> NodeResult
    ): DagResult = coroutineScope {
        val started = System.currentTimeMillis()
        val policy = policyProvider()
        val resumed = dag.nodes.any { it.state == NodeState.DONE }
        val semaphore = Semaphore(policy.maxParallel.coerceAtLeast(1))
        val byId = dag.nodes.associateBy { it.id }

        val invalid = dag.validate()
        if (invalid != null) {
            dag.nodes.forEach {
                it.state = NodeState.SKIPPED
                it.output = it.output.ifBlank { "图非法：$invalid" }
            }
            return@coroutineScope DagResult(dag.goal, dag.nodes, 0L, policy, resumed)
        }
        val journalRun = com.shadow.allthings.omni.DurableRunJournal.start(
            goal = dag.goal.ifBlank { "DAG 任务" },
            source = "swarm-dag",
            now = started
        )
        var journalIndex = 0

        fun cascadeSkip() {
            var changed = true
            while (changed) {
                changed = false
                dag.nodes.filter { it.state == NodeState.PENDING }.forEach { n ->
                    val broken = n.deps.firstOrNull { d ->
                        byId[d]?.state == NodeState.FAILED || byId[d]?.state == NodeState.SKIPPED
                    }
                    if (broken != null) {
                        n.state = NodeState.SKIPPED
                        n.output = "上游 $broken 未成功，跳过"
                        n.updatedAt = System.currentTimeMillis()
                        changed = true
                    }
                }
            }
        }

        while (true) {
            cascadeSkip()
            val ready = dag.nodes.filter { n ->
                n.state == NodeState.PENDING && n.deps.all { d -> byId[d]?.state == NodeState.DONE }
            }
            if (ready.isEmpty()) break
            ready.forEach {
                it.state = NodeState.RUNNING
                it.updatedAt = System.currentTimeMillis()
            }
            save(checkpoint, dag)

            val batch = ready.map { node ->
                node to async(Dispatchers.Default) {
                    semaphore.withPermit {
                        if (node.id == SwarmDag.SUMMARY_ID) {
                            val deps = node.deps.mapNotNull { byId[it] }
                            val done = deps.count { it.state == NodeState.DONE }
                            NodeResult(true, "完成 $done/${deps.size} 个分身")
                        } else {
                            withTimeoutOrNull(NODE_TIMEOUT_MS) {
                                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SwarmDagRunner") { handler(node) }.getOrElse {
                                    NodeResult(false, "分身出错：${it.message ?: it.javaClass.simpleName}")
                                }
                            } ?: NodeResult(false, "超时（${NODE_TIMEOUT_MS / 1000}s）")
                        }
                    }
                }
            }
            batch.forEach { (node, job) ->
                val r = job.await()
                node.output = r.text
                node.state = if (r.ok) NodeState.DONE else NodeState.FAILED
                node.updatedAt = System.currentTimeMillis()
                com.shadow.allthings.omni.DurableRunJournal.recordStep(
                    journalRun.runId,
                    com.shadow.allthings.omni.JournalStep(
                        index = journalIndex++,
                        nodeId = node.id,
                        title = node.title,
                        status = if (r.ok) com.shadow.allthings.omni.JournalStepStatus.DONE
                        else com.shadow.allthings.omni.JournalStepStatus.FAILED,
                        attempt = 1,
                        observation = r.text,
                        verification = if (r.ok) com.shadow.allthings.omni.VerificationOutcome.PARTIAL
                        else com.shadow.allthings.omni.VerificationOutcome.FAILED,
                        accepted = false,
                        error = if (r.ok) "" else r.text,
                        startedAt = started,
                        endedAt = System.currentTimeMillis()
                    )
                )
            }
            save(checkpoint, dag)
        }

        // 剩下的只可能是非法图/环，按"没跑到"如实记账，不假装成功
        dag.nodes.filter { it.state == NodeState.PENDING || it.state == NodeState.RUNNING }.forEach {
            it.state = NodeState.SKIPPED
            it.output = it.output.ifBlank { "未能调度（依赖未满足）" }
            it.updatedAt = System.currentTimeMillis()
        }
        save(checkpoint, dag)

        val result = DagResult(dag.goal, dag.nodes, System.currentTimeMillis() - started, policy, resumed)
        com.shadow.allthings.omni.DurableRunJournal.updateStatus(
            runId = journalRun.runId,
            status = if (result.ok) com.shadow.allthings.omni.JournalRunStatus.COMPLETED
            else com.shadow.allthings.omni.JournalRunStatus.FAILED,
            accepted = false,
            acceptanceSummary = "",
            error = if (result.ok) "" else "DAG 有 ${result.failedCount} 个失败节点",
            now = System.currentTimeMillis()
        )
        result
    }

    private fun save(checkpoint: File?, dag: SwarmDag) {
        if (checkpoint == null) return
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SwarmDagRunner") {
            checkpoint.parentFile?.mkdirs()
            val tmp = File(checkpoint.parentFile, checkpoint.name + ".tmp")
            tmp.writeText(SwarmDag.toCheckpoint(dag))
            if (!tmp.renameTo(checkpoint)) {
                checkpoint.writeText(tmp.readText())
                tmp.delete()
            }
        }
    }

    companion object {
        private const val NODE_TIMEOUT_MS = 120_000L
    }
}
