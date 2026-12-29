package com.shadow.allthings.assistant

import android.content.Context
import android.content.Intent
import android.provider.Settings

/** 一条助手对话。 */
data class AssistantMessage(val fromUser: Boolean, val text: String)

/**
 * 助手底座：口语清洗、同义词归一、内部功能注册表、系统设置页与应用拉起、知识库兜底。
 *
 * 只提供能力，不做路由决策——五级路由在 [OmniAssistantHub] 里。
 */
object AssistantCore {

    private class Skill(
        val label: String,
        val keywords: List<String>,
        val run: (String) -> String
    )

    /** 同义词归一：长词优先，避免「点一下」被拆成「点」+「一下」。 */
    private val SYNONYMS = listOf(
        "跳转到" to "打开",
        "跳到" to "打开",
        "点开" to "打开",
        "启动" to "打开",
        "进入" to "打开",
        "查询" to "搜索",
        "查一下" to "搜索",
        "搜一下" to "搜索",
        "找一下" to "搜索",
        "搜搜" to "搜索",
        "点一下" to "点击",
        "按一下" to "点击",
        "点按" to "点击",
        "轻触" to "点击"
    )

    /** 只剥句首的语气词，避免把「申请」拆成「申」。 */
    private val LEADING = listOf(
        "麻烦你", "麻烦", "请你", "请", "帮我", "帮忙", "给我", "能不能", "可不可以", "能否"
    )

    private val TRAILING = listOf(
        "谢谢你", "谢谢", "吧", "啊", "呀", "吗", "呢", "哈", "呗", "哦", "嘛"
    )

    private val INLINE = listOf("一下", "帮我", "麻烦")

    private val skills = ArrayList<Skill>()

    @Volatile
    private var appContext: Context? = null

    /** 第五级兜底：由界面绑到项目现有的 FTS5 七大知识库 / 对话百科检索。 */
    var knowledgeFallback: ((String) -> String?)? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    fun context(): Context? = appContext

    /** 注册内部功能。同 label 重复注册会覆盖，界面重建不会累积。 */
    fun registerSkill(label: String, keywords: List<String>, run: (String) -> String) {
        val normalized = keywords.map { normalize(it) }.filter { it.isNotBlank() }.distinct()
        if (normalized.isEmpty()) return
        synchronized(skills) {
            skills.removeAll { it.label == label }
            skills.add(Skill(label, normalized, run))
        }
    }

    fun skillLabels(): List<String> = synchronized(skills) { skills.map { it.label } }

    /** 命中注册的内部功能就直接执行，返回它的真实结果；没命中返回 null。 */
    fun runSkill(text: String): String? {
        // 明确在检索时不许内部功能截胡（"搜索 脚本模板" 要真的去搜）
        if (text.startsWith("搜索") || text.startsWith("查") || text.startsWith("找")) return null
        val skill = matchSkill(text) ?: return null
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AssistantCore") { skill.run(text) }.getOrElse { "「${skill.label}」执行异常：${it.message}" }
    }

    fun hasSkill(text: String): Boolean = matchSkill(text) != null

    private fun matchSkill(text: String): Skill? {
        var best: Skill? = null
        var bestLength = 0
        synchronized(skills) {
            skills.forEach { skill ->
                skill.keywords.forEach { keyword ->
                    if (keyword.length > bestLength && text.contains(keyword)) {
                        best = skill
                        bestLength = keyword.length
                    }
                }
            }
        }
        return best
    }

    /** 口语清洗 + 同义词归一。 */
    fun normalize(raw: String): String {
        var text = raw.trim()
        if (text.isEmpty()) return text

        text = text.replace(Regex("[，。！？、,.!?；;：:\"'“”‘’\\s]+"), " ").trim()

        SYNONYMS.forEach { (from, to) -> text = text.replace(from, to) }

        var changed = true
        var guard = 0
        while (changed && guard++ < 6) {
            changed = false
            val trimmed = text.trim()
            for (prefix in LEADING) {
                if (trimmed.startsWith(prefix) && trimmed.length > prefix.length) {
                    text = trimmed.removePrefix(prefix)
                    changed = true
                    break
                }
            }
            val now = text.trim()
            for (suffix in TRAILING) {
                if (now.endsWith(suffix) && now.length > suffix.length) {
                    text = now.removeSuffix(suffix)
                    changed = true
                    break
                }
            }
        }

        INLINE.forEach { text = text.replace(it, "") }

        return text.replace(Regex("\\s+"), " ").trim()
    }

    /** 系统设置页：只认无障碍 / Wi-Fi / 蓝牙 / 系统设置，其余不乱跳。 */
    fun openSystemPage(target: String): String? {
        val context = appContext ?: return null
        if (target.isBlank()) return null
        val action = when {
            target.contains("无障碍") || target.contains("辅助") -> Settings.ACTION_ACCESSIBILITY_SETTINGS
            target.contains("wifi", true) || target.contains("无线") || target.contains("网络") ->
                Settings.ACTION_WIFI_SETTINGS
            target.contains("蓝牙") -> Settings.ACTION_BLUETOOTH_SETTINGS
            target == "系统设置" || target == "设置" -> Settings.ACTION_SETTINGS
            else -> return null
        }
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AssistantCore") {
            context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            "已打开系统设置：$target"
        }.getOrNull()
    }

    /** 已装应用模糊匹配：先按应用名（相等/包含），再按包名，命中即拉起。 */
    fun launchApp(target: String): String? {
        val context = appContext ?: return null
        if (target.isBlank()) return null
        val pm = context.packageManager ?: return null
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val activities = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AssistantCore") { pm.queryIntentActivities(intent, 0) }.getOrDefault(emptyList())
        if (activities.isEmpty()) return null
        val lower = target.lowercase()

        fun labelOf(info: android.content.pm.ResolveInfo): String =
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AssistantCore") { info.loadLabel(pm).toString() }.getOrDefault("")

        val byLabel = activities.firstOrNull {
            val label = labelOf(it)
            label.isNotEmpty() && (label == target || label.contains(target) || label.lowercase().contains(lower))
        }
        val hit = byLabel ?: activities.firstOrNull {
            it.activityInfo?.packageName.orEmpty().lowercase().contains(lower)
        } ?: return null

        val packageName = hit.activityInfo?.packageName ?: return null
        val launch = pm.getLaunchIntentForPackage(packageName) ?: return null
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AssistantCore") {
            context.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            "已打开「${labelOf(hit).ifBlank { packageName }}」"
        }.getOrNull()
    }

    fun knowledge(query: String): String? {
        val fallback = knowledgeFallback ?: return null
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AssistantCore") { fallback(query) }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    fun reset() {
        synchronized(skills) { skills.clear() }
        knowledgeFallback = null
        appContext = null
    }
}
