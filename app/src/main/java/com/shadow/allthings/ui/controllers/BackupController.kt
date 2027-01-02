package com.shadow.allthings.ui.controllers

import android.content.ContentValues
import com.shadow.allthings.BuildConfig
import com.shadow.allthings.core.ShadowRuntime
import com.shadow.allthings.core.CapabilityGuard
import com.shadow.allthings.core.CapabilityRegistry
import com.shadow.allthings.diagnostics.ErrorCenter
import com.shadow.allthings.runtime.AuditFlow
import com.shadow.allthings.runtime.BackupCenter
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 本地加密备份导出/导入恢复中心：纯本地文件，零服务器费用。
 * 载荷包含聊天、技能、错题、工作流、能力开关与常用设置；使用 [BackupCenter] 口令派生加密。
 */
@Singleton
class BackupController @Inject constructor(
    private val runtime: ShadowRuntime
) {

    companion object {
        const val BACKUP_DIR = "backups"
    }

    fun buildPayload(): String {
        val root = JSONObject()
            .put("app", "shadow-of-all-things")
            .put("versionCode", BuildConfig.VERSION_CODE)
            .put("versionName", BuildConfig.VERSION_NAME)
            .put("exportedAt", System.currentTimeMillis())
        if (!runtime.ready) return root.toString()

        val chats = JSONArray()
        ErrorCenter.runCatching("BackupController") {
            runtime.chats.recent(500).forEach { m ->
                if (m.id > 0) {
                    chats.put(JSONObject().put("role", m.role).put("content", m.content).put("ts", m.ts))
                }
            }
        }
        root.put("chats", chats)

        val skills = JSONArray()
        ErrorCenter.runCatching("BackupController") {
            runtime.memory.skills().forEach { s ->
                skills.put(JSONObject()
                    .put("name", s.name).put("goal", s.goal)
                    .put("keywords", JSONArray(s.keywords))
                    .put("steps", s.steps)
                    .put("successCount", s.successCount).put("failCount", s.failCount).put("avgMs", s.avgMs))
            }
        }
        root.put("skills", skills)

        val mistakes = JSONArray()
        ErrorCenter.runCatching("BackupController") {
            runtime.memory.mistakes().forEach { m ->
                mistakes.put(JSONObject().put("goal", m.goal).put("reason", m.reason).put("steps", m.steps))
            }
        }
        root.put("mistakes", mistakes)

        val workflows = JSONArray()
        ErrorCenter.runCatching("BackupController") {
            runtime.workflows.all().forEach { w ->
                workflows.put(JSONObject()
                    .put("name", w.name).put("trigger", w.trigger).put("steps", w.steps).put("enabled", w.enabled))
            }
        }
        root.put("workflows", workflows)

        val caps = JSONObject()
        ErrorCenter.runCatching("BackupController") {
            CapabilityRegistry.all.forEach { card ->
                caps.put(card.id, runtime.settings.capabilityEnabled(card.id, card.defaultOn))
            }
        }
        root.put("capabilities", caps)

        val settings = JSONObject()
        ErrorCenter.runCatching("BackupController") {
            settings
                .put("voiceEnabled", runtime.settings.voiceEnabled)
                .put("swarmEnabled", runtime.settings.swarmEnabled)
                .put("autoSkillLearn", runtime.settings.autoSkillLearn)
                .put("speechRate", runtime.settings.speechRate.toDouble())
                .put("humanMotion", runtime.settings.humanMotion)
                .put("imeClipboardWatch", runtime.settings.imeClipboardWatch)
                .put("preferOfflineModel", runtime.settings.preferOfflineModel)
                .put("privateMode", runtime.settings.privateMode)
        }
        root.put("settings", settings)
        return root.toString()
    }

    fun exportEncrypted(passphrase: String): String = BackupCenter.export(buildPayload(), passphrase)

    /** 解密并恢复；返回可读摘要（绝不静默吞掉错误）。 */
    fun restoreFromEncrypted(token: String, passphrase: String): String {
        val payload = BackupCenter.import(token, passphrase)
            ?: return "❌ 备份口令错误或文件已损坏/被篡改，未做任何修改"
        if (!runtime.ready) return "❌ 核心存储未就绪，无法恢复"
        val root = ErrorCenter.runCatching("BackupController") { JSONObject(payload) }.getOrNull()
            ?: return "❌ 备份内容不是合法 JSON"
        var chats = 0; var skills = 0; var mistakes = 0; var workflows = 0; var caps = 0
        ErrorCenter.runCatching("BackupController") {
            val arr = root.optJSONArray("chats") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val content = o.optString("content")
                if (content.isBlank()) continue
                runtime.db.insert("messages", ContentValues().apply {
                    put("role", o.optString("role", "user"))
                    put("content", content)
                    put("ts", o.optLong("ts", System.currentTimeMillis()))
                })
                chats++
            }
            val sArr = root.optJSONArray("skills") ?: JSONArray()
            for (i in 0 until sArr.length()) {
                val o = sArr.optJSONObject(i) ?: continue
                val name = o.optString("name"); val steps = o.optString("steps")
                if (name.isBlank() || steps.isBlank()) continue
                val kws = o.optJSONArray("keywords")
                val kwList = ArrayList<String>()
                if (kws != null) for (j in 0 until kws.length()) kwList.add(kws.optString(j))
                runtime.memory.saveSkill(
                    name, o.optString("goal"), kwList, steps,
                    o.optInt("successCount", 0), o.optInt("failCount", 0), o.optLong("avgMs", 0L)
                )
                skills++
            }
            val mArr = root.optJSONArray("mistakes") ?: JSONArray()
            for (i in 0 until mArr.length()) {
                val o = mArr.optJSONObject(i) ?: continue
                val goal = o.optString("goal")
                if (goal.isBlank()) continue
                runtime.memory.recordMistake(goal, o.optString("reason"), o.optString("steps"))
                mistakes++
            }
            val wArr = root.optJSONArray("workflows") ?: JSONArray()
            val existing = runtime.workflows.all().map { it.name }.toSet()
            for (i in 0 until wArr.length()) {
                val o = wArr.optJSONObject(i) ?: continue
                val name = o.optString("name")
                if (name.isBlank() || name in existing) continue
                runtime.workflows.save(name, o.optString("trigger"), o.optString("steps"), o.optBoolean("enabled", true))
                workflows++
            }
            val capObj = root.optJSONObject("capabilities")
            if (capObj != null) {
                capObj.keys().forEach { id ->
                    val on = capObj.optBoolean(id)
                    runtime.settings.setCapabilityEnabled(id, on)
                    CapabilityGuard.set(id, on)
                    caps++
                }
            }
            val s = root.optJSONObject("settings")
            if (s != null) {
                runtime.settings.voiceEnabled = s.optBoolean("voiceEnabled", runtime.settings.voiceEnabled)
                runtime.settings.swarmEnabled = s.optBoolean("swarmEnabled", runtime.settings.swarmEnabled)
                runtime.settings.autoSkillLearn = s.optBoolean("autoSkillLearn", runtime.settings.autoSkillLearn)
                runtime.settings.speechRate = s.optDouble("speechRate", runtime.settings.speechRate.toDouble()).toFloat()
                runtime.settings.humanMotion = s.optBoolean("humanMotion", runtime.settings.humanMotion)
                runtime.settings.imeClipboardWatch = s.optBoolean("imeClipboardWatch", runtime.settings.imeClipboardWatch)
                runtime.settings.preferOfflineModel = s.optBoolean("preferOfflineModel", runtime.settings.preferOfflineModel)
                runtime.settings.privateMode = s.optBoolean("privateMode", runtime.settings.privateMode)
            }
        }.onFailure { return "❌ 恢复中断：${it.message}" }
        val summary = "✅ 恢复完成：聊天 $chats 条 · 技能 $skills 张 · 错题 $mistakes 条 · 工作流 $workflows 条 · 能力开关 $caps 项"
        AuditFlow.record("backup", "导入恢复", summary)
        return summary
    }
}
