package com.shadow.allthings

import com.shadow.allthings.swarm.DagNode
import com.shadow.allthings.swarm.NodeResult
import com.shadow.allthings.swarm.NodeState
import com.shadow.allthings.swarm.ResourceLevel
import com.shadow.allthings.swarm.ResourcePolicy
import com.shadow.allthings.swarm.SwarmDag
import com.shadow.allthings.swarm.SwarmDagRunner
import com.shadow.allthings.swarm.SubTaskKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Collections

/**
 * 蜂群 DAG：拆解、校验、断点序列化、调度与级联跳过。
 * 全部纯 JVM，不碰 Android 运行时，保证状态机行为被锁死。
 */
class SwarmDagTest {

    private val fullPolicy: () -> ResourcePolicy = {
        ResourcePolicy(ResourceLevel.FULL, 3, true, "测试环境资源充足")
    }

    @Test
    fun plan_sequentialConnectorCreatesDependency() {
        val dag = SwarmDag.plan("查排障方案然后写脚本验证")
        assertNull(dag.validate())
        assertEquals(3, dag.nodes.size)                       // t1, t2, 汇总
        assertEquals(emptySet<String>(), dag.nodes[0].deps)
        assertEquals(setOf("t1"), dag.nodes[1].deps)
        assertEquals(SwarmDag.SUMMARY_ID, dag.nodes[2].id)
        assertEquals(setOf("t1", "t2"), dag.nodes[2].deps)
    }

    @Test
    fun plan_parallelConnectorKeepsNodesIndependent() {
        val dag = SwarmDag.plan("查排障方案并且写脚本验证")
        assertNull(dag.validate())
        assertEquals(emptySet<String>(), dag.nodes[0].deps)
        assertEquals(emptySet<String>(), dag.nodes[1].deps)
        assertEquals(setOf("t1", "t2"), dag.nodes[2].deps)
    }

    @Test
    fun plan_singleClauseHasNoSummaryNode() {
        val dag = SwarmDag.plan("打开设置")
        assertEquals(1, dag.nodes.size)
        assertEquals(SubTaskKind.ACTION, dag.nodes[0].kind)
        assertNull(dag.validate())
    }

    @Test
    fun validate_detectsCycle() {
        val a = DagNode("a", "A", setOf("b"), SubTaskKind.GENERIC, "a")
        val b = DagNode("b", "B", setOf("a"), SubTaskKind.GENERIC, "b")
        val dag = SwarmDag("环", listOf(a, b))
        assertNotNull(dag.validate())
        assertTrue(dag.validate()!!.contains("循环"))
    }

    @Test
    fun validate_detectsMissingDependency() {
        val dag = SwarmDag("缺依赖", listOf(DagNode("a", "A", setOf("ghost"), SubTaskKind.GENERIC, "a")))
        assertNotNull(dag.validate())
    }

    @Test
    fun checkpoint_roundTripKeepsDoneAndResetsRunning() {
        val dag = SwarmDag.plan("打开设置然后输入你好")
        dag.nodes[0].state = NodeState.DONE
        dag.nodes[0].output = "第一行\n第二行\t带制表符"
        dag.nodes[1].state = NodeState.RUNNING
        dag.nodes[1].output = "跑到一半"

        val restored = SwarmDag.fromCheckpoint(SwarmDag.toCheckpoint(dag))
        assertNotNull(restored)
        val r = restored!!
        assertEquals(dag.goal, r.goal)
        assertEquals(dag.nodes.size, r.nodes.size)
        assertEquals(NodeState.DONE, r.nodes[0].state)
        assertEquals("第一行\n第二行\t带制表符", r.nodes[0].output)
        // 上次进程已经没了，RUNNING 必须复位
        assertEquals(NodeState.PENDING, r.nodes[1].state)
        assertEquals(setOf("t1"), r.nodes[1].deps)
    }

    @Test
    fun checkpoint_rejectsForeignText() {
        assertNull(SwarmDag.fromCheckpoint("hello world"))
        assertNull(SwarmDag.fromCheckpoint(""))
    }

    @Test
    fun runner_executesInDependencyOrder() = runBlocking {
        val dag = SwarmDag.plan("第一步然后第二步然后第三步")
        val order = Collections.synchronizedList(mutableListOf<String>())
        val tmp = File.createTempFile("swarm", ".dag").apply { deleteOnExit() }

        val result = SwarmDagRunner(fullPolicy).run(dag, tmp) { node ->
            order.add(node.id)
            NodeResult(true, "ok-${node.id}")
        }

        assertEquals(listOf("t1", "t2", "t3"), order)
        assertEquals(4, result.nodes.size)
        assertTrue(result.ok)
        assertEquals(NodeState.DONE, dag.node("t2")!!.state)
        assertEquals("完成 3/3 个分身", dag.node(SwarmDag.SUMMARY_ID)!!.output)
        // 断点落盘：文件里能看到最终状态
        assertTrue(tmp.readText().contains("DONE"))
    }

    @Test
    fun runner_cascadesSkipWhenUpstreamFails() = runBlocking {
        val dag = SwarmDag.plan("第一步然后第二步")
        val result = SwarmDagRunner(fullPolicy).run(dag, null) { node ->
            if (node.id == "t1") NodeResult(false, "上游炸了") else NodeResult(true, "不该执行")
        }

        assertEquals(NodeState.FAILED, dag.node("t1")!!.state)
        assertEquals(NodeState.SKIPPED, dag.node("t2")!!.state)
        assertEquals(NodeState.SKIPPED, dag.node(SwarmDag.SUMMARY_ID)!!.state)
        assertEquals(1, result.failedCount)
        assertEquals(2, result.skippedCount)
        assertTrue(!result.ok)
    }

    @Test
    fun runner_resumesFromCheckpointWithoutRedoingDoneNodes() = runBlocking {
        val dag = SwarmDag.plan("第一步然后第二步")
        dag.node("t1")!!.state = NodeState.DONE
        dag.node("t1")!!.output = "上次已完成"

        val calls = Collections.synchronizedList(mutableListOf<String>())
        val result = SwarmDagRunner(fullPolicy).run(dag, null) { node ->
            calls.add(node.id)
            NodeResult(true, "续跑-${node.id}")
        }

        assertEquals(listOf("t2"), calls)
        assertTrue(result.resumed)
        assertEquals(NodeState.DONE, dag.node("t1")!!.state)
        assertEquals("上次已完成", dag.node("t1")!!.output)
        assertTrue(result.ok)
    }

    @Test
    fun runner_marksIllegalGraphSkipped() = runBlocking {
        val a = DagNode("a", "A", setOf("b"), SubTaskKind.GENERIC, "a")
        val b = DagNode("b", "B", setOf("a"), SubTaskKind.GENERIC, "b")
        val dag = SwarmDag("环", listOf(a, b))
        val result = SwarmDagRunner(fullPolicy).run(dag, null) { NodeResult(true, "不该跑") }

        assertEquals(0, result.doneCount)
        assertEquals(2, result.skippedCount)
        assertTrue(dag.nodes.all { it.output.contains("图非法") })
    }
}
