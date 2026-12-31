package com.shadow.allthings.core.expert

/**
 * 职业卡展示名清洗（纯函数，便于 JVM 单测）。
 *
 * 背景：1.22GB 只读镜像里的 `career_cards` 实际包含四类数据：
 *  - `official_cert`（38 条）：公开证书/岗位精编；
 *  - `skeleton`（5,362 条）：职业分类骨架任务；
 *  - `work`（8,441 条）与 `old`（799 条）：开源中文指令集问答，问题原文被存进了 name 字段。
 * 直接拿 name 当卡片标题会出现整句问话、截断问号与重复岗位名；这里统一抽出干净标题，
 * 并在能力边界里如实标明“问答主题/骨架任务而非正式职业”，避免把语料误当成职业分类。
 */
object ExpertCareerNaming {

    private val traditional = mapOf(
        '進' to '进', '總' to '总', '覽' to '览', '專' to '专', '實' to '实',
        '紀' to '纪', '錄' to '录', '體' to '体', '轉' to '转', '帳' to '账',
        '證' to '证', '碼' to '码', '單' to '单', '還' to '还', '錢' to '钱',
        '險' to '险', '費' to '费', '騙' to '骗', '詐' to '诈', '員' to '员',
        '資' to '资', '為' to '为', '與' to '与', '從' to '从', '會' to '会',
        '對' to '对', '點' to '点', '開' to '开', '關' to '关', '設' to '设',
        '計' to '计', '數' to '数', '據' to '据', '庫' to '库', '業' to '业',
        '務' to '务', '學' to '学', '經' to '经', '歷' to '历', '讓' to '让',
        '給' to '给', '過' to '过', '裡' to '里', '麼' to '么', '樣' to '样',
        '認' to '认', '書' to '书', '寫' to '写', '讀' to '读', '取' to '取',
        '檔' to '档', '網' to '网', '際' to '际', '應' to '应', '程' to '程',
        '式' to '式', '執' to '执', '難' to '难', '發' to '发', '現' to '现',
        '問' to '问', '題' to '题', '然' to '然', '後' to '后', '已' to '已',
        '處' to '处', '於' to '于', '這' to '这', '個' to '个', '說' to '说',
        '時' to '时', '嗎' to '吗', '呢' to '呢', '來' to '来', '稱' to '称'
    )

    private val leadingBoilerplate = listOf(
        "我正在写关于", "我想了解一下", "我想了解关于", "我想了解",
        "你是一名领域专家，对", "你是一名领域专家,对", "你能详细解释一下",
        "请详细论述", "请详细解释以下名词：", "请详细解释以下名词:",
        "请写一篇详细的介绍：", "请写一篇详细的介绍:", "请写一篇详细的介绍",
        "请写一篇", "请简述", "请介绍", "什么是", "什么叫做",
        "样例：", "样例:", "示例：", "示例:", "为"
    )

    private val cutMarkers = listOf(
        "的词条", "的知识", "这个概念", "写一篇", "，", ",", "？", "?", "。", "！", "!",
        "：", ":", "（", "(", "【", "["
    )

    private val promptLike = listOf(
        "你是一名", "请详细解释", "下列关于", "下列", "以下关于", "以下说法", "正确的是",
        "错误的是", "判断题", "单选题", "多选题", "论述题", "简答题", "名词解释"
    )

    fun simplified(text: String): String {
        if (text.isEmpty()) return text
        val sb = StringBuilder(text.length)
        for (ch in text) sb.append(traditional[ch] ?: ch)
        return sb.toString()
    }

    fun displayName(rawName: String, position: String, kind: String, id: Long): String {
        val raw = simplified(rawName.trim())
        val pos = simplified(position.trim())
        return when (kind.lowercase()) {
            "skeleton" -> {
                val detail = afterBracket(raw).replace("｜", "·").replace("|", "·").trim()
                if (detail.isNotBlank()) "$detail·职业骨架画像" else "${pos.ifBlank { "未分类" }}·职业骨架画像"
            }
            "official_cert" -> {
                val cert = raw.substringAfterLast("｜").substringAfterLast("|").trim()
                val title = cert.ifBlank { pos }.ifBlank { "未分类" }
                "$title·职业资格画像"
            }
            else -> {
                val topic = extractTopic(raw)
                when {
                    topic.isNotBlank() -> "$topic·${pos.ifBlank { "开源问答" }}主题画像"
                    pos.isNotBlank() -> "$pos·开源问答#$id 画像"
                    else -> "开源问答#$id 画像"
                }
            }
        }
    }

    fun boundary(kind: String): String = when (kind.lowercase()) {
        "skeleton" -> "职业分类骨架任务画像，仅提供任务模板与检查清单，不代表正式职业标准，需专家或真人复核。原始质量分层：$kind。"
        "official_cert" -> "公开证书/岗位精编画像，只提供流程参考与学习清单，非官方授权，持证/高风险事项需真人专业人士确认。原始质量分层：$kind。"
        else -> "开源中文问答主题画像（非正式职业分类，不代表真实岗位），只做检索、解释与学习参考。原始质量分层：$kind。"
    }

    /** 从问答式 name 里抽出短主题；抽不干净时返回空串，由调用方回退到带 id 的唯一标题。 */
    fun extractTopic(rawName: String): String {
        var s = afterBracket(simplified(rawName.trim())).trim()
        if (s.isEmpty()) return ""
        for (p in leadingBoilerplate) {
            if (s.startsWith(p)) {
                s = s.substring(p.length).trim()
                break
            }
        }
        // “你是一名××撰写员，请详细解释一下×××，要求……”这类长人设提示词：取解释对象本身
        if (s.startsWith("你是一名")) {
            val marker = listOf("请详细解释一下", "请详细解释", "请介绍一下", "请介绍")
                .firstOrNull { s.indexOf(it) > 0 }
            if (marker != null) {
                s = s.substring(s.indexOf(marker) + marker.length).trim().trimStart('：', ':', ' ')
            }
        }
        for (marker in cutMarkers) {
            val i = s.indexOf(marker)
            if (i > 0) s = s.substring(0, i)
        }
        s = s.trim().trim('，', '。', '：', ':', '、', '？', '?', '！', '!', ' ', '“', '”', '"')
        if (s.endsWith("吗") && s.length > 2) s = s.dropLast(1)
        if (s.length < 2 || s.length > 18) return ""
        if (promptLike.any { s.contains(it) }) return ""
        // 仍是完整问句/带选项/带模板占位符的，不当作标题
        if (s.any { it == '{' || it == '}' || it == '？' || it == '?' || it == '；' || it == ';' }) return ""
        if (s.count { it == ' ' } >= 3) return ""
        return s
    }

    private fun afterBracket(text: String): String {
        val close = text.indexOf(']')
        return if (text.startsWith("[") && close > 0) text.substring(close + 1).trim() else text
    }
}
