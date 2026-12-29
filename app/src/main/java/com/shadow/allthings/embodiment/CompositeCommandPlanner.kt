package com.shadow.allthings.embodiment

/** 安全红线严格限定为 3 类；其余常规操作一律不额外拦截。 */
enum class EmbodimentRisk(val label: String) {
    NONE("放行"),
    TRANSFER_PAYMENT("往外转账付款"),
    WIPE_DATABASE("清空数据库"),
    UNSIGNED_ACCESS("未签名强行接入底层")
}

object EmbodimentSafety {
    private val transfer = listOf("转账", "付款", "支付", "打款", "汇款", "往外转", "转给别人", "发红包", "提现", "转给")
    private val readOnlyPrefixes = listOf("查询", "查看", "查一下", "搜索")
    private val wipe = listOf(
        "清空数据库", "清库", "删库", "删除数据库", "清空所有数据", "清空全部数据",
        "清空所有记录", "drop database", "drop table", "truncate table", "删除全部数据库"
    )
    private val unsigned = listOf(
        "未签名", "绕过签名", "忽略签名", "跳过签名", "强行接入底层", "强制接入底层",
        "忽略指纹", "unsigned", "--no-verify", "allow-unsigned"
    )

    fun classify(text: String): EmbodimentRisk {
        val t = text.lowercase()
        if (t.isBlank()) return EmbodimentRisk.NONE
        // 只读查询（如“查询转账记录”）不触发资金确认，其余 3 类红线照常拦截
        if (readOnlyPrefixes.any { t.trim().startsWith(it) }) return EmbodimentRisk.NONE
        if (transfer.any { t.contains(it) }) return EmbodimentRisk.TRANSFER_PAYMENT
        if (wipe.any { t.contains(it) }) return EmbodimentRisk.WIPE_DATABASE
        if (unsigned.any { t.contains(it) }) return EmbodimentRisk.UNSIGNED_ACCESS
        return EmbodimentRisk.NONE
    }

    fun requiresConfirm(text: String): Boolean = classify(text) != EmbodimentRisk.NONE

    fun describe(risk: EmbodimentRisk): String = when (risk) {
        EmbodimentRisk.NONE -> "常规操作一路绿灯自动执行"
        EmbodimentRisk.TRANSFER_PAYMENT -> "涉及往外转账付款：展示详情并弹窗二次确认"
        EmbodimentRisk.WIPE_DATABASE -> "涉及清空数据库：展示详情并弹窗二次确认"
        EmbodimentRisk.UNSIGNED_ACCESS -> "涉及未签名强行接入底层：展示详情并弹窗二次确认"
    }
}

enum class CompositeActionKind(val label: String) {
    OPEN_APP("打开应用"),
    TAP("点击"),
    INPUT("输入"),
    READ_SCREEN("读屏/朗读"),
    OCR("OCR 识字"),
    IR("红外遥控"),
    NFC("NFC 触发"),
    BLUETOOTH_HID("蓝牙 HID 键鼠"),
    CROSS_DEVICE("跨端操控"),
    CALENDAR("写系统日历"),
    ALARM("设置闹钟/提醒"),
    TIMER("倒计时"),
    LOCATION("定位/围栏"),
    MESSAGE("发送消息"),
    SETTINGS("系统设置"),
    DISCIPLINE("学科引擎"),
    KNOWLEDGE("知识库"),
    UNKNOWN("通用处理")
}

data class CompositeStep(
    val index: Int,
    val raw: String,
    val kind: CompositeActionKind,
    val target: String = "",
    val value: String = "",
    val risk: EmbodimentRisk = EmbodimentRisk.NONE
) {
    val requiresConfirm: Boolean get() = risk != EmbodimentRisk.NONE
    fun describe(): String = when (kind) {
        CompositeActionKind.CALENDAR -> "写入日历：$target（$value）"
        CompositeActionKind.ALARM -> "设置闹钟：$target（$value）"
        CompositeActionKind.TIMER -> "设置倒计时：$target（$value）"
        CompositeActionKind.IR -> "红外遥控：$target"
        else -> if (target.isBlank()) "${kind.label}：$raw" else "${kind.label}：$target"
    }
}

data class CompositePlan(
    val original: String,
    val steps: List<CompositeStep>,
    val missingParams: List<String> = emptyList(),
    val clarification: String = "",
    val confirmationRisks: List<EmbodimentRisk> = emptyList(),
    val contextUsed: Boolean = false
) {
    val requiresConfirmation: Boolean get() = confirmationRisks.isNotEmpty()
    val needsClarification: Boolean get() = clarification.isNotBlank()
    val canAutoExecute: Boolean get() = !needsClarification && !requiresConfirmation
}

/**
 * 纯规则复合口语拆解器：
 * 拆长句 → 融合上下文补指代 → 识别动作类型与缺失参数 → 仅对 3 类红线要求二次确认。
 */
object CompositeCommandPlanner {

    private val separators = Regex("(?:然后|接着|随后|顺便|并且|同时|[；;。]|，|,)\\s*")
    private val timePlan get() = ChineseTimeParser
    private val appNames = listOf("微信", "设置", "相机", "相册", "地图", "支付宝", "时钟", "日历", "电话", "短信", "浏览器", "抖音", "音乐")

    fun splitClauses(input: String): List<String> {
        val text = input.trim()
        if (text.isBlank()) return emptyList()
        val out = ArrayList<String>()
        val current = StringBuilder()
        var quote: Char? = null
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (quote != null) {
                current.append(c)
                if (c == quote) quote = null
                i++
                continue
            }
            if (c == '"' || c == '“' || c == '「' || c == '\'') {
                quote = when (c) { '“' -> '”'; '「' -> '」'; else -> c }
                current.append(c)
                i++
                continue
            }
            val rest = text.substring(i)
            val m = separators.find(rest)
            if (m != null && m.range.first == 0) {
                val part = current.toString().trim()
                if (part.isNotBlank()) out.add(part)
                current.setLength(0)
                i += m.value.length
                continue
            }
            current.append(c)
            i++
        }
        val tail = current.toString().trim()
        if (tail.isNotBlank()) out.add(tail)
        return out
    }

    fun plan(input: String, context: FusedContext? = null, nowMillis: Long = System.currentTimeMillis()): CompositePlan {
        val original = input.trim()
        if (original.isBlank()) {
            return CompositePlan(original, emptyList(), missingParams = listOf("内容"), clarification = "要做什么？")
        }
        var working = original
        var usedContext = false
        if (context != null) {
            val res = ContextFusion.resolveReference(original, context)
            if (res.clarification.isNotBlank()) {
                return CompositePlan(
                    original,
                    emptyList(),
                    missingParams = listOf("指代"),
                    clarification = res.clarification,
                    contextUsed = true
                )
            }
            if (res.resolvedText != original) {
                working = res.resolvedText
                usedContext = true
            }
        }
        val clauses = splitClauses(working)
        val steps = ArrayList<CompositeStep>()
        val missing = ArrayList<String>()
        val confirmRisks = ArrayList<EmbodimentRisk>()
        for ((idx, clause) in clauses.withIndex()) {
            val risk = EmbodimentSafety.classify(clause)
            if (risk != EmbodimentRisk.NONE && risk !in confirmRisks) confirmRisks.add(risk)
            val step = parseClause(idx + 1, clause, risk, missing, nowMillis)
            steps.add(step)
        }
        val clarification = when {
            missing.isEmpty() -> ""
            else -> when (missing.first()) {
                "时间" -> "什么时间？"
                "收件人" -> "发给谁？"
                "内容" -> "要处理的内容是什么？"
                "应用名" -> "打开什么？"
                "设备" -> "要遥控什么设备？"
                else -> "还差${missing.first()}，请补充"
            }
        }
        return CompositePlan(
            original = original,
            steps = steps,
            missingParams = missing.distinct(),
            clarification = clarification,
            confirmationRisks = confirmRisks,
            contextUsed = usedContext
        )
    }

    private fun parseClause(
        index: Int,
        clause: String,
        risk: EmbodimentRisk,
        missing: MutableList<String>,
        nowMillis: Long
    ): CompositeStep {
        val text = clause.trim()
        val lower = text.lowercase()
        fun has(vararg words: String) = words.any { lower.contains(it) }

        // 1) 日历/闹钟/倒计时
        if (has("日程", "日历", "记到", "加到日程", "日程表") || (has("安排") && has("会议", "会"))) {
            val plan = ChineseTimeParser.parsePlan(text, nowMillis)
            if (plan.missing.isNotBlank()) missing.add(plan.missing)
            return CompositeStep(index, text, CompositeActionKind.CALENDAR, plan.title, plan.triggerAtMillis?.toString().orEmpty(), risk)
        }
        if (has("闹钟", "叫醒", "叫我起床") || (has("提醒我") && !has("日程", "日历"))) {
            val plan = ChineseTimeParser.parsePlan(text, nowMillis)
            if (plan.missing.isNotBlank()) missing.add(plan.missing)
            return CompositeStep(index, text, CompositeActionKind.ALARM, plan.title, plan.triggerAtMillis?.toString().orEmpty(), risk)
        }
        if (has("倒计时", "计时器", "计时")) {
            val plan = ChineseTimeParser.parsePlan(text, nowMillis)
            if (plan.missing.isNotBlank()) missing.add(plan.missing)
            return CompositeStep(index, text, CompositeActionKind.TIMER, plan.title, "${plan.relativeMinutes}分钟", risk)
        }

        // 2) 红外
        if (has("红外", "遥控", "空调", "电视", "投影", "机顶盒", "风扇", "音响")) {
            val brand = ApplianceBrand.entries.firstOrNull { lower.contains(it.label.lowercase()) || lower.contains(it.name.lowercase()) }
            val category = when {
                has("空调") -> ApplianceCategory.AC
                has("投影") -> ApplianceCategory.PROJECTOR
                has("机顶盒") || has("盒子") -> ApplianceCategory.SET_TOP_BOX
                has("风扇") -> ApplianceCategory.FAN
                has("音响") || has("音箱") -> ApplianceCategory.AUDIO
                has("电视") -> ApplianceCategory.TV
                else -> null
            }
            if (category == null) {
                missing.add("设备")
                return CompositeStep(index, text, CompositeActionKind.IR, text, "", risk)
            }
            return CompositeStep(index, text, CompositeActionKind.IR, "${brand?.label.orEmpty()}${category.label}", text, risk)
        }

        // 3) NFC / HID / 跨端
        if (has("nfc", "贴卡", "碰一碰")) return CompositeStep(index, text, CompositeActionKind.NFC, text, "", risk)
        if (has("蓝牙键鼠", "蓝牙鼠标", "蓝牙键盘", "hid", "用手机当键鼠")) return CompositeStep(index, text, CompositeActionKind.BLUETOOTH_HID, text, "", risk)
        if (has("连电脑", "跨端", "电脑代理", "远程电脑", "电脑ui", "控电脑")) return CompositeStep(index, text, CompositeActionKind.CROSS_DEVICE, text, "", risk)

        // 4) 读屏/OCR
        if (has("读屏", "朗读", "念一下", "屏幕摘要", "屏幕内容")) return CompositeStep(index, text, CompositeActionKind.READ_SCREEN, text, "", risk)
        if (has("ocr", "识字", "识图", "图片文字")) return CompositeStep(index, text, CompositeActionKind.OCR, text, "", risk)

        // 5) 消息
        if (has("发给", "发消息", "发微信", "发短信", "发送给", "发给他", "发给她")) {
            val resolvedRecipient = Regex("(?:发给|发送给|给)\\s*([\\u4e00-\\u9fa5A-Za-z0-9_]{1,12})").find(text)?.groupValues?.get(1)
            val vague = text.contains("发给他") || text.contains("发给她") || text.contains("发给它")
            if (resolvedRecipient.isNullOrBlank() || vague) missing.add("收件人")
            return CompositeStep(index, text, CompositeActionKind.MESSAGE, resolvedRecipient.orEmpty(), text, risk)
        }
        if (has("把这个", "把它") && !has("记到", "发给", "加到")) {
            // 未指定动作的指代，需要先补内容
            if (!text.contains("「")) missing.add("内容")
            return CompositeStep(index, text, CompositeActionKind.UNKNOWN, text, "", risk)
        }

        // 6) 系统设置
        if (has("wlan", "wifi", "无线网", "蓝牙", "亮度", "音量", "权限", "系统设置", "省电", "飞行模式")) {
            return CompositeStep(index, text, CompositeActionKind.SETTINGS, text, "", risk)
        }

        // 7) 定位/围栏
        if (has("定位", "在哪", "地理围栏", "到家", "到公司", "当前位置")) {
            return CompositeStep(index, text, CompositeActionKind.LOCATION, text, "", risk)
        }

        // 8) 学科 / 知识库
        if (has("学科", "数学", "物理", "化学", "生物", "历史", "地理", "法律", "医学", "编程", "翻译", "写作", "计算", "证明")) {
            return CompositeStep(index, text, CompositeActionKind.DISCIPLINE, text, "", risk)
        }
        if (has("知识库", "查一下", "搜索", "资料", "是什么", "为什么", "怎么做", "百科")) {
            return CompositeStep(index, text, CompositeActionKind.KNOWLEDGE, text, "", risk)
        }

        // 9) 打开应用 / 点击 / 输入
        if (has("打开")) {
            val target = appNames.firstOrNull { text.contains(it) }
                ?: text.substringAfter("打开").trim().take(16)
            if (target.isBlank()) missing.add("应用名")
            return CompositeStep(index, text, CompositeActionKind.OPEN_APP, target, text, risk)
        }
        if (has("点击", "点一下", "点开", "按一下")) {
            return CompositeStep(index, text, CompositeActionKind.TAP, text.substringAfter("点击").trim().take(24), text, risk)
        }
        if (has("输入", "打字")) {
            return CompositeStep(index, text, CompositeActionKind.INPUT, text.substringAfter("输入").trim().take(80), text, risk)
        }
        if (EmbodimentSafety.requiresConfirm(text)) {
            // 高危但不需要特定动作类型，仍保留给二次确认
            return CompositeStep(index, text, CompositeActionKind.UNKNOWN, text, text, risk)
        }
        return CompositeStep(index, text, CompositeActionKind.UNKNOWN, text, "", risk)
    }
}
