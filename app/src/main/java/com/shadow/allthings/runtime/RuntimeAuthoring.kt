package com.shadow.allthings.runtime

import com.shadow.allthings.embodiment.EmbodimentSafety
import org.json.JSONArray
import org.json.JSONObject

data class SkillStep(
    val action: String,
    val target: String = "",
    val value: String = "",
    val expect: String = ""
)

data class SkillTemplate(
    val id: String,
    val name: String,
    val description: String = "",
    val steps: List<SkillStep>,
    val params: Set<String> = emptySet(),
    val tags: Set<String> = emptySet()
) {
    fun validate(): String? = when {
        id.isBlank() || name.isBlank() -> "技能 id/name 不能为空"
        steps.isEmpty() -> "技能步骤不能为空"
        steps.any { it.action.isBlank() } -> "存在空动作步骤"
        else -> null
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("name", name); put("description", description)
        put("steps", JSONArray().apply {
            steps.forEach { s ->
                put(JSONObject().apply {
                    put("action", s.action); put("target", s.target)
                    put("value", s.value); put("expect", s.expect)
                })
            }
        })
        put("params", JSONArray(params.toList()))
        put("tags", JSONArray(tags.toList()))
    }
}

enum class DeviceProtocol(val label: String) {
    HTTP("HTTP"), WEBSOCKET("WebSocket"), MQTT("MQTT"), SSH("SSH"),
    BLUETOOTH_HID("蓝牙HID"), INFRARED("红外")
}

data class DeviceTemplate(
    val id: String,
    val name: String,
    val protocol: DeviceProtocol,
    val config: Map<String, String> = emptyMap(),
    val parameters: Map<String, String> = emptyMap(),
    val description: String = ""
) {
    fun validate(): String? {
        if (id.isBlank() || name.isBlank()) return "设备 id/name 不能为空"
        fun need(key: String): String? = if (config[key].isNullOrBlank()) "协议 ${protocol.label} 缺少参数：$key" else null
        return when (protocol) {
            DeviceProtocol.HTTP -> need("url") ?: if (config["method"].isNullOrBlank()) "HTTP 缺少 method" else null
            DeviceProtocol.WEBSOCKET -> need("url")
            DeviceProtocol.MQTT -> need("broker") ?: need("topic")
            DeviceProtocol.SSH -> need("host") ?: need("command")
            DeviceProtocol.BLUETOOTH_HID -> need("text")
            DeviceProtocol.INFRARED -> {
                val freq = config["frequencyHz"]?.toIntOrNull()
                if (freq == null || freq !in 20_000..60_000) "红外频率需在 20kHz-60kHz"
                else if (config["pattern"].isNullOrBlank() && config["protocol"].isNullOrBlank()) "红外模板需要 pattern 或协议编码参数"
                else null
            }
        }
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("name", name); put("protocol", protocol.name); put("description", description)
        put("config", JSONObject(config)); put("parameters", JSONObject(parameters))
    }
}

class SkillTemplateStore {
    private val items = LinkedHashMap<String, SkillTemplate>()
    fun upsert(skill: SkillTemplate): Result<SkillTemplate> {
        skill.validate()?.let { return Result.failure(IllegalArgumentException(it)) }
        items[skill.id] = skill
        return Result.success(skill)
    }
    fun get(idOrName: String): SkillTemplate? = items[idOrName] ?: items.values.firstOrNull { it.name == idOrName }
    fun delete(idOrName: String): Boolean {
        val target = get(idOrName) ?: return false
        return items.remove(target.id) != null
    }
    fun all(): List<SkillTemplate> = items.values.toList()
    fun exportJson(): String = JSONArray().apply { items.values.forEach { put(it.toJson()) } }.toString()
    fun importJson(json: String): Result<Int> = runCatching {
        val arr = JSONArray(json)
        var n = 0
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val steps = o.optJSONArray("steps") ?: throw IllegalArgumentException("技能缺少 steps")
            val list = ArrayList<SkillStep>()
            for (j in 0 until steps.length()) {
                val s = steps.getJSONObject(j)
                list.add(SkillStep(s.optString("action"), s.optString("target"), s.optString("value"), s.optString("expect")))
            }
            val params = o.optJSONArray("params")?.let { a -> (0 until a.length()).map { a.optString(it) }.toSet() }.orEmpty()
            val tags = o.optJSONArray("tags")?.let { a -> (0 until a.length()).map { a.optString(it) }.toSet() }.orEmpty()
            val skill = SkillTemplate(o.optString("id"), o.optString("name"), o.optString("description"), list, params, tags)
            skill.validate()?.let { throw IllegalArgumentException(it) }
            items[skill.id] = skill
            n++
        }
        n
    }
}

class DeviceTemplateStore {
    private val items = LinkedHashMap<String, DeviceTemplate>()
    fun upsert(template: DeviceTemplate): Result<DeviceTemplate> {
        template.validate()?.let { return Result.failure(IllegalArgumentException(it)) }
        items[template.id] = template
        return Result.success(template)
    }
    fun get(idOrName: String): DeviceTemplate? = items[idOrName] ?: items.values.firstOrNull { it.name == idOrName }
    fun delete(idOrName: String): Boolean {
        val t = get(idOrName) ?: return false
        return items.remove(t.id) != null
    }
    fun all(): List<DeviceTemplate> = items.values.toList()
    fun exportJson(): String = JSONArray().apply { items.values.forEach { put(it.toJson()) } }.toString()
    fun importJson(json: String): Result<Int> = runCatching {
        val arr = JSONArray(json)
        var n = 0
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val protocol = DeviceProtocol.entries.firstOrNull { it.name.equals(o.optString("protocol"), true) }
                ?: throw IllegalArgumentException("未知协议：${o.optString("protocol")}")
            val cfg = o.optJSONObject("config")
            val config = HashMap<String, String>()
            if (cfg != null) for (k in cfg.keys()) config[k] = cfg.optString(k)
            val paramsObj = o.optJSONObject("parameters")
            val parameters = HashMap<String, String>()
            if (paramsObj != null) for (k in paramsObj.keys()) parameters[k] = paramsObj.optString(k)
            val tpl = DeviceTemplate(o.optString("id"), o.optString("name"), protocol, config, parameters, o.optString("description"))
            tpl.validate()?.let { throw IllegalArgumentException(it) }
            items[tpl.id] = tpl
            n++
        }
        n
    }
}

sealed class AuthoringResult {
    data class Clarify(val question: String) : AuthoringResult()
    data class Done(val message: String, val skill: SkillTemplate? = null, val device: DeviceTemplate? = null) : AuthoringResult()
}

/** 自然语言口述技能/设备模板：纯规则解析、缺参一句反问、支持增改删列测。 */
object NaturalSkillAuthoring {

    fun parse(input: String, skills: SkillTemplateStore? = null, devices: DeviceTemplateStore? = null, now: Long = System.currentTimeMillis()): AuthoringResult {
        val text = input.trim()
        if (text.isBlank()) return AuthoringResult.Clarify("要新建还是修改什么？")
        val lower = text.lowercase()

        // 列表
        if ((lower.contains("列出") || lower.contains("有哪些")) && (lower.contains("技能") || lower.contains("设备") || lower.contains("模板"))) {
            val s = skills?.all()?.joinToString("、") { it.name }.orEmpty()
            val d = devices?.all()?.joinToString("、") { it.name }.orEmpty()
            return AuthoringResult.Done("技能：${s.ifBlank { "无" }}；设备：${d.ifBlank { "无" }}")
        }
        // 删除
        if (lower.contains("删除")) {
            val name = extractAfter(text, listOf("删除技能", "删除设备", "删除模板", "删除"))
            if (name.isBlank()) return AuthoringResult.Clarify("要删除哪个？")
            if (lower.contains("设备") || lower.contains("模板")) {
                val ok = devices?.delete(name) == true
                return AuthoringResult.Done(if (ok) "已删除设备模板：$name" else "未找到设备模板：$name")
            }
            val ok = skills?.delete(name) == true
            return AuthoringResult.Done(if (ok) "已删除技能：$name" else "未找到技能：$name")
        }
        // 测试
        if (lower.contains("测试技能") || lower.contains("测试设备") || lower.contains("测试模板")) {
            val isDevice = lower.contains("设备") || lower.contains("模板")
            val name = extractAfter(text, listOf("测试技能", "测试设备", "测试模板"))
            if (name.isBlank()) return AuthoringResult.Clarify(if (isDevice) "测试哪个设备模板？" else "测试哪个技能？")
            if (isDevice) {
                val tpl = devices?.get(name) ?: return AuthoringResult.Done("未找到设备模板：$name")
                val err = tpl.validate()
                return if (err == null) AuthoringResult.Done("设备模板校验通过：${tpl.name}（${tpl.protocol.label}）", device = tpl)
                else AuthoringResult.Clarify("模板不可用：$err")
            }
            val skill = skills?.get(name) ?: return AuthoringResult.Done("未找到技能：$name")
            val err = skill.validate()
            return if (err == null) AuthoringResult.Done("技能校验通过：${skill.name}（${skill.steps.size} 步）", skill = skill)
            else AuthoringResult.Clarify("技能不可用：$err")
        }
        // 设备模板（若明确是新建/修改技能，即使步骤里提到设备也按技能处理）
        val explicitSkill = lower.contains("新建技能") || lower.contains("创建技能") ||
            lower.contains("修改技能") || lower.contains("更新技能")
        val deviceHints = lower.contains("设备") || lower.contains("模板") ||
            lower.contains("新建http") || lower.contains("webhook")
        if (!explicitSkill && deviceHints) {
            return parseDevice(text, devices)
        }
        // 技能卡
        if (lower.contains("技能")) {
            val modify = lower.contains("修改") || lower.contains("更新") || lower.contains("改成")
            val name = extractAfter(text, listOf("新建技能", "创建技能", "修改技能", "更新技能", "技能"))
                .substringBefore("：").substringBefore(":").trim()
                .ifBlank { "口述技能_${now % 100000}" }
            val body = text.substringAfter("：", text.substringAfter(":", text))
            val steps = parseSteps(body)
            if (steps.isEmpty()) return AuthoringResult.Clarify("这个技能要做哪几步？比如“打开设置，点击WLAN”")
            val existing = skills?.get(name)
            val skill = SkillTemplate(
                id = existing?.id ?: "skill-${name.hashCode().toUInt()}",
                name = name,
                description = if (modify) "口述修改" else "口述新建",
                steps = steps
            )
            val saved = skills?.upsert(skill)
            if (saved?.isFailure == true) return AuthoringResult.Clarify(saved.exceptionOrNull()?.message ?: "技能保存失败")
            return AuthoringResult.Done("已${if (modify) "修改" else "新建"}技能：$name（${steps.size} 步）", skill = skill)
        }
        return AuthoringResult.Clarify("要新建/修改/删除/测试技能还是设备模板？")
    }

    private fun parseSteps(body: String): List<SkillStep> {
        val clauses = body.split(Regex("(?:然后|接着|随后|再|，|,|；|;|。)\\s*")).map { it.trim() }.filter { it.isNotBlank() }
        val out = ArrayList<SkillStep>()
        for (c in clauses) {
            when {
                c.startsWith("打开") -> out.add(SkillStep("OPEN_APP", c.removePrefix("打开").trim()))
                c.startsWith("点击") || c.startsWith("点") -> out.add(SkillStep("TAP_TEXT", c.removePrefix("点击").removePrefix("点").trim()))
                c.startsWith("输入") -> out.add(SkillStep("INPUT_TEXT", value = c.removePrefix("输入").trim()))
                c.startsWith("等待") -> out.add(SkillStep("WAIT", value = c.removePrefix("等待").trim()))
                c.contains("读屏") || c.contains("朗读") -> out.add(SkillStep("READ_SCREEN", target = c))
                c.startsWith("发送") || c.contains("发消息") -> out.add(SkillStep("CHAT", target = c.removePrefix("发送").trim()))
                c.startsWith("请求") || c.startsWith("HTTP") || c.startsWith("http") -> out.add(SkillStep("HTTP", target = c.substringAfter("请求").substringAfter("HTTP").substringAfter("http").trim()))
                else -> out.add(SkillStep("CUSTOM", target = c))
            }
        }
        return out
    }

    private fun parseDevice(text: String, devices: DeviceTemplateStore?): AuthoringResult {
        val lower = text.lowercase()
        val protocol = when {
            lower.contains("http") || lower.contains("webhook") -> DeviceProtocol.HTTP
            lower.contains("websocket") || lower.contains("ws://") || lower.contains("wss://") -> DeviceProtocol.WEBSOCKET
            lower.contains("mqtt") -> DeviceProtocol.MQTT
            lower.contains("ssh") -> DeviceProtocol.SSH
            lower.contains("hid") || lower.contains("蓝牙键鼠") -> DeviceProtocol.BLUETOOTH_HID
            lower.contains("红外") || lower.contains("ir") -> DeviceProtocol.INFRARED
            else -> return AuthoringResult.Clarify("要用哪种协议：HTTP/WebSocket/MQTT/SSH/蓝牙HID/红外？")
        }
        val name = Regex("(?:名字|名称|叫|名为)\\s*[:：=]?\\s*([^\\s，,；;]+)").find(text)?.groupValues?.get(1)
            ?: Regex("(?:设备|模板)\\s*[:：]\\s*([^\\s，,；;]+)").find(text)?.groupValues?.get(1)
            ?: return AuthoringResult.Clarify("这个设备叫什么名字？")
        val config = HashMap<String, String>()
        val url = Regex("(https?://[^\\s，,；;]+)").find(text)?.groupValues?.get(1)
        val wsUrl = Regex("(wss?://[^\\s，,；;]+)").find(text)?.groupValues?.get(1)
        val method = Regex("(?:方法|method)\\s*[:：=]?\\s*(GET|POST|PUT|DELETE)", RegexOption.IGNORE_CASE).find(text)?.groupValues?.get(1)
        val broker = Regex("(?:broker|服务器)\\s*[:：=]?\\s*([^\\s，,；;]+)").find(text)?.groupValues?.get(1)
        val topic = Regex("(?:topic|主题)\\s*[:：=]?\\s*([^\\s，,；;]+)").find(text)?.groupValues?.get(1)
        val host = Regex("(?:host|主机|地址)\\s*[:：=]?\\s*([^\\s，,；;]+)").find(text)?.groupValues?.get(1)
        val command = Regex("(?:命令|command)\\s*[:：=]?\\s*(.+?)(?:$|[；;])").find(text)?.groupValues?.get(1)?.trim()
        val hidText = Regex("(?:文本|text|按键)\\s*[:：=]?\\s*([^；;]+)").find(text)?.groupValues?.get(1)?.trim()
        val freq = Regex("(\\d{5})\\s*(?:hz)?", RegexOption.IGNORE_CASE).find(text)?.groupValues?.get(1)
        val pattern = Regex("(?:pattern|脉冲)\\s*[:：=]?\\s*([0-9,，\\s]+)").find(text)?.groupValues?.get(1)?.trim()
        when (protocol) {
            DeviceProtocol.HTTP -> {
                url?.let { config["url"] = it }
                config["method"] = (method ?: "GET").uppercase()
                if (config["url"].isNullOrBlank()) return AuthoringResult.Clarify("HTTP 设备需要地址 url")
            }
            DeviceProtocol.WEBSOCKET -> {
                wsUrl?.let { config["url"] = it }
                if (config["url"].isNullOrBlank()) return AuthoringResult.Clarify("WebSocket 需要 wss:// 或 ws:// 地址")
            }
            DeviceProtocol.MQTT -> {
                broker?.let { config["broker"] = it }
                topic?.let { config["topic"] = it }
                if (config["broker"].isNullOrBlank() || config["topic"].isNullOrBlank()) return AuthoringResult.Clarify("MQTT 需要 broker 和 topic")
            }
            DeviceProtocol.SSH -> {
                host?.let { config["host"] = it }
                command?.let { config["command"] = it }
                if (config["host"].isNullOrBlank() || config["command"].isNullOrBlank()) return AuthoringResult.Clarify("SSH 需要 host 和命令")
            }
            DeviceProtocol.BLUETOOTH_HID -> {
                hidText?.let { config["text"] = it }
                if (config["text"].isNullOrBlank()) return AuthoringResult.Clarify("蓝牙 HID 需要要发送的文本")
            }
            DeviceProtocol.INFRARED -> {
                config["frequencyHz"] = freq ?: "38000"
                if (!pattern.isNullOrBlank()) config["pattern"] = pattern.replace("，", ",").replace(" ", "")
                if (config["pattern"].isNullOrBlank()) config["protocol"] = "NEC"
            }
        }
        val tpl = DeviceTemplate(
            id = "dev-${name.hashCode().toUInt()}",
            name = name,
            protocol = protocol,
            config = config,
            description = "口述运行时模板"
        )
        tpl.validate()?.let { return AuthoringResult.Clarify(it) }
        val saved = devices?.upsert(tpl)
        if (saved?.isFailure == true) return AuthoringResult.Clarify(saved.exceptionOrNull()?.message ?: "设备模板保存失败")
        return AuthoringResult.Done("已保存设备模板：$name（${protocol.label}）", device = tpl)
    }

    private fun extractAfter(text: String, prefixes: List<String>): String {
        for (p in prefixes) {
            if (text.startsWith(p)) return text.removePrefix(p).trim()
            val idx = text.indexOf(p)
            if (idx >= 0) return text.substring(idx + p.length).trim()
        }
        return text
    }
}

data class RuntimeOutcome(val ok: Boolean, val detail: String, val verified: Boolean = false)

class RuntimeAdapterRegistry {
    private val handlers = LinkedHashMap<DeviceProtocol, (DeviceTemplate, Map<String, String>, Boolean) -> RuntimeOutcome>()

    fun register(protocol: DeviceProtocol, handler: (DeviceTemplate, Map<String, String>, Boolean) -> RuntimeOutcome) {
        handlers[protocol] = handler
    }

    fun execute(template: DeviceTemplate, params: Map<String, String> = emptyMap(), confirmed: Boolean = false): RuntimeOutcome {
        template.validate()?.let { return RuntimeOutcome(false, it) }
        val commandText = (template.config.values + params.values).joinToString(" ")
        if (EmbodimentSafety.requiresConfirm(commandText) && !confirmed) {
            return RuntimeOutcome(false, "涉及高危红线，需要二次确认：${EmbodimentSafety.describe(EmbodimentSafety.classify(commandText))}")
        }
        val missing = template.parameters.keys.filter { k -> params[k].isNullOrBlank() && template.config[k].isNullOrBlank() }
        if (missing.isNotEmpty()) return RuntimeOutcome(false, "缺少参数：${missing.joinToString("、")}")
        val h = handlers[template.protocol] ?: return RuntimeOutcome(false, "未注册 ${template.protocol.label} 运行时适配器")
        return runCatching { h(template, params, confirmed) }.getOrElse { RuntimeOutcome(false, "适配器执行失败：${it.message}") }
    }
}
