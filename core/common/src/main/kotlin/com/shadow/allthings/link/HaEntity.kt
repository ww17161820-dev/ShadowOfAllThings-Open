package com.shadow.allthings.link

import org.json.JSONObject

/** Home Assistant 实体（REST 与 WebSocket 共用）。 */
data class HaEntity(
    val entityId: String,
    val name: String,
    val state: String,
    val unit: String = "",
    val icon: String = ""
) {
    val domain: String get() = entityId.substringBefore('.')
    val objectId: String get() = entityId.substringAfter('.', entityId)

    val active: Boolean
        get() = state in setOf("on", "open", "opening", "playing", "home", "heat", "cool", "unlocked")

    val controllable: Boolean
        get() = domain in CONTROLLABLE

    val readableState: String
        get() = when {
            unit.isNotBlank() -> "$state $unit"
            state == "unavailable" -> "不可用"
            state == "unknown" -> "未知"
            else -> state
        }

    /** 主操作：开/关/打开/关闭/执行。 */
    fun toggleService(): String? = when (domain) {
        "light", "switch", "fan", "input_boolean", "automation", "media_player" ->
            if (active) "turn_off" else "turn_on"
        "cover" -> if (active) "close_cover" else "open_cover"
        "scene", "script" -> "turn_on"
        "vacuum" -> if (active) "return_to_base" else "start"
        else -> null
    }

    fun actionLabel(): String = when (domain) {
        "scene" -> "执行场景"
        "script" -> "运行脚本"
        "automation" -> if (active) "停用" else "启用"
        else -> if (active) "关闭" else "打开"
    }

    companion object {
        val CONTROLLABLE = setOf(
            "light", "switch", "fan", "input_boolean", "cover",
            "scene", "script", "automation", "media_player", "vacuum"
        )

        fun from(json: JSONObject): HaEntity? {
            val id = json.optString("entity_id").ifBlank { return null }
            val attributes = json.optJSONObject("attributes")
            return HaEntity(
                entityId = id,
                name = attributes?.optString("friendly_name")?.takeIf { it.isNotBlank() }
                    ?: id.substringAfter('.'),
                state = json.optString("state", "unknown"),
                unit = attributes?.optString("unit_of_measurement").orEmpty(),
                icon = attributes?.optString("icon").orEmpty()
            )
        }
    }
}
