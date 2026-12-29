package com.shadow.allthings.memory

import android.content.ContentValues
import com.shadow.allthings.core.CapabilityGuard
import com.shadow.allthings.data.ShadowDb

data class MemoryNode(
    val id: String,
    val app: String,
    val kind: String,
    val label: String,
    val at: Long = System.currentTimeMillis()
)

data class MemoryEdge(val from: String, val to: String, val relation: String, val weight: Float = 1f)

/**
 * 跨应用记忆图谱：把不同 App 中的实体、事件、联系人、订单等连成可检索的图。
 * 传入 ShadowDb 时写入 SQLCipher 加密库并可在重启后恢复；无数据库时退化为内存图（单测）。
 */
class CrossAppMemoryGraph(private val db: ShadowDb? = null) {

    private val nodes = LinkedHashMap<String, MemoryNode>()
    private val edges = ArrayList<MemoryEdge>()

    init { load() }

    private fun load() {
        val store = db ?: return
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CrossAppMemoryGraph") {
            store.rows("SELECT id, app, kind, label, at FROM cross_app_nodes").forEach { r ->
                val n = MemoryNode(r.str("id"), r.str("app"), r.str("kind"), r.str("label"), r.long("at"))
                if (n.id.isNotBlank()) nodes[n.id] = n
            }
            store.rows("SELECT from_id, to_id, relation, weight FROM cross_app_edges").forEach { r ->
                edges.add(MemoryEdge(r.str("from_id"), r.str("to_id"), r.str("relation"), r.double("weight", 1.0).toFloat()))
            }
        }
    }

    fun addNode(id: String, app: String, kind: String, label: String): MemoryNode =
        addNodeInternal(id, app, kind, label, persist = true)

    private fun addNodeInternal(id: String, app: String, kind: String, label: String, persist: Boolean): MemoryNode {
        val node = nodes.getOrPut(id) { MemoryNode(id, app, kind, label) }
        if (!persist) return node
        db?.let { store ->
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CrossAppMemoryGraph") {
                store.insert("cross_app_nodes", ContentValues().apply {
                    put("id", node.id); put("app", node.app); put("kind", node.kind)
                    put("label", node.label); put("at", node.at)
                })
            }
        }
        return node
    }

    fun link(from: String, to: String, relation: String, weight: Float = 1f): Boolean {
        if (!nodes.containsKey(from) || !nodes.containsKey(to)) return false
        if (from == to) return false
        if (edges.none { it.from == from && it.to == to && it.relation == relation }) {
            edges.add(MemoryEdge(from, to, relation, weight))
            db?.let { store ->
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CrossAppMemoryGraph") {
                    store.insert("cross_app_edges", ContentValues().apply {
                        put("from_id", from); put("to_id", to); put("relation", relation); put("weight", weight)
                    })
                }
            }
        }
        return true
    }

    fun node(id: String): MemoryNode? = nodes[id]

    fun nodesOfApp(app: String): List<MemoryNode> = nodes.values.filter { it.app == app }

    fun search(query: String): List<MemoryNode> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        return nodes.values.filter {
            it.label.lowercase().contains(q) || it.kind.lowercase().contains(q) || it.app.lowercase().contains(q)
        }
    }

    fun removeNode(id: String): Boolean {
        val existed = nodes.remove(id) != null
        edges.removeAll { it.from == id || it.to == id }
        db?.let { store ->
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CrossAppMemoryGraph") {
                store.exec("DELETE FROM cross_app_edges WHERE from_id=? OR to_id=?", arrayOf<Any?>(id, id))
                store.exec("DELETE FROM cross_app_nodes WHERE id=?", arrayOf<Any?>(id))
            }
        }
        return existed
    }

    /** 统一遗忘传播：按标签/类型/应用名匹配节点并连同关联边一起移除。 */
    fun forgetMatching(query: String): Int {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return 0
        val hits = nodes.values.filter {
            it.label.lowercase().contains(q) || it.kind.lowercase().contains(q) || it.app.lowercase().contains(q)
        }.map { it.id }
        return hits.count { removeNode(it) }
    }

    fun related(entityId: String): List<Pair<MemoryNode, String>> {
        val out = ArrayList<Pair<MemoryNode, String>>()
        edges.filter { it.from == entityId }.forEach { e ->
            nodes[e.to]?.let { out.add(it to "→${e.relation}") }
        }
        edges.filter { it.to == entityId }.forEach { e ->
            nodes[e.from]?.let { out.add(it to "←${e.relation}") }
        }
        return out
    }

    fun path(from: String, to: String): List<String> {
        if (from == to) return listOf(from)
        val queue = ArrayDeque<List<String>>()
        val seen = HashSet<String>()
        queue.add(listOf(from))
        while (queue.isNotEmpty()) {
            val p = queue.removeFirst()
            val last = p.last()
            if (last == to) return p
            if (!seen.add(last)) continue
            edges.filter { it.from == last }.forEach { e ->
                if (!seen.contains(e.to)) queue.add(p + e.to)
            }
        }
        return emptyList()
    }

    fun size(): Int = nodes.size
    fun edgeCount(): Int = edges.size

    /** 主流程写入入口：受 cross_app_memory 总开关控制。 */
    fun remember(id: String, app: String, kind: String, label: String): MemoryNode? {
        if (!CapabilityGuard.isOn("cross_app_memory")) return null
        // P1-2：验证码 / 取件码等一次性凭据只允许留在内存，绝不写入 cross_app_nodes 落盘
        if (isEphemeralSecret(kind, label)) return addNodeInternal(id, app, kind, label, persist = false)
        return addNode(id, app, kind, label)
    }

    /** 一次性凭据识别：类型名命中，或内容本身就是一个 4~8 位验证码 / 取件码。 */
    private fun isEphemeralSecret(kind: String, label: String): Boolean {
        val k = kind.lowercase()
        if (listOf("验证码", "取件码", "校验码", "提货码", "取货码", "otp", "password").any { k.contains(it) }) return true
        return label.trim().matches(Regex("(?:\\d{4,8}|[A-Za-z0-9-]{3,10})")) &&
            listOf("码", "code", "otp").any { k.contains(it) }
    }
}
