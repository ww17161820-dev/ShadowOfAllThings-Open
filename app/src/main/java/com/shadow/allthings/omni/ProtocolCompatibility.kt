package com.shadow.allthings.omni

/**
 * v5.1 阶段 6：协议兼容与版本协商。
 *
 * MCP 升级到 2026-07-28 规范，同时保留 2024-11-05 兼容；
 * A2A 升级到 1.0.1，同时保留 1.0.0 / 0.3.0 / 0.2.0 入口。
 * 只做本地确定性版本协商与能力声明，不引入任何外部依赖。
 */
data class ProtocolVersions(
    val mcp: String,
    val mcpSupported: List<String>,
    val a2a: String,
    val a2aSupported: List<String>,
    val serverVersion: String
) {
    fun summary(): String =
        "协议兼容：MCP $mcp（兼容 ${mcpSupported.joinToString("/")}）｜A2A $a2a（兼容 ${a2aSupported.joinToString("/")}）｜服务端 $serverVersion"
}

object ProtocolCompatibility {

    const val MCP_PROTOCOL_VERSION = "2026-07-28"
    const val MCP_PREVIOUS_VERSION = "2024-11-05"
    val MCP_SUPPORTED: List<String> = listOf(MCP_PROTOCOL_VERSION, MCP_PREVIOUS_VERSION)

    const val A2A_PROTOCOL_VERSION = "1.0.1"
    val A2A_SUPPORTED: List<String> = listOf("1.0.1", "1.0.0", "0.3.0", "0.2.0")

    /** 全仓唯一版本源：直接取 BuildConfig，杜绝与 App 版本号漂移。 */
    val SERVER_VERSION: String = com.shadow.allthings.BuildConfig.VERSION_NAME

    fun negotiateMcp(requested: String?): String {
        val value = requested?.trim().orEmpty()
        return if (value in MCP_SUPPORTED) value else MCP_PROTOCOL_VERSION
    }

    fun negotiateA2a(requested: String?): String {
        val value = requested?.trim().orEmpty()
        return if (value in A2A_SUPPORTED) value else A2A_PROTOCOL_VERSION
    }

    fun versions(): ProtocolVersions = ProtocolVersions(
        mcp = MCP_PROTOCOL_VERSION,
        mcpSupported = MCP_SUPPORTED,
        a2a = A2A_PROTOCOL_VERSION,
        a2aSupported = A2A_SUPPORTED,
        serverVersion = SERVER_VERSION
    )

    fun summary(): String = versions().summary()

    fun selfCheck(): Boolean =
        negotiateMcp(MCP_PROTOCOL_VERSION) == MCP_PROTOCOL_VERSION &&
            negotiateMcp(MCP_PREVIOUS_VERSION) == MCP_PREVIOUS_VERSION &&
            negotiateMcp("未知版本") == MCP_PROTOCOL_VERSION &&
            negotiateA2a(A2A_PROTOCOL_VERSION) == A2A_PROTOCOL_VERSION &&
            negotiateA2a("1.0.0") == "1.0.0" &&
            negotiateA2a("未知版本") == A2A_PROTOCOL_VERSION
}
