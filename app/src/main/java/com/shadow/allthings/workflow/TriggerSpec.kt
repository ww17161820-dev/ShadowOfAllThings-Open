package com.shadow.allthings.workflow

/**
 * 工作流触发条件：排程 + 可选前置条件。
 *
 * trigger 示例：
 *   daily:08:00
 *   daily:08:00|net=online|battery>=30
 *   interval:30|screen=微信|charging=on
 *
 * 2.1.1 P1-18：**fail-closed** 解析。
 * 任何非法格式、未知键、越界数值、尾随垃圾（battery>=abc / battery>=1000 / net=foo /
 * time=25:99 / unknown=1）都生成 INVALID 条件，评估时直接判 sat=false，
 * 绝不再静默丢弃导致「条件被吞掉、工作流无脑执行」。
 */
data class TriggerSpec(
    val schedule: String,
    val conditions: List<Condition> = emptyList()
) {

    data class Condition(val kind: Kind, val op: String, val value: String) {
        fun describe(): String = when (kind) {
            Kind.NET -> "网络=${if (value == "online") "在线" else "离线"}"
            Kind.BATTERY -> "电量$op$value%"
            Kind.CHARGING -> "充电=${if (value == "on") "是" else "否"}"
            Kind.SCREEN -> "画面含「$value」"
            Kind.APP -> "前台应用=$value"
            Kind.NOTIFY -> "通知含「$value」"
            Kind.TIME -> "时刻=$value"
            Kind.INVALID, Kind.UNKNOWN -> "非法条件「$value」"
        }
    }

    enum class Kind { NET, BATTERY, CHARGING, SCREEN, APP, NOTIFY, TIME, INVALID, UNKNOWN }

    fun summary(): String = buildString {
        append(
            when {
                schedule.startsWith("daily:") -> "每天 ${schedule.removePrefix("daily:")}"
                schedule.startsWith("interval:") -> "每 ${schedule.removePrefix("interval:")} 分钟"
                schedule == "manual" || schedule.isBlank() -> "手动触发"
                else -> schedule
            }
        )
        if (conditions.isNotEmpty()) {
            append(" · 且 ").append(conditions.joinToString("、") { it.describe() })
        }
    }

    companion object {

        private val conditionKey = "(?=\\s*(?:net|charging|battery|screen|notify|app|time)\\s*[=<>])"

        fun parse(raw: String): TriggerSpec {
            val parts = raw.split(Regex("\\|$conditionKey")).map { it.trim() }.filter { it.isNotEmpty() }
            if (parts.isEmpty()) return TriggerSpec("manual")
            // 2.1.1：允许省略排程（例如只有 screen=A|B）——首段本身就是条件时按手动触发处理
            val first = parts.first()
            val startsWithCondition =
                Regex("^(net|charging|battery|screen|notify|app|time)\\s*[=<>]", RegexOption.IGNORE_CASE)
                    .containsMatchIn(first)
            val schedule = if (startsWithCondition) "manual" else first
            val conditions = ArrayList<Condition>()
            // 2.1.1：排程严格校验，非法时间 / 0 间隔直接落 INVALID，评估必然 false
            if (!startsWithCondition) {
                when {
                    schedule.startsWith("daily:") -> {
                        val t = schedule.removePrefix("daily:").trim()
                        if (normalizeTime(t) == null) {
                            conditions.add(Condition(Kind.INVALID, "schedule", schedule))
                        }
                    }
                    schedule.startsWith("interval:") -> {
                        val n = schedule.removePrefix("interval:").trim().toIntOrNull()
                        if (n == null || n < 1) conditions.add(Condition(Kind.INVALID, "schedule", schedule))
                    }
                    schedule == "manual" || schedule.isBlank() -> Unit
                    else -> conditions.add(Condition(Kind.INVALID, "schedule", schedule))
                }
            }
            val tokens = if (startsWithCondition) parts else parts.drop(1)
            tokens.forEach { token -> conditions.add(parseCondition(token)) }
            return TriggerSpec(schedule, conditions)
        }

        private fun invalid(token: String, op: String = "invalid") =
            Condition(Kind.INVALID, op, token)

        private fun parseCondition(token: String): Condition {
            val lower = token.trim()
            if (lower.isEmpty()) return invalid(token)
            // 严格整词匹配：尾随垃圾（battery>=30元 / net=foo / time=25:99）一律 INVALID
            val net = Regex("^net\\s*=\\s*(online|offline)$", RegexOption.IGNORE_CASE).find(lower)
            if (lower.startsWith("net", ignoreCase = true)) {
                return net?.let { Condition(Kind.NET, "=", it.groupValues[1].lowercase()) } ?: invalid(token, "net")
            }
            val charging = Regex("^charging\\s*=\\s*(on|off)$", RegexOption.IGNORE_CASE).find(lower)
            if (lower.startsWith("charging", ignoreCase = true)) {
                return charging?.let { Condition(Kind.CHARGING, "=", it.groupValues[1].lowercase()) } ?: invalid(token, "charging")
            }
            if (lower.startsWith("battery", ignoreCase = true)) {
                val match = Regex("^battery\\s*(>=|<=|>|<)\\s*(\\d{1,3})$", RegexOption.IGNORE_CASE).find(lower)
                    ?: return invalid(token, "battery")
                val n = match.groupValues[2].toIntOrNull() ?: return invalid(token, "battery")
                if (n !in 0..100) return invalid(token, "battery")
                return Condition(Kind.BATTERY, match.groupValues[1], n.toString())
            }
            if (lower.startsWith("screen=", ignoreCase = true)) {
                val value = token.substringAfter('=').trim()
                if (value.isEmpty()) return invalid(token, "screen")
                return Condition(Kind.SCREEN, "=", value)
            }
            if (lower.startsWith("notify=", ignoreCase = true)) {
                val value = token.substringAfter('=').trim()
                if (value.isEmpty()) return invalid(token, "notify")
                return Condition(Kind.NOTIFY, "notify", value)
            }
            if (lower.startsWith("app=", ignoreCase = true)) {
                val value = token.substringAfter('=').trim()
                if (value.isEmpty()) return invalid(token, "app")
                return Condition(Kind.APP, "app", value)
            }
            if (lower.startsWith("time=", ignoreCase = true)) {
                val value = token.substringAfter('=').trim()
                val normalized = normalizeTime(value) ?: return invalid(token, "time")
                return Condition(Kind.TIME, "time", normalized)
            }
            // 未知键名 / 空键 / 其他任何写法：必须显式 INVALID，绝不丢弃
            return invalid(token)
        }

        /** 仅取排程部分，供闹钟计算下次触发时间。 */
        fun scheduleOf(raw: String): String =
            raw.substringBefore('|').trim().ifBlank { "manual" }

        /** 把 8:5 / 8:05 / 08:05 统一成 HH:mm，保证与 TIME_TICK 的 "HH:mm" 精确匹配。 */
        fun normalizeTime(value: String): String? {
            val v = value.trim()
            val parts = v.split(':')
            if (parts.size != 2) return null
            val h = parts[0].toIntOrNull() ?: return null
            val m = parts[1].toIntOrNull() ?: return null
            if (h !in 0..23 || m !in 0..59) return null
            return "%02d:%02d".format(h, m)
        }
    }
}
