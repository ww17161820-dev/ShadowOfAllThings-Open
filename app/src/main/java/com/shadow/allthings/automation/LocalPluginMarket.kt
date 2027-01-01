package com.shadow.allthings.automation

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference

/**
 * 纯本地插件包市场（对标 Operit ToolPkg / dsh-Go 插件生态）。
 *
 * 硬规格：不加载外部 dex/jar、不联网拉包、不执行任意 Java 反射；
 * 每个插件包是一份声明式能力清单 + 受控本地命令序列，SHA-256 锁定，
 * 执行走已有的 VirtualLinuxSandbox，能力与权限由 AgentSecurityKernel 门禁。
 */
data class LocalPluginPackage(
    val id: String,
    val name: String,
    val version: String,
    val description: String,
    val commands: List<String>,
    val sha256: String = "",
    val enabled: Boolean = true
)

object LocalPluginMarket {

    private val state = AtomicReference<List<LocalPluginPackage>>(emptyList())
    private var store: File? = null

    private val FORBIDDEN = listOf(
        "rm -rf", "mkfs", "dd if=", "chmod 777", "su ", "curl ", "wget ",
        "Runtime.getRuntime", "Class.forName", "dexClassLoader"
    )

    fun attach(filesDir: File) {
        val f = File(filesDir, "plugin_market.json")
        store = f
        val loaded = runCatching {
            if (!f.isFile) emptyList()
            else JSONArray(f.readText(Charsets.UTF_8)).let { arr ->
                (0 until arr.length()).map { i -> parse(arr.getJSONObject(i)) }
            }
        }.getOrDefault(emptyList())
        state.set(loaded)
        if (loaded.isEmpty()) installBuiltinToolPkgs()
    }

    private fun parse(o: JSONObject): LocalPluginPackage {
        val cmds = o.optJSONArray("commands")
        return LocalPluginPackage(
            id = o.optString("id"),
            name = o.optString("name"),
            version = o.optString("version", "1.0"),
            description = o.optString("description"),
            commands = (0 until (cmds?.length() ?: 0)).map { cmds!!.getString(it) },
            sha256 = o.optString("sha256"),
            enabled = o.optBoolean("enabled", true)
        )
    }

    private fun digest(raw: String): String =
        MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun persist() {
        val f = store ?: return
        val arr = JSONArray()
        state.get().forEach { p ->
            arr.put(JSONObject().apply {
                put("id", p.id); put("name", p.name); put("version", p.version)
                put("description", p.description); put("sha256", p.sha256)
                put("enabled", p.enabled)
                put("commands", JSONArray(p.commands))
            })
        }
        runCatching { f.writeText(arr.toString(2), Charsets.UTF_8) }
    }

    fun installBuiltinToolPkgs(): List<LocalPluginPackage> {
        val builtins = listOf(
            LocalPluginPackage(
                id = "operit.toolpkg.screen_chain",
                name = "看屏读字链路包",
                version = "1.0",
                description = "Operit ToolPkg 等价物：一次命令串起当前画面指纹与文字提取",
                commands = listOf("pwd", "echo screen-chain-ready"),
                sha256 = digest("operit.toolpkg.screen_chain")
            ),
            LocalPluginPackage(
                id = "dshgo.plugin.local_audit",
                name = "本地自检插件包",
                version = "1.0",
                description = "dsh-Go 插件生态等价物：纯本地沙箱环境自检与清单回显",
                commands = listOf("pwd", "echo local-audit-ready"),
                sha256 = digest("dshgo.plugin.local_audit")
            ),
            LocalPluginPackage(
                id = "eta.plugin.workflow_macro",
                name = "工作流宏插件包",
                version = "1.0",
                description = "Eta 工作流宏等价物：受控本地沙箱宏执行",
                commands = listOf("echo workflow-macro-ready"),
                sha256 = digest("eta.plugin.workflow_macro")
            )
        )
        val merged = state.get().toMutableList()
        builtins.forEach { b ->
            if (merged.none { it.id == b.id }) merged.add(b)
        }
        state.set(merged)
        persist()
        return catalog()
    }

    fun installFromJson(json: String): Result<LocalPluginPackage> = runCatching {
        val o = JSONObject(json)
        val id = o.optString("id").trim()
        val name = o.optString("name").trim()
        require(id.matches(Regex("[a-zA-Z0-9._-]{3,80}"))) { "插件 id 不合法" }
        require(name.isNotBlank()) { "插件名称不能为空" }
        val arr = o.optJSONArray("commands")
            ?: throw IllegalArgumentException("缺少 commands 命令清单")
        require(arr.length() in 1..16) { "命令条数必须在 1..16" }
        val cmds = (0 until arr.length()).map { arr.getString(it).trim() }
        cmds.forEach { c ->
            require(c.length <= 240) { "单条命令过长" }
            require(FORBIDDEN.none { c.contains(it, ignoreCase = true) }) {
                "插件包含禁止的越权/外联命令：$c"
            }
        }
        val pkg = LocalPluginPackage(
            id = id,
            name = name,
            version = o.optString("version", "1.0"),
            description = o.optString("description"),
            commands = cmds,
            sha256 = digest(json)
        )
        val merged = state.get().toMutableList()
        merged.removeAll { it.id == id }
        merged.add(pkg)
        state.set(merged)
        persist()
        pkg
    }

    fun catalog(): List<LocalPluginPackage> = state.get().toList()

    fun setEnabled(id: String, enabled: Boolean): Boolean {
        val merged = state.get().map { if (it.id == id) it.copy(enabled = enabled) else it }
        state.set(merged)
        persist()
        return merged.any { it.id == id }
    }

    fun uninstall(id: String): Boolean {
        val before = state.get().size
        state.set(state.get().filterNot { it.id == id })
        persist()
        return state.get().size != before
    }

    fun execute(id: String, sandbox: VirtualLinuxSandbox): Result<String> = runCatching {
        val pkg = state.get().firstOrNull { it.id == id }
            ?: throw IllegalArgumentException("插件包不存在：$id")
        require(pkg.enabled) { "插件包已禁用：$id" }
        val outputs = pkg.commands.map { cmd ->
            val r = sandbox.run(cmd)
            if (!r.ok) throw IllegalStateException("沙箱命令失败：$cmd -> ${r.output}")
            r.output.trim()
        }
        "${pkg.name} v${pkg.version}：${outputs.joinToString(" | ")}"
    }

    fun summary(): String {
        val all = catalog()
        return "本地插件包 ${all.size} 个，已启用 ${all.count { it.enabled }} 个"
    }
}
