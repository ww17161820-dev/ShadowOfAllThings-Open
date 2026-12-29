package com.shadow.allthings.memory

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 本地长期偏好记忆：从用户句子里提取「我叫 / 我喜欢 / 我习惯 / 我在…工作」等事实，
 * 作为助手回答的轻量上下文。全部存本机 SharedPreferences，不上传。
 */
object PreferenceMemory {

    private const val PREFS = "shadow_pref_mem"
    private const val KEY = "items"
    private const val MAX = 60

    data class Item(val key: String, val value: String, val at: Long)

    private val RULES = listOf(
        "我叫" to Regex("我叫([\\u4e00-\\u9fa5A-Za-z0-9]{1,10})"),
        "我喜欢" to Regex("我喜欢([^，。！？\\s]{1,16})"),
        "我习惯" to Regex("我习惯([^，。！？\\s]{1,16})"),
        "我在" to Regex("我在([^，。！？\\s]{1,12})(?:工作|上班|读书|上学)"),
        "我要" to Regex("我(?:每天|通常|一般)([^，。！？\\s]{1,16})")
    )

    /** 纯函数：从一句话里抽取一条偏好；抽不到返回 null。 */
    fun extract(text: String): Item? {
        val t = text.trim()
        if (t.length < 4) return null
        for ((key, regex) in RULES) {
            val match = regex.find(t) ?: continue
            val value = match.groupValues.getOrNull(1)?.trim().orEmpty()
            if (value.isEmpty()) continue
            // 「我喜欢」要保留动词，回答时更自然
            val display = if (key == "我叫") value else key + value
            return Item(key, display, System.currentTimeMillis())
        }
        return null
    }

    fun learn(context: Context, text: String): Item? {
        val item = extract(text) ?: return null
        val current = all(context).toMutableList()
        current.removeAll { it.key == item.key }
        current.add(0, item)
        save(context, current.take(MAX))
        return item
    }

    fun all(context: Context): List<Item> = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("PreferenceMemory") {
        val array = JSONArray(
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "[]")
        )
        (0 until array.length()).mapNotNull { index ->
            val obj = array.optJSONObject(index) ?: return@mapNotNull null
            Item(
                obj.optString("key"),
                obj.optString("value"),
                obj.optLong("at")
            )
        }
    }.getOrDefault(emptyList())

    /** 注入提示词的一句话摘要；没有记忆返回空串。 */
    fun hint(context: Context): String {
        val items = all(context).take(6)
        if (items.isEmpty()) return ""
        return "关于用户的已知信息：" + items.joinToString("；") { it.value } + "。回答时自然使用，不要生硬复述。"
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY).apply()
    }

    private fun save(context: Context, items: List<Item>) {
        val array = JSONArray()
        items.forEach {
            array.put(JSONObject().put("key", it.key).put("value", it.value).put("at", it.at))
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY, array.toString()).apply()
    }
}
