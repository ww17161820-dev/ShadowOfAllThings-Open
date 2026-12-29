package com.shadow.allthings.care

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 主动关怀记忆引擎：把「谁在、什么表情、说了什么、什么时候」记成本地时间线，
 * 用于免提会话里主动打招呼，不联网、不外传。
 */
object CareMemory {

    private const val PREFS = "shadow_care"
    private const val KEY = "events"
    private const val MAX = 200

    data class Event(val at: Long, val type: String, val text: String)

    fun remember(context: Context, type: String, text: String) {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CareMemory") {
            val array = JSONArray(
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "[]")
            )
            array.put(
                JSONObject()
                    .put("at", System.currentTimeMillis())
                    .put("type", type)
                    .put("text", text.take(120))
            )
            val trimmed = JSONArray()
            val start = (array.length() - MAX).coerceAtLeast(0)
            for (i in start until array.length()) trimmed.put(array.get(i))
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY, trimmed.toString()).apply()
        }
    }

    fun recent(context: Context, limit: Int = 20): List<Event> = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CareMemory") {
        val array = JSONArray(
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "[]")
        )
        val out = ArrayList<Event>()
        val start = (array.length() - limit).coerceAtLeast(0)
        for (i in array.length() - 1 downTo start) {
            val item = array.getJSONObject(i)
            out.add(
                Event(
                    item.optLong("at"),
                    item.optString("type"),
                    item.optString("text")
                )
            )
        }
        out
    }.getOrDefault(emptyList())

    fun summary(context: Context): String {
        val events = recent(context, 5)
        if (events.isEmpty()) return "还没有关怀记录"
        return events.joinToString("；") { "${it.type}·${it.text}" }
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY).apply()
    }
}
