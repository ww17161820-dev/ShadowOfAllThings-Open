package com.shadow.allthings.world

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ShortcutManager
import android.net.Uri
import android.os.Build
import com.shadow.allthings.automation.ScreenSnapshot
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.PriorityQueue

/**
 * v2.0 全机通用世界模型：
 * - 扫描全部已安装应用的启动入口、快捷方式、可解析常见 DeepLink/Intent 入口；
 * - 动态记录 页面状态 -> 动作 -> 下一状态 的有向图；
 * - 每个动作维护成功/失败统计与价值分，供 SymbolicPlanner 做 A* 搜索与死路绕开；
 * - 持久化到应用私有 filesDir/ui_world_model.json（不依赖外网、不下载模型）。
 */
class UiWorldModel(private val persistence: File? = null) {

    data class AppEntry(
        val packageName: String,
        val label: String,
        val launcherActivity: String,
        val shortcuts: List<String> = emptyList(),
        val deepLinks: List<String> = emptyList()
    )

    data class StateNode(
        val id: String,
        val packageName: String,
        val fingerprint: String,
        val label: String
    )

    data class Transition(
        val fromId: String,
        val toId: String,
        val action: String,
        val success: Int = 0,
        val failure: Int = 0
    ) {
        val total: Int get() = success + failure
        val successRate: Double get() = if (total == 0) 0.5 else success.toDouble() / total
        /** 价值分：成功率 - 失败惩罚，死路自动变负。 */
        val value: Double get() = successRate - 0.15 * failure / maxOf(1, total)
        val cost: Double get() = 1.0 + 2.0 * failure / maxOf(1, total)
    }

    private val apps = LinkedHashMap<String, AppEntry>()
    private val nodes = LinkedHashMap<String, StateNode>()
    private val transitions = LinkedHashMap<String, Transition>()

    @Synchronized
    fun putApp(entry: AppEntry) {
        apps[entry.packageName] = entry
    }

    @Synchronized
    fun apps(): List<AppEntry> = apps.values.toList()

    fun app(packageName: String): AppEntry? = apps[packageName]

    @Synchronized
    fun ingest(snapshot: ScreenSnapshot, label: String = "") {
        if (snapshot.packageName.isBlank()) return
        val id = nodeId(snapshot.packageName, snapshot.fingerprint)
        if (!nodes.containsKey(id)) {
            nodes[id] = StateNode(id, snapshot.packageName, snapshot.fingerprint, label)
        }
        if (!apps.containsKey(snapshot.packageName)) {
            apps[snapshot.packageName] = AppEntry(snapshot.packageName, snapshot.packageName, "")
        }
    }

    @Synchronized
    fun recordTransition(
        packageName: String,
        fromFingerprint: String,
        action: String,
        toFingerprint: String,
        ok: Boolean
    ) {
        if (fromFingerprint.isBlank() || toFingerprint.isBlank()) return
        if (!apps.containsKey(packageName)) apps[packageName] = AppEntry(packageName, packageName, "")
        val from = nodeId(packageName, fromFingerprint)
        val to = nodeId(packageName, toFingerprint)
        nodes.getOrPut(from) { StateNode(from, packageName, fromFingerprint, "") }
        nodes.getOrPut(to) { StateNode(to, packageName, toFingerprint, "") }
        val key = "$from|$action|$to"
        val old = transitions[key] ?: Transition(from, to, action)
        transitions[key] = old.copy(
            success = old.success + if (ok) 1 else 0,
            failure = old.failure + if (ok) 0 else 1
        )
    }

    fun transitionsFrom(nodeId: String): List<Transition> =
        transitions.values.filter { it.fromId == nodeId }

    fun node(packageName: String, fingerprint: String): StateNode? = nodes[nodeId(packageName, fingerprint)]

    /**
     * 2.1.0 第 35 卡：导出已知状态图（节点标签 + 真实连线），供 3D 立体思维状态图直接渲染。
     * 返回的 Pair 第二项是节点下标对，与第一项顺序一一对应。
     */
    @Synchronized
    fun graphSnapshot(limit: Int = 64): Pair<List<String>, List<Pair<Int, Int>>> {
        val n = limit.coerceIn(1, 256)
        val ids = nodes.keys.take(n)
        val index = ids.withIndex().associate { it.value to it.index }
        val labels = ids.map { id ->
            val node = nodes[id]
            node?.label?.takeIf { it.isNotBlank() }
                ?: (node?.packageName ?: id).substringAfterLast('.').ifBlank { id }
        }
        val edges = ArrayList<Pair<Int, Int>>()
        for (t in transitions.values) {
            val a = index[t.fromId] ?: continue
            val b = index[t.toId] ?: continue
            if (a != b) edges.add(a to b)
        }
        return labels to edges
    }

    /** 已知状态节点数（3D 思维图规模提示）。 */
    @Synchronized
    fun stateCount(): Int = nodes.size

    /** A* 搜索：在已知状态图中寻找从起点到满足 goal 的节点的最低代价路径。 */
    @Synchronized
    fun findPath(
        packageName: String,
        startFingerprint: String,
        goal: (StateNode) -> Boolean
    ): List<Transition>? {
        val start = node(packageName, startFingerprint) ?: return null
        if (goal(start)) return emptyList()
        data class Item(val node: StateNode, val g: Double, val path: List<Transition>)
        val pq = PriorityQueue<Item>(compareBy { it.g })
        val best = HashMap<String, Double>()
        pq.add(Item(start, 0.0, emptyList()))
        best[start.id] = 0.0
        while (pq.isNotEmpty()) {
            val cur = pq.poll() ?: break
            if (cur.g > (best[cur.node.id] ?: Double.MAX_VALUE) + 1e-9) continue
            if (goal(cur.node)) return cur.path
            for (edge in transitionsFrom(cur.node.id)) {
                val next = nodes[edge.toId] ?: continue
                // 死路降权：连续失败的动作成本高，仍保留极少探索机会
                val ng = cur.g + edge.cost + if (edge.value < 0) 8.0 else 0.0
                if (ng < (best[next.id] ?: Double.MAX_VALUE)) {
                    best[next.id] = ng
                    pq.add(Item(next, ng, cur.path + edge))
                }
            }
        }
        return null
    }

    /** UCB 式动作选择；无统计数据时返回 null，由上层走语义定位。 */
    fun bestAction(packageName: String, fingerprint: String): Transition? {
        val id = nodeId(packageName, fingerprint)
        val edges = transitionsFrom(id)
        if (edges.isEmpty()) return null
        return edges.maxByOrNull { it.value + 0.2 * kotlin.math.sqrt(kotlin.math.ln(it.total + 2.0) / (it.total + 1.0)) }
    }

    @Synchronized
    fun scanInstalled(context: Context): List<AppEntry> {
        val pm = context.packageManager
        val result = ArrayList<AppEntry>()
        val packages = runCatching { pm.getInstalledApplications(0) }.getOrDefault(emptyList())
        val shortcuts = if (Build.VERSION.SDK_INT >= 25) {
            runCatching {
                val sm = context.getSystemService(Context.SHORTCUT_SERVICE) as? ShortcutManager
                sm?.dynamicShortcuts.orEmpty() + sm?.manifestShortcuts.orEmpty()
            }.getOrDefault(emptyList())
        } else emptyList()
        for (info in packages) {
            val pkg = info.packageName
            val launch = pm.getLaunchIntentForPackage(pkg)
            val activity = launch?.component?.className.orEmpty()
            if (launch == null && activity.isBlank()) continue
            val label = runCatching { pm.getApplicationLabel(info).toString() }.getOrDefault(pkg)
            val deepLinks = ArrayList<String>()
            // PackageManager 无法直接枚举所有私有 scheme，这里对常见公开 scheme 做查询式发现
            for (scheme in listOf("https", "http", "mailto", "tel", "sms", "geo", "market")) {
                val uri = when (scheme) {
                    "https" -> "https://example.com/"
                    "http" -> "http://example.com/"
                    "mailto" -> "mailto:test@example.com"
                    "tel" -> "tel:10086"
                    "sms" -> "sms:10086"
                    "geo" -> "geo:0,0"
                    "market" -> "market://details?id=$pkg"
                    else -> "$scheme:"
                }
                val intents = runCatching {
                    pm.queryIntentActivities(Intent(Intent.ACTION_VIEW, Uri.parse(uri)), PackageManager.MATCH_DEFAULT_ONLY)
                }.getOrDefault(emptyList())
                if (intents.any { it.activityInfo.packageName == pkg }) deepLinks.add("$scheme://")
            }
            result.add(AppEntry(pkg, label, activity, shortcuts.map { it.shortLabel.toString() }.take(8), deepLinks.distinct()))
        }
        synchronized(this) { result.forEach { apps[it.packageName] = it } }
        return result
    }

    @Synchronized
    fun stats(): Map<String, Int> = mapOf(
        "apps" to apps.size,
        "states" to nodes.size,
        "transitions" to transitions.size
    )

    /** 死路径：起点或终点状态节点已不存在的迁移边（脏数据），供自我体检判定异常。 */
    @Synchronized
    fun deadPaths(): Int =
        transitions.values.count { nodes[it.fromId] == null || nodes[it.toId] == null }

    /** 原地剪除死路径并落盘（快照回滚失败时的兜底修复）。 */
    @Synchronized
    fun pruneDeadPaths(): Int {
        val before = transitions.size
        transitions.entries.removeAll { nodes[it.value.fromId] == null || nodes[it.value.toId] == null }
        val removed = before - transitions.size
        if (removed > 0) save()
        return removed
    }

    /** 原子快照：把当前已落盘文件复制一份 .bak，供异常时整图回滚。 */
    @Synchronized
    fun snapshot(): Boolean {
        val file = persistence ?: return false
        if (!file.isFile) return false
        return runCatching {
            file.copyTo(File(file.parentFile, file.name + ".bak"), overwrite = true)
            true
        }.getOrDefault(false)
    }

    /** 回滚到上一份原子快照：成功返回 true，无快照返回 false。 */
    @Synchronized
    fun rollbackToSnapshot(): Boolean {
        val file = persistence ?: return false
        val bak = File(file.parentFile, file.name + ".bak")
        if (!bak.isFile) return false
        return runCatching {
            clear()
            bak.copyTo(file, overwrite = true)
            load()
            deadPaths() == 0
        }.getOrDefault(false)
    }

    @Synchronized
    fun save() {
        val file = persistence ?: return
        runCatching {
            file.parentFile?.mkdirs()
            // 每次落盘前先保留上一版为原子快照，保证异常时永远有干净状态可回滚
            if (file.isFile) file.copyTo(File(file.parentFile, file.name + ".bak"), overwrite = true)
            val root = JSONObject()
            root.put("apps", JSONArray().also { arr -> apps.values.forEach { a ->
                arr.put(JSONObject().apply {
                    put("pkg", a.packageName); put("label", a.label); put("activity", a.launcherActivity)
                    put("shortcuts", JSONArray(a.shortcuts)); put("deepLinks", JSONArray(a.deepLinks))
                })
            } })
            root.put("nodes", JSONArray().also { arr -> nodes.values.forEach { n ->
                arr.put(JSONObject().apply { put("id", n.id); put("pkg", n.packageName); put("fp", n.fingerprint); put("label", n.label) })
            } })
            root.put("edges", JSONArray().also { arr -> transitions.values.forEach { e ->
                arr.put(JSONObject().apply {
                    put("from", e.fromId); put("to", e.toId); put("action", e.action)
                    put("success", e.success); put("failure", e.failure)
                })
            } })
            file.writeText(root.toString())
        }
    }

    @Synchronized
    fun load(): Boolean {
        val file = persistence ?: return false
        if (!file.isFile) return false
        return runCatching {
            val root = JSONObject(file.readText())
            val a = root.optJSONArray("apps") ?: JSONArray()
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val list = { key: String -> o.optJSONArray(key)?.let { ar -> (0 until ar.length()).map { ar.getString(it) } }.orEmpty() }
                val entry = AppEntry(o.getString("pkg"), o.optString("label"), o.optString("activity"), list("shortcuts"), list("deepLinks"))
                apps[entry.packageName] = entry
            }
            val n = root.optJSONArray("nodes") ?: JSONArray()
            for (i in 0 until n.length()) {
                val o = n.getJSONObject(i)
                val node = StateNode(o.getString("id"), o.getString("pkg"), o.getString("fp"), o.optString("label"))
                nodes[node.id] = node
            }
            val e = root.optJSONArray("edges") ?: JSONArray()
            for (i in 0 until e.length()) {
                val o = e.getJSONObject(i)
                val t = Transition(o.getString("from"), o.getString("to"), o.getString("action"), o.optInt("success"), o.optInt("failure"))
                transitions["${t.fromId}|${t.action}|${t.toId}"] = t
            }
            true
        }.getOrDefault(false)
    }

    @Synchronized
    fun clear() {
        apps.clear(); nodes.clear(); transitions.clear()
    }

    companion object {
        fun nodeId(packageName: String, fingerprint: String): String = "$packageName:$fingerprint"
        fun defaultFile(context: Context): File = File(context.filesDir, "ui_world_model.json")
    }
}
