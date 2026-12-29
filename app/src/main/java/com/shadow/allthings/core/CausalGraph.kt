package com.shadow.allthings.core

/**
 * 因果图谱沙盘：有向无环图（DAG），支持干预模拟与反事实推演。
 */
class CausalGraph {

    private val base = LinkedHashMap<String, Double>()
    private val edges = ArrayList<Triple<String, String, Double>>()

    fun addNode(name: String, baseValue: Double = 0.0): CausalGraph {
        base.putIfAbsent(name, baseValue)
        return this
    }

    fun nodes(): Set<String> = base.keys

    fun edges(): List<Triple<String, String, Double>> = edges.toList()

    fun addEdge(from: String, to: String, weight: Double = 1.0): Boolean {
        if (from == to) return false
        addNode(from); addNode(to)
        if (hasPath(to, from)) return false
        edges.add(Triple(from, to, weight))
        return true
    }

    private fun hasPath(start: String, target: String): Boolean {
        val seen = HashSet<String>()
        val stack = ArrayDeque<String>()
        stack.add(start)
        while (stack.isNotEmpty()) {
            val cur = stack.removeLast()
            if (cur == target) return true
            if (!seen.add(cur)) continue
            edges.filter { it.first == cur }.forEach { stack.add(it.second) }
        }
        return false
    }

    fun parents(node: String): List<Pair<String, Double>> =
        edges.filter { it.second == node }.map { it.first to it.third }

    fun descendants(node: String): Set<String> {
        val out = LinkedHashSet<String>()
        val stack = ArrayDeque<String>()
        edges.filter { it.first == node }.forEach { stack.add(it.second) }
        while (stack.isNotEmpty()) {
            val cur = stack.removeLast()
            if (!out.add(cur)) continue
            edges.filter { it.first == cur }.forEach { stack.add(it.second) }
        }
        return out
    }

    /** 干预模拟：intervened 中的节点锁定为指定值，其余节点按父节点加权传播。 */
    fun simulate(intervention: Map<String, Double>, rounds: Int = 4): Map<String, Double> {
        val value = HashMap<String, Double>()
        base.forEach { (k, v) -> value[k] = intervention[k] ?: v }
        repeat(rounds.coerceIn(1, 12)) {
            val next = HashMap(value)
            for (node in base.keys) {
                if (intervention.containsKey(node)) continue
                val ps = parents(node)
                var v = base[node] ?: 0.0
                for ((p, w) in ps) v = v + (value[p] ?: 0.0) * w
                next[node] = v
            }
            value.putAll(next)
        }
        return value
    }

    /** 反事实：已知观测结果，估计若执行干预会改变多少。 */
    fun counterfactual(
        observed: Map<String, Double>,
        intervention: Map<String, Double>
    ): Map<String, Double> {
        val simulated = simulate(intervention)
        val out = LinkedHashMap<String, Double>()
        for (key in simulated.keys) {
            if (observed.containsKey(key)) {
                out[key] = simulated[key]!! - observed[key]!!
            }
        }
        return out
    }

    fun explain(target: String): String {
        val ps = parents(target)
        if (ps.isEmpty()) return "$target 为根因节点（基准值 ${base[target]}）"
        return "$target ← " + ps.joinToString(" + ") { "${it.first}×${it.second}" }
    }
}
