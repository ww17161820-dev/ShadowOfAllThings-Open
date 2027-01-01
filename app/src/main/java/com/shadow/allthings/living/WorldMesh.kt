package com.shadow.allthings.living

import java.util.concurrent.ConcurrentHashMap

enum class WorldNodeKind(val label: String) {
    PHONE("手机"),
    SCREEN("屏幕"),
    BROWSER("浏览器"),
    WEB("互联网"),
    DESKTOP("电脑"),
    CAMERA("摄像头"),
    MIC("麦克风"),
    SPEAKER("扬声器"),
    HOME("智能家居"),
    SENSOR("传感器"),
    ROBOT("机器人"),
    PEER("灵魂节点"),
    KNOWLEDGE("知识库"),
    SERVICE("服务")
}

enum class WorldAccess(val label: String) {
    OBSERVE("感知"),
    ACT("执行"),
    SPEAK("发声"),
    LISTEN("拾音"),
    CONTROL("控制"),
    SYNC("同步"),
    QUERY("查询")
}

enum class WorldNodeStatus(val label: String) {
    ONLINE("在线"),
    STALE("心跳过期"),
    OFFLINE("离线"),
    NEEDS_COMPANION("待伴随端"),
    UNAUTHORIZED("未授权"),
    DISABLED("已关闭")
}

data class WorldNode(
    val id: String,
    val name: String,
    val kind: WorldNodeKind,
    val accesses: Set<WorldAccess>,
    val status: WorldNodeStatus = WorldNodeStatus.OFFLINE,
    val requiresCompanion: Boolean = false,
    val endpoint: String = "",
    val lastHeartbeatMs: Long = 0L,
    val trust: Float = 1f,
    val detail: String = ""
)

data class WorldObservation(
    val nodeId: String,
    val at: Long,
    val summary: String,
    val values: Map<String, String> = emptyMap()
)

sealed class WorldResult {
    data class Ok(val message: String, val value: String = "", val nodes: List<WorldNode> = emptyList()) : WorldResult()
    data class Denied(val reason: String) : WorldResult()
    data class Unavailable(val reason: String) : WorldResult()
    data class Failed(val reason: String) : WorldResult()
}

/** 世界节点驱动接口：可达、有接口、经授权才返回真实结果；否则如实 Unavailable。 */
interface WorldConnector {
    val id: String
    val name: String
    val kind: WorldNodeKind
    val accesses: Set<WorldAccess>
    val requiresCompanion: Boolean get() = false
    val endpoint: String get() = ""
    fun probe(now: Long): WorldNodeStatus = WorldNodeStatus.ONLINE
    fun detail(): String = ""
    fun observe(now: Long): WorldResult = WorldResult.Unavailable("${name}未提供可观测数据")
    fun invoke(action: String, params: Map<String, String>, now: Long): WorldResult =
        WorldResult.Unavailable("${name}未接入动作：$action")
}

/** 世界身体图：所有可连接节点构成数字生命的整体身体。 */
class WorldGraph(val staleAfterMs: Long = 30_000L) {
    private val nodes = LinkedHashMap<String, WorldNode>()

    @Synchronized
    fun upsert(node: WorldNode) {
        nodes[node.id] = node
    }

    @Synchronized
    fun setStatus(id: String, status: WorldNodeStatus, now: Long = 0L, detail: String? = null) {
        val old = nodes[id] ?: return
        nodes[id] = old.copy(
            status = status,
            lastHeartbeatMs = if (now > 0) now else old.lastHeartbeatMs,
            detail = detail ?: old.detail
        )
    }

    @Synchronized
    fun heartbeat(id: String, now: Long, status: WorldNodeStatus = WorldNodeStatus.ONLINE) {
        val old = nodes[id] ?: return
        nodes[id] = old.copy(status = status, lastHeartbeatMs = now)
    }

    @Synchronized
    fun remove(id: String) {
        nodes.remove(id)
    }

    @Synchronized
    fun get(id: String): WorldNode? = nodes[id]

    @Synchronized
    fun all(now: Long = System.currentTimeMillis()): List<WorldNode> =
        nodes.values.map { effective(it, now) }

    private fun effective(n: WorldNode, now: Long): WorldNode {
        if (n.status == WorldNodeStatus.ONLINE && n.lastHeartbeatMs > 0L && now - n.lastHeartbeatMs > staleAfterMs) {
            return n.copy(status = WorldNodeStatus.STALE, detail = n.detail.ifBlank { "心跳超过 ${staleAfterMs}ms" })
        }
        return n
    }

    @Synchronized
    fun counts(now: Long = System.currentTimeMillis()): Map<WorldNodeStatus, Int> =
        WorldNodeStatus.entries.associateWith { s -> all(now).count { it.status == s } }

    @Synchronized
    fun clear() {
        nodes.clear()
    }
}

/**
 * 世界连接层：统一协议/驱动/授权/心跳/状态同步。
 * 没有伴随端或接口的节点只登记为“待伴随端”，绝不假装已连接、已控制。
 */
class WorldMesh(
    val soul: LivingSoul,
    val graph: WorldGraph = WorldGraph(),
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    private val connectors = LinkedHashMap<String, WorldConnector>()

    @Synchronized
    fun register(connector: WorldConnector, now: Long = clock()): WorldNode {
        connectors[connector.id] = connector
        val status = runCatching { connector.probe(now) }.getOrDefault(
            if (connector.requiresCompanion) WorldNodeStatus.NEEDS_COMPANION else WorldNodeStatus.OFFLINE
        )
        val node = WorldNode(
            id = connector.id,
            name = connector.name,
            kind = connector.kind,
            accesses = connector.accesses,
            status = status,
            requiresCompanion = connector.requiresCompanion,
            endpoint = connector.endpoint,
            lastHeartbeatMs = if (status == WorldNodeStatus.ONLINE) now else 0L,
            detail = connector.detail()
        )
        graph.upsert(node)
        return node
    }

    @Synchronized
    fun unregister(id: String) {
        connectors.remove(id)
        graph.remove(id)
    }

    fun connectors(): List<WorldConnector> = synchronized(this) { connectors.values.toList() }

    fun refresh(now: Long = clock()): List<WorldNode> {
        val list = synchronized(this) { connectors.values.toList() }
        for (c in list) {
            val status = runCatching { c.probe(now) }.getOrElse {
                if (c.requiresCompanion) WorldNodeStatus.NEEDS_COMPANION else WorldNodeStatus.OFFLINE
            }
            val old = graph.get(c.id)
            val detail = runCatching { c.detail() }.getOrElse { old?.detail ?: "" }
            graph.upsert(
                WorldNode(
                    id = c.id,
                    name = c.name,
                    kind = c.kind,
                    accesses = c.accesses,
                    status = status,
                    requiresCompanion = c.requiresCompanion,
                    endpoint = c.endpoint,
                    lastHeartbeatMs = if (status == WorldNodeStatus.ONLINE) now else (old?.lastHeartbeatMs ?: 0L),
                    detail = detail
                )
            )
        }
        return graph.all(now)
    }

    private fun organFor(kind: WorldNodeKind): WorldOrgan = when (kind) {
        WorldNodeKind.SCREEN, WorldNodeKind.CAMERA, WorldNodeKind.DESKTOP -> WorldOrgan.EYES
        WorldNodeKind.MIC -> WorldOrgan.EARS
        WorldNodeKind.SPEAKER -> WorldOrgan.MOUTH
        WorldNodeKind.HOME, WorldNodeKind.ROBOT -> WorldOrgan.HANDS
        WorldNodeKind.SENSOR, WorldNodeKind.PHONE -> WorldOrgan.BODY
        else -> WorldOrgan.BRAIN
    }

    private fun authorized(node: WorldNode, action: String): Boolean =
        soul.isAuthorized("world.${node.id}.$action") ||
            soul.isAuthorized("world.${node.kind.name.lowercase()}.$action")

    fun observe(nodeId: String, now: Long = clock()): WorldResult {
        val node = graph.get(nodeId) ?: return WorldResult.Unavailable("未注册的世界节点：$nodeId")
        if (!authorized(node, "observe")) {
            return WorldResult.Denied("未授权感知世界节点【${node.name}】，请在同意账本中显式授权")
        }
        val connector = synchronized(this) { connectors[nodeId] }
            ?: return WorldResult.Unavailable("世界节点【${node.name}】没有可用驱动" + if (node.requiresCompanion) "（需要配对伴随端）" else "")
        if (node.requiresCompanion) {
            return WorldResult.Unavailable("世界节点【${node.name}】需要配对伴随端/适配器，当前未接入：${node.detail}")
        }
        val result = runCatching { connector.observe(now) }.getOrElse { WorldResult.Failed("感知失败：${it.message}") }
        if (result is WorldResult.Unavailable) return result
        graph.heartbeat(nodeId, now)
        soul.record(
            organ = organFor(node.kind),
            kind = "observe",
            summary = "${node.name}：${summaryOf(result)}",
            source = node.id,
            payload = mapOf("node" to node.id, "access" to "observe")
        )
        return result
    }

    fun invoke(
        nodeId: String,
        action: String,
        params: Map<String, String> = emptyMap(),
        now: Long = clock()
    ): WorldResult {
        val node = graph.get(nodeId) ?: return WorldResult.Unavailable("未注册的世界节点：$nodeId")
        if (!authorized(node, "act")) {
            return WorldResult.Denied("未授权操作世界节点【${node.name}】，请先显式授权")
        }
        val risky = Regex("(转账|付款|支付|清空数据库|删库|提权|未签名|transfer|payment|delete_database|drop table|format)", RegexOption.IGNORE_CASE)
        val probeText = "$action ${params.values.joinToString(" ")}"
        if (risky.containsMatchIn(probeText)) {
            if (params["confirm"] != "true") return WorldResult.Denied("高危动作需要二次确认，已拒绝：$action")
            return WorldResult.Denied("安全红线：禁止通过世界连接执行转账付款/清空数据库/提权/未签名底层动作")
        }
        val connector = synchronized(this) { connectors[nodeId] }
            ?: return WorldResult.Unavailable("世界节点【${node.name}】没有可用驱动" + if (node.requiresCompanion) "（需要配对伴随端）" else "")
        if (node.requiresCompanion) {
            return WorldResult.Unavailable("世界节点【${node.name}】需要配对伴随端/适配器，当前未接入：${node.detail}")
        }
        val result = runCatching { connector.invoke(action, params, now) }.getOrElse { WorldResult.Failed("执行失败：${it.message}") }
        if (result is WorldResult.Ok) {
            graph.heartbeat(nodeId, now)
            soul.record(
                organ = organFor(node.kind),
                kind = "act",
                summary = "${node.name} 执行 $action：${result.message}",
                source = node.id,
                verified = false,
                payload = mapOf("node" to node.id, "action" to action, "value" to result.value)
            )
        }
        return result
    }

    private fun summaryOf(r: WorldResult): String = when (r) {
        is WorldResult.Ok -> r.message
        is WorldResult.Denied -> "拒绝：${r.reason}"
        is WorldResult.Unavailable -> "不可用：${r.reason}"
        is WorldResult.Failed -> "失败：${r.reason}"
    }

    fun worldSummary(now: Long = clock()): String {
        val all = graph.all(now)
        val c = WorldNodeStatus.entries.associateWith { s -> all.count { it.status == s } }
        val parts = ArrayList<String>()
        parts.add("世界节点 ${all.size} 个")
        parts.add("在线 ${c[WorldNodeStatus.ONLINE] ?: 0}")
        parts.add("待伴随端 ${c[WorldNodeStatus.NEEDS_COMPANION] ?: 0}")
        parts.add("心跳过期 ${c[WorldNodeStatus.STALE] ?: 0}")
        parts.add("未授权/离线 ${(c[WorldNodeStatus.UNAUTHORIZED] ?: 0) + (c[WorldNodeStatus.OFFLINE] ?: 0) + (c[WorldNodeStatus.DISABLED] ?: 0)}")
        return parts.joinToString(" · ")
    }

    fun nodeLine(now: Long = clock()): String = graph.all(now).joinToString("｜") { n ->
        "${n.name}[${n.kind.label}/${n.status.label}]"
    }
}

/** 本机节点：只有注入真实钩子时才返回真实结果，未接入时如实 Unavailable。 */
class LocalPhoneConnector(
    private val observeHook: () -> String? = { null },
    private val invokeHook: (String, Map<String, String>) -> String? = { _, _ -> null }
) : WorldConnector {
    override val id: String = "phone.local"
    override val name: String = "本机手机"
    override val kind: WorldNodeKind = WorldNodeKind.PHONE
    override val accesses: Set<WorldAccess> = setOf(
        WorldAccess.OBSERVE, WorldAccess.ACT, WorldAccess.LISTEN, WorldAccess.SPEAK, WorldAccess.CONTROL, WorldAccess.QUERY
    )
    override fun detail(): String = "本机屏幕/麦克风/扬声器/传感器/无障碍执行（受系统权限与安全窗口限制）"
    override fun observe(now: Long): WorldResult {
        val v = runCatching { observeHook() }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: return WorldResult.Unavailable("本机感知钩子未接入，不假装已获取屏幕/传感器数据")
        return WorldResult.Ok(v, v)
    }
    override fun invoke(action: String, params: Map<String, String>, now: Long): WorldResult {
        val v = runCatching { invokeHook(action, params) }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: return WorldResult.Unavailable("本机动作【$action】未接入真实执行器，不假装已完成")
        return WorldResult.Ok(v, v)
    }
}

/** 浏览器/网页研究节点：保留普通浏览器与自主上网检索资料能力，查询仍需用户显式发起。 */
class WebConnector(
    private val searchHook: (String) -> String? = { null }
) : WorldConnector {
    override val id: String = "browser.web"
    override val name: String = "内置浏览器/公开网页"
    override val kind: WorldNodeKind = WorldNodeKind.BROWSER
    override val accesses: Set<WorldAccess> = setOf(WorldAccess.OBSERVE, WorldAccess.QUERY)
    override fun detail(): String = "普通浏览器访问网页与公开资料检索；网页内容按不可信资料隔离，不借用云端大模型"
    override fun observe(now: Long): WorldResult =
        WorldResult.Ok("内置浏览器与网页检索入口就绪（由用户主动发起）", "browser-ready")
    override fun invoke(action: String, params: Map<String, String>, now: Long): WorldResult {
        return when (action) {
            "search", "query" -> {
                val q = params["query"]?.trim().orEmpty()
                if (q.isBlank()) return WorldResult.Failed("缺少检索关键词")
                val v = runCatching { searchHook(q) }.getOrNull()?.takeIf { it.isNotBlank() }
                    ?: return WorldResult.Unavailable("网页检索执行器未接入，不假装已联网检索")
                WorldResult.Ok(v.take(400), v)
            }
            "open" -> WorldResult.Ok("请在内置浏览器页面中打开：${params["url"]?.take(120).orEmpty()}", params["url"].orEmpty())
            else -> WorldResult.Unavailable("浏览器节点未接入动作：$action")
        }
    }
}

/** 需要外部伴随端/硬件的节点：协议与状态位就绪，未配对时如实显示待伴随端。 */
class CompanionStubConnector(
    override val id: String,
    override val name: String,
    override val kind: WorldNodeKind,
    override val accesses: Set<WorldAccess>,
    private val needed: String
) : WorldConnector {
    override val requiresCompanion: Boolean = true
    override fun probe(now: Long): WorldNodeStatus = WorldNodeStatus.NEEDS_COMPANION
    override fun detail(): String = needed
    override fun observe(now: Long): WorldResult = WorldResult.Unavailable(needed)
    override fun invoke(action: String, params: Map<String, String>, now: Long): WorldResult = WorldResult.Unavailable(needed)
}

/**
 * 铁律扫描：主源码与构建脚本不得残留任何未白名单的外部模型 / 云端接口，权重文件不得入库。
 *
 * v5.1.1 起由「0 模型」升级为「白名单模型」：
 * 端侧模型只允许经 [com.shadow.allthings.model.ModelGovernance] 登记后外置按需下载（SHA-256 校验），
 * 因此 `gguf` 不再是禁用词，但权重二进制一律不得出现在 assets 里，云端 AI 接口仍全部禁用。
 */
object LivingIronLaw {
    /**
     * v5.2.4：Google ML Kit 中文 OCR 属于 **GMS 托管的系统级识别服务**——
     * 模型由 Google Play 服务在设备上动态下发，APK 的 assets 内 0 个权重文件（[weightViolations] 独立校验），
     * 也不经过任何云端 AI 接口。按铁律原文「权重文件永不进 APK」判定为合规，
     * 因此不再把 `mlkit` 当禁用词；`tflite` / `org.tensorflow` / 云端端点仍全部禁用。
     */
    val forbiddenTokens: List<String> = listOf(
        "OnnxModelRunner",
        "GemmaEngine",
        "LlamaBridge",
        "llama_jni",
        "CloudSlot",
        "CloudAiWebRunner",
        "ExternalProtocolSlot",
        "org.tensorflow",
        "tflite",
        "openai.com",
        "api.openai",
        "chatgpt.com",
        "deepseek.com"
    )

    /** 权重格式：出现即视为把模型塞进 APK（唯一例外见 [sealedBrainAllowed]）。 */
    val weightExtensions: Set<String> = setOf("gguf", "onnx", "tflite", "safetensors", "pt", "bin")

    /** v5.6.12 起允许封包的官方成品权重：全部在 shadow_models.lock.json 中逐项锁定 SHA-256 与体积。 */
    private const val MODEL_LOCK_REL = "models/shadow_models.lock.json"

    /** 权重 SHA-256 校验缓存：key=规范路径，value=(字节数, 修改时间, 哈希)。内容变化立即失效重验。 */
    private val weightHashCache = java.util.concurrent.ConcurrentHashMap<String, Triple<Long, Long, String>>()

    private fun lockedModelAllowed(assetsDir: java.io.File, file: java.io.File): Boolean {
        val canonicalDir = assetsDir.canonicalFile
        val canonicalFile = file.canonicalFile
        val rel = canonicalFile.relativeTo(canonicalDir).invariantSeparatorsPath
        // 兼容调用方传入 assets 目录或 assets/models 目录（相对/绝对路径混用也能对齐）
        if (rel.startsWith("..")) return false
        if (rel.contains('/') && !rel.startsWith("models/")) return false
        val lockFile = listOf(
            java.io.File(assetsDir, MODEL_LOCK_REL),
            java.io.File(assetsDir, "shadow_models.lock.json")
        ).firstOrNull { it.isFile } ?: return false
        val lock = runCatching { org.json.JSONObject(lockFile.readText(Charsets.UTF_8)) }.getOrNull() ?: return false
        val entry = lock.optJSONObject("models")?.optJSONObject(file.name) ?: return false
        val size = runCatching { file.length() }.getOrDefault(0L)
        if (size <= 0L || entry.optLong("bytes", -1L) != size) return false
        val sha = entry.optString("sha256", "")
        if (sha.length != 64 || !sha.all { it.isDigit() || it in 'a'..'f' }) return false
        // 逐字节哈希校验，锁文件与实际权重必须严格一致（零训练零微调，官方成品权重）。
        // 按「路径 + 字节数 + 修改时间」缓存结果：3.4GB 权重只在内容变化时才重算，
        // 避免每次铁律扫描/启动都重复读盘数 GB，文件一旦被改动立即失效重验。
        val cacheKey = canonicalFile.absolutePath
        val modified = file.lastModified()
        val cached = weightHashCache[cacheKey]
        val actual = if (cached != null && cached.first == size && cached.second == modified) {
            cached.third
        } else runCatching {
            val md = java.security.MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(1024 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                }
            }
            md.digest().joinToString("") { "%02x".format(it) }
        }.getOrDefault("").also { weightHashCache[cacheKey] = Triple(size, modified, it) }
        return actual.equals(sha, ignoreCase = true)
    }

    /** 权重血检：assets 内除「锁文件逐项哈希对齐的官方成品权重」外，不得出现任何模型权重文件。 */
    fun weightViolations(assetsDir: java.io.File): List<String> {
        if (!assetsDir.isDirectory) return emptyList()
        return assetsDir.walkTopDown()
            .filter { it.isFile && it.extension.lowercase() in weightExtensions }
            .filterNot { lockedModelAllowed(assetsDir, it) }
            .map { "权重不得入库：${it.path}" }
            .toList()
    }

    fun scan(root: java.io.File, includeBuildScript: Boolean = true): List<String> {
        val violations = ArrayList<String>()
        if (root.isDirectory) {
            root.walkTopDown()
                .filter { it.isFile && (it.extension == "kt" || it.extension == "java") && it.name != "WorldMesh.kt" }
                .forEach { f ->
                val text = runCatching { f.readText() }.getOrDefault("")
                for (t in forbiddenTokens) {
                    if (text.contains(t, ignoreCase = true)) violations.add("${f.path}: $t")
                }
            }
            // 源码根是 app/src/main/java 时，顺带体检同级 assets 是否混入权重
            if (root.name == "java") {
                violations.addAll(weightViolations(java.io.File(root.parentFile, "assets")))
            }
        } else if (root.isFile) {
            val text = runCatching { root.readText() }.getOrDefault("")
            for (t in forbiddenTokens) {
                if (text.contains(t, ignoreCase = true)) violations.add("${root.path}: $t")
            }
        }
        if (includeBuildScript) {
            val candidates = LinkedHashSet<java.io.File>()
            candidates.add(java.io.File("app/build.gradle.kts"))
            candidates.add(java.io.File("build.gradle.kts"))
            var d: java.io.File? = root.absoluteFile
            while (d != null) {
                candidates.add(java.io.File(d, "app/build.gradle.kts"))
                d = d.parentFile
            }
            candidates.filter { it.isFile && it.absolutePath != root.absolutePath }.forEach { f ->
                violations.addAll(scan(f, includeBuildScript = false))
            }
        }
        return violations.distinct()
    }
}
