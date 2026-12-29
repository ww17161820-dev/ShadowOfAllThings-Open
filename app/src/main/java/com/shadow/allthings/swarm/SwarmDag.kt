package com.shadow.allthings.swarm

/** 节点状态机：PENDING → RUNNING → DONE/FAILED；上游失败则级联 SKIPPED。 */
enum class NodeState { PENDING, RUNNING, DONE, FAILED, SKIPPED }

data class DagNode(
    val id: String,
    val title: String,
    val deps: Set<String>,
    val kind: SubTaskKind,
    val payload: String,
    var state: NodeState = NodeState.PENDING,
    var output: String = "",
    var updatedAt: Long = 0L
)

data class DagResult(
    val goal: String,
    val nodes: List<DagNode>,
    val elapsedMs: Long,
    val policy: ResourcePolicy,
    val resumed: Boolean
) {
    val doneCount: Int get() = nodes.count { it.state == NodeState.DONE }
    val failedCount: Int get() = nodes.count { it.state == NodeState.FAILED }
    val skippedCount: Int get() = nodes.count { it.state == NodeState.SKIPPED }
    val ok: Boolean get() = failedCount == 0 && skippedCount == 0 && doneCount == nodes.size

    fun lines(): List<String> = nodes.map { n ->
        val mark = when (n.state) {
            NodeState.DONE -> "✅"
            NodeState.FAILED -> "❌"
            NodeState.SKIPPED -> "⏭"
            NodeState.RUNNING -> "▶"
            NodeState.PENDING -> "·"
        }
        "$mark ${n.title}" + if (n.output.isBlank()) "" else "：${n.output.replace("\n", " ").take(150)}"
    }
}

/**
 * 蜂群 DAG：把复合目标拆成带依赖的有向无环图，而不是"一堆任务同时开跑"。
 *
 * 拆法（纯规则，零模型）：
 * · 「然后 / 接着 / 随后 / 之后」串联 → 后一段依赖前一段
 * · 「同时 / 并且 / 以及 / ，」并列 → 互不依赖，可并行
 * · 两段以上自动追加「汇总」节点，依赖全部前驱（真扇入）
 *
 * 断点：整张图连同每个节点的状态、输出可以序列化成纯文本（不依赖 JSON 库），
 * 进程被杀/手机关机后，读回来把 RUNNING 复位成 PENDING 即可续跑。
 */
class SwarmDag(val goal: String, val nodes: List<DagNode>) {

    fun node(id: String): DagNode? = nodes.firstOrNull { it.id == id }

    /** 返回 null 表示图合法；否则返回人话错误。 */
    fun validate(): String? {
        if (nodes.isEmpty()) return "空图"
        val ids = nodes.map { it.id }
        if (ids.toSet().size != ids.size) return "节点 id 重复"
        val known = ids.toSet()
        nodes.forEach { n ->
            val missing = n.deps - known
            if (missing.isNotEmpty()) return "节点 ${n.id} 依赖不存在的 ${missing.joinToString()}"
            if (n.id in n.deps) return "节点 ${n.id} 依赖自己"
        }
        // 三色 DFS 找环
        val color = HashMap<String, Int>()   // 0 未访问 1 访问中 2 完成
        val byId = nodes.associateBy { it.id }
        fun dfs(id: String): String? {
            when (color[id]) {
                1 -> return "存在循环依赖，卡在 $id"
                2 -> return null
            }
            color[id] = 1
            byId[id]?.deps?.forEach { d -> dfs(d)?.let { return it } }
            color[id] = 2
            return null
        }
        nodes.forEach { dfs(it.id)?.let { msg -> return msg } }
        return null
    }

    companion object {
        const val SUMMARY_ID = "summary"
        private const val MAGIC = "SHADOW_SWARM1"
        private const val MAX_NODES = 6
        private val SEQUENTIAL = setOf("然后", "接着", "随后", "之后")
        private val SPLIT = Regex("(然后|接着|随后|之后|同时|并且|以及|，|,|；|;)")

        fun plan(goal: String, planner: TaskPlanner = TaskPlanner()): SwarmDag {
            val cleaned = goal
                .removePrefix("拆解任务：").removePrefix("拆解任务:")
                .removePrefix("分几个分身：").removePrefix("蜂群：").removePrefix("蜂群:")
                .trim()
            val nodes = mutableListOf<DagNode>()
            var separator = ""

            // 注意：Kotlin 的 Regex.split 不会把捕获组吐出来，所以自己按分隔符游标切
            fun accept(raw: String) {
                val clause = raw.trim().trim('。', '！', '!', '？', '?', ' ')
                if (clause.length >= 2 && nodes.size < MAX_NODES && nodes.none { it.payload == clause }) {
                    val deps = if (separator in SEQUENTIAL && nodes.isNotEmpty()) setOf(nodes.last().id) else emptySet()
                    nodes += DagNode(
                        id = "t${nodes.size + 1}",
                        title = clause.take(40),
                        deps = deps,
                        kind = planner.classify(clause),
                        payload = clause
                    )
                }
                separator = ""
            }

            var cursor = 0
            SPLIT.findAll(cleaned).forEach { m ->
                accept(cleaned.substring(cursor, m.range.first))
                separator = m.value
                cursor = m.range.last + 1
            }
            accept(cleaned.substring(cursor))
            if (nodes.isEmpty()) {
                val single = cleaned.ifBlank { goal.trim() }
                nodes += DagNode("t1", single.take(40), emptySet(), planner.classify(single), single)
            }
            if (nodes.size >= 2) {
                nodes += DagNode(
                    id = SUMMARY_ID,
                    title = "汇总",
                    deps = nodes.map { it.id }.toSet(),
                    kind = SubTaskKind.GENERIC,
                    payload = cleaned
                )
            }
            return SwarmDag(cleaned, nodes)
        }

        // ------------------------------------------------------ 断点序列化

        private fun esc(s: String): String = s
            .replace("\\", "\\\\")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
            .replace("\t", "\\t")

        private fun unesc(s: String): String {
            val sb = StringBuilder(s.length)
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (c == '\\' && i + 1 < s.length) {
                    when (s[i + 1]) {
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        '\\' -> sb.append('\\')
                        else -> sb.append(s[i + 1])
                    }
                    i += 2
                } else {
                    sb.append(c)
                    i++
                }
            }
            return sb.toString()
        }

        fun toCheckpoint(dag: SwarmDag): String = buildString {
            append(MAGIC).append('\n')
            append("goal\t").append(esc(dag.goal)).append('\n')
            dag.nodes.forEach { n ->
                append("n\t")
                    .append(n.id).append('\t')
                    .append(esc(n.title)).append('\t')
                    .append(n.kind.name).append('\t')
                    .append(n.state.name).append('\t')
                    .append(n.deps.joinToString(",")).append('\t')
                    .append(esc(n.payload)).append('\t')
                    .append(esc(n.output.take(400))).append('\t')
                    .append(n.updatedAt).append('\n')
            }
        }

        /** 读回断点：RUNNING 一律复位成 PENDING（上次进程已经没了），DONE 保留输出。 */
        fun fromCheckpoint(text: String): SwarmDag? {
            val lines = text.split('\n')
            if (lines.isEmpty() || lines[0].trim() != MAGIC) return null
            var goal = ""
            val nodes = mutableListOf<DagNode>()
            lines.drop(1).forEach { line ->
                if (line.isBlank()) return@forEach
                val f = line.split('\t')
                if (f[0] == "goal" && f.size >= 2) {
                    goal = unesc(f[1])
                } else if (f[0] == "n" && f.size >= 9) {
                    val state = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SwarmDag") { NodeState.valueOf(f[4]) }.getOrDefault(NodeState.PENDING)
                    val deps = f[5].split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
                    nodes += DagNode(
                        id = f[1],
                        title = unesc(f[2]),
                        deps = deps,
                        kind = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SwarmDag") { SubTaskKind.valueOf(f[3]) }.getOrDefault(SubTaskKind.GENERIC),
                        payload = unesc(f[6]),
                        state = if (state == NodeState.RUNNING) NodeState.PENDING else state,
                        output = unesc(f[7]),
                        updatedAt = f[8].toLongOrNull() ?: 0L
                    )
                }
            }
            if (nodes.isEmpty()) return null
            return SwarmDag(goal, nodes)
        }
    }
}
