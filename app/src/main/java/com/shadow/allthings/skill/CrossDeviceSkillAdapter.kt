package com.shadow.allthings.skill

import com.shadow.allthings.data.ActionStep
import com.shadow.allthings.data.ActionType

data class DesktopAction(val kind: String, val target: String, val payload: String)

/**
 * 桌面端技能卡跨端适配：把 Android 动作链映射为桌面端可执行动作
 * （鼠标点击/键盘输入/启动应用/Shell 脚本/HTTP/通知）。
 */
object CrossDeviceSkillAdapter {

    fun adapt(steps: List<ActionStep>): List<DesktopAction> = steps.map { step ->
        when (step.type) {
            ActionType.TAP_TEXT, ActionType.TAP_DESC -> DesktopAction("CLICK_TEXT", step.target, step.value)
            ActionType.TAP_ID -> DesktopAction("CLICK_ID", step.target, step.value)
            ActionType.TAP_POINT, ActionType.TAP_VISION_TEXT, ActionType.TAP_TEMPLATE ->
                DesktopAction("CLICK", "${step.x},${step.y}", step.value)
            ActionType.SWIPE, ActionType.SCROLL_FORWARD ->
                DesktopAction("DRAG", "${step.x},${step.y}", step.durationMs.toString())
            ActionType.BACK -> DesktopAction("KEY", "ALT+LEFT", "")
            ActionType.HOME -> DesktopAction("KEY", "WIN+D", "")
            ActionType.OPEN_APP -> DesktopAction("LAUNCH", step.target, step.value)
            ActionType.OPEN_URL -> DesktopAction("OPEN_URL", step.target.ifBlank { step.value }, "")
            ActionType.INPUT_TEXT -> DesktopAction("TYPE_TEXT", step.target, step.value)
            ActionType.WAIT -> DesktopAction("WAIT", step.durationMs.toString(), "")
            ActionType.SCREENSHOT_CHECK, ActionType.VISION_READ ->
                DesktopAction("SCREENSHOT_OCR", step.target.ifBlank { "screen" }, step.value)
            ActionType.SCRIPT -> DesktopAction("SHELL_PYTHON", "python3", step.value)
            ActionType.CHAT -> DesktopAction("PROMPT", step.target, step.value)
            ActionType.HTTP -> DesktopAction("HTTP", step.target, step.value)
            ActionType.NOTIFY -> DesktopAction("NOTIFY", step.target, step.value)
        }
    }

    /**
     * 2.0.5：NDJSON 严格转义。
     * 旧实现只转义了双引号，target 里出现 `\n` 或 `\` 时会把一行拆成两行（拆行注入），
     * 现在反斜杠、双引号、换行、回车、制表符与控制字符全部转义，保证一条动作永远只占一行。
     */
    private fun esc(raw: String): String = buildString(raw.length + 8) {
        for (c in raw) when {
            c == '\\' -> append("\\\\")
            c == '"' -> append("\\\"")
            c == '\n' -> append("\\n")
            c == '\r' -> append("\\r")
            c == '\t' -> append("\\t")
            c.code < 0x20 -> append("\\u%04x".format(c.code))
            else -> append(c)
        }
    }

    /** P2-12：payload 字段必须完整输出（否则脚本正文/HTTP 体在跨端时丢失）。 */
    fun toJsonLines(actions: List<DesktopAction>): String = actions.joinToString("\n") {
        """{"kind":"${esc(it.kind)}","target":"${esc(it.target)}","payload":"${esc(it.payload)}"}"""
    }

    /**
     * 真实跨端执行通道：
     *  - 桌面 Python/Shell 先用手机端 Chaquopy/QuickJS 平替真跑；
     *  - HTTP/NOTIFY 本机真发；
     *  - 需要桌面 GUI 的步骤优先走已配置的远程 MCP（tools/call）或 SSH 下发执行，
     *    未配置远程目标时如实返回 REMOTE_REQUIRED，绝不假装成功。
     */
    suspend fun executeLocal(
        actions: List<DesktopAction>,
        sandbox: com.shadow.allthings.script.ScriptSandbox,
        confirmed: Boolean = false,
        runtime: com.shadow.allthings.core.ShadowRuntime? = null
    ): Pair<Boolean, String> {
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("desktop_adapter")) {
            return false to "桌面跨端能力卡已关闭（CapabilityGuard: desktop_adapter）"
        }
        val out = ArrayList<String>()
        var allOk = true
        for (a in actions) {
            // 统一执行网关：SHELL_PYTHON / HTTP / 远程动作一律先过三类高危判定
            val decision = com.shadow.allthings.runtime.ExecutionGateway.decide(
                com.shadow.allthings.runtime.ExecutionGateway.Request(
                    com.shadow.allthings.runtime.ExecutionGateway.Source.LOCAL,
                    "desktop:${a.kind.lowercase()}",
                    "${a.kind} ${a.target} ${a.payload}".take(2000),
                    localConfirmed = confirmed
                )
            )
            if (!decision.allowed) {
                out.add("需要确认：${decision.reason}")
                allOk = false
                continue
            }
            when (a.kind) {
                "SHELL_PYTHON" -> {
                    val guard = com.shadow.allthings.script.ScriptGuard.inspect(a.payload, "python")
                    if (!guard.allowed) {
                        out.add("PY拦截:${guard.reason}")
                        allOk = false
                    } else {
                        val r = sandbox.run(a.payload, "python", 4000)
                        out.add(if (r.ok) "PY:${r.output.trim()}" else "PY失败:${r.error}")
                        if (!r.ok) allOk = false
                    }
                }
                "PROMPT" -> {
                    out.add("PROMPT:${a.payload.take(80)}")
                }
                "NOTIFY" -> out.add("NOTIFY:${a.target.ifBlank { a.payload }}")
                "HTTP" -> {
                    val ok = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CrossDeviceSkillAdapter") {
                        // 2.0.5：统一走 openValidated（逐跳校验 + 落点 DNS 二次核验 + 锁 IP + 禁自动重定向）
                        val conn = com.shadow.allthings.security.LanOnlyPolicy.openValidated(a.target, "GET", timeoutMs = 3000)
                        try {
                            conn.responseCode in 200..399
                        } finally {
                            conn.disconnect()
                        }
                    }.getOrDefault(false)
                    out.add("HTTP:$ok ${a.target}")
                    if (!ok) allOk = false
                }
                else -> {
                    val remote = dispatchRemote(a, confirmed, runtime)
                    out.add("REMOTE:${a.kind}→$remote")
                    if (!remote.startsWith("OK") && !remote.startsWith("REMOTE_REQUIRED")) allOk = false
                    if (remote.startsWith("REMOTE_REQUIRED")) allOk = false
                }
            }
        }
        return allOk to out.joinToString("\n")
    }

    /** 远程下发：优先 MCP tools/call（HTTP JSON-RPC），其次 SSH 调 shadow-desktop helper。 */
    private suspend fun dispatchRemote(action: DesktopAction, confirmed: Boolean, runtime: com.shadow.allthings.core.ShadowRuntime? = null): String {
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("cross_device")) {
            return "REMOTE_BLOCKED：跨设备互联能力卡已关闭"
        }
        val ctx = runtime?.appContextOrNull()
            ?: return "REMOTE_REQUIRED：应用装配未就绪"
        val settings = runtime.settings
        val mcpUrl = settings.remoteMcpUrl.trim()
        if (mcpUrl.isNotBlank()) {
            val payload = org.json.JSONObject()
                .put("kind", action.kind)
                .put("target", action.target)
                .put("payload", action.payload)
            val body = org.json.JSONObject()
                .put("jsonrpc", "2.0")
                .put("id", "shadow-${System.currentTimeMillis()}")
                .put("method", "tools/call")
                .put("params", org.json.JSONObject()
                    .put("name", "desktop_${action.kind.lowercase()}")
                    .put("arguments", payload))
                .toString()
            val res = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CrossDeviceSkillAdapter") {
                // 2.0.4 P0-2：统一走 LanOnlyPolicy.openValidated（逐跳校验 + 落点 DNS 二次核验 + 禁自动重定向）
                val conn = com.shadow.allthings.security.LanOnlyPolicy.openValidated(mcpUrl, "POST", timeoutMs = 8000).apply {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    if (settings.remoteMcpToken.isNotBlank()) {
                        setRequestProperty("Authorization", "Bearer ${settings.remoteMcpToken}")
                    }
                }
                try {
                    conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                    val code = conn.responseCode
                    val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                        ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                    code to text
                } finally {
                    conn.disconnect()
                }
            }.getOrNull() ?: return "REMOTE_FAIL：MCP 网络不可达或目标未通过局域网策略"
            val (code, text) = res
            if (code !in 200..299) return "REMOTE_FAIL：MCP HTTP $code"
            val err = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CrossDeviceSkillAdapter") { org.json.JSONObject(text).optJSONObject("error") }.getOrNull()
            if (err != null) return "REMOTE_FAIL：MCP ${err.optString("message")}"
            return "OK-MCP：${text.take(160)}"
        }
        val sshTarget = settings.remoteSshTarget.trim()
        if (sshTarget.isNotBlank()) {
            val line = org.json.JSONObject()
                .put("kind", action.kind)
                .put("target", action.target)
                .put("payload", action.payload)
                .toString()
            val quoted = "'" + line.replace("'", "'\\''") + "'"
            val r = com.shadow.allthings.privilege.PrivilegeChannel.exec(
                com.shadow.allthings.privilege.PrivilegeChannel.Action.SshDesktop(sshTarget, line),
                confirmed
            )
            return if (r.ok) "SSH：${r.stdout.trim().take(160)}" else "REMOTE_FAIL：${r.stderr.ifBlank { "SSH 执行失败" }.take(160)}"
        }
        return "REMOTE_REQUIRED：未配置远程 MCP/SSH 目标"
    }
}
