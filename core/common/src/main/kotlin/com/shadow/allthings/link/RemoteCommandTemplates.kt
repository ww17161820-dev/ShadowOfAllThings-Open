package com.shadow.allthings.link

/** 高危等级：只有转账、清库、未签名接入三类需要二次确认，其余一路绿灯。 */
enum class RiskLevel(val label: String) {
    NONE("放行"),
    TRANSFER("资金/转账"),
    WIPE("清空/删除"),
    UNSIGNED("未签名接入")
}

/** 跨平台远程控制模板（万能连接适配器）。 */
data class RemoteTemplate(
    val id: String,
    val name: String,
    val protocol: String,
    val example: String,
    val hint: String
)

/**
 * 万能连接适配器：SSH / PowerShell / ADB / MQTT / rosbridge / Modbus / Matter 七类命令模板。
 *
 * 安全模型：默认全开放，仅 [requiresConfirm] 命中的三类高危动作要求二次确认。
 * 这里只生成命令文本与判定风险，不直接执行，执行仍走既有特权/动作链通道。
 */
object RemoteCommandTemplates {

    val all: List<RemoteTemplate> = listOf(
        RemoteTemplate(
            "ssh", "SSH 远程命令", "SSH",
            "ssh -p {port} {user}@{host} \"{command}\"",
            "需要目标已开启 sshd 与密钥/口令；批量执行可套 for 或 ansible。"
        ),
        RemoteTemplate(
            "powershell", "PowerShell Remoting", "WinRM",
            "Invoke-Command -ComputerName {host} -Port {port} -ScriptBlock { {command} }",
            "先 Enable-PSRemoting；默认 WinRM 5985/5986，建议启用 HTTPS。"
        ),
        RemoteTemplate(
            "adb", "ADB 调试", "ADB",
            "adb -s {host}:{port} shell {command}",
            "无线调试先 adb pair / adb connect；pm clear 与 uninstall 属于高危。"
        ),
        RemoteTemplate(
            "mqtt", "MQTT 指令", "MQTT",
            "mosquitto_pub -h {host} -p {port} -t device/{user}/cmd -m '{command}'",
            "载荷建议 JSON；QoS 1 至少一次，QoS 2 仅一次但开销更大。"
        ),
        RemoteTemplate(
            "rosbridge", "ROS2 rosbridge", "WebSocket",
            "{\"op\":\"publish\",\"topic\":\"{user}\",\"msg\":{command}}",
            "rosbridge 默认 9090；订阅用 {\"op\":\"subscribe\",\"topic\":\"/cmd_vel\"}。"
        ),
        RemoteTemplate(
            "modbus", "工业 PLC（Modbus TCP）", "Modbus",
            "modbus_client {host}:{port} {user} {command}",
            "默认 502；{user} 填从站号+功能码（如 1:03），{command} 填起始寄存器与数量（如 0,10）。"
        ),
        RemoteTemplate(
            "matter", "Matter / Thread 配网", "Matter",
            "chip-tool pairing ble-wifi {user} {command} {host} 20202021 3840",
            "默认 5540（mDNS）；{user} 填 SSID，{command} 填密码；配网码 20202021 / 3840 为示例，真机请用设备标签上的值。"
        )
    )

    fun find(id: String): RemoteTemplate? = all.firstOrNull { it.id == id }

    /** 渲染命令模板；未知 id 返回 null，缺失字段保留占位符便于用户补全。 */
    fun render(
        id: String,
        host: String,
        user: String = "",
        port: Int = 0,
        command: String = ""
    ): String? {
        val template = find(id) ?: return null
        val defaultPort = when (id) {
            "ssh" -> 22
            "mqtt" -> 1883
            "rosbridge" -> 9090
            "adb" -> 5555
            "modbus" -> 502
            "matter" -> 5540
            else -> 5985
        }
        return template.example
            .replace("{host}", host.ifBlank { "<host>" })
            .replace("{user}", user.ifBlank { "<user>" })
            .replace("{port}", (if (port > 0) port else defaultPort).toString())
            .replace("{command}", command.ifBlank { "<command>" })
    }

    private val TRANSFER = listOf(
        "转账", "汇款", "付款", "支付", "打款", "usdc", "wallet", "transfer", "pay ", "x402"
    )
    private val WIPE = listOf(
        "drop database", "drop table", "delete from", "truncate", "rm -rf", "pm clear",
        "mkfs", "format ", "diskpart clean", "清库", "删库", "清空数据", "恢复出厂"
    )
    private val UNSIGNED = listOf(
        "unsigned", "未签名", "--no-verify", "allow-unsigned"
    )

    /** 只有三类动作需要二次确认；其余返回 NONE 直接放行。 */
    fun requiresConfirm(command: String): RiskLevel {
        val text = command.lowercase()
        if (text.isBlank()) return RiskLevel.NONE
        if (TRANSFER.any { text.contains(it) }) return RiskLevel.TRANSFER
        if (WIPE.any { text.contains(it) }) return RiskLevel.WIPE
        if (UNSIGNED.any { text.contains(it) }) return RiskLevel.UNSIGNED
        return RiskLevel.NONE
    }
}
