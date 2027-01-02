package com.shadow.allthings.data

/**
 * 浏览器提纯后的结构化抽取：从标题/正文中提取标题、摘要、行业、岗位与关键词，
 * 生成可写入职业卡索引（career_custom）的卡片，实现「网页 → 职业卡」反哺闭环。
 * 纯本地规则抽取，不依赖云端；输出同时写入本地关键词倒排（CareerRecall）。
 */
object BrowserCareerExtractor {

    private val industries = mapOf(
        "互联网/软件" to listOf("软件", "代码", "编程", "开发", "前端", "后端", "产品经理", "SaaS", "API", "算法", "运维"),
        "电商/零售" to listOf("电商", "店铺", "选品", "直播带货", "客单价", "转化率", "供应链", "库存", "零售"),
        "金融/财务" to listOf("财务", "对账", "报销", "发票", "会计", "审计", "投资", "基金", "贷款", "预算"),
        "人力/行政" to listOf("招聘", "面试", "绩效", "考勤", "薪酬", "入离职", "培训", "行政", "HR"),
        "市场/运营" to listOf("运营", "拉新", "促活", "私域", "投放", "品牌", "活动", "内容", "复盘", "增长"),
        "客服/售后" to listOf("客服", "售后", "投诉", "工单", "话术", "满意度", "退款", "回访"),
        "制造/质量" to listOf("生产", "质检", "品控", "设备", "巡检", "工艺", "排产", "良率", "安全"),
        "医疗/健康" to listOf("医院", "医生", "护理", "病历", "药品", "健康", "诊疗", "随访"),
        "教育/培训" to listOf("教学", "课程", "教案", "学员", "考试", "培训", "教研"),
        "项目管理" to listOf("项目", "立项", "里程碑", "验收", "交付", "甘特", "风险", "排期", "复盘")
    )

    private val positions = mapOf(
        "运营专员" to listOf("运营", "复盘", "活动", "拉新", "促活", "私域", "内容"),
        "客服专员" to listOf("客服", "售后", "投诉", "工单", "回访", "话术"),
        "财务会计" to listOf("财务", "对账", "报销", "发票", "会计", "预算", "审计"),
        "HR专员" to listOf("招聘", "面试", "绩效", "考勤", "薪酬", "培训"),
        "项目经理" to listOf("项目", "立项", "验收", "交付", "排期", "里程碑"),
        "产品经理" to listOf("产品", "需求", "原型", "PRD", "用户", "迭代"),
        "销售经理" to listOf("销售", "客户", "线索", "成交", "转化", "合同", "回款"),
        "质量工程师" to listOf("质检", "品控", "良率", "巡检", "抽检", "工艺"),
        "研发工程师" to listOf("开发", "代码", "接口", "测试", "部署", "架构")
    )

    data class Extracted(
        val title: String,
        val summary: String,
        val industry: String,
        val position: String,
        val keywords: List<String>,
        val sop: String
    )

    fun extract(title: String, text: String, url: String = ""): Extracted {
        val body = text.replace(Regex("\\s+"), " ").trim()
        val cleanTitle = title.trim().ifBlank { body.take(30).ifBlank { "网页知识卡" } }.take(80)
        val summary = splitSentences(body).take(2).joinToString(" ").take(220)
        val probe = "$cleanTitle $body"
        val industry = industries.entries.maxByOrNull { (_, words) -> words.count { probe.contains(it, true) } }
            ?.takeIf { (_, words) -> words.any { probe.contains(it, true) } }?.key ?: "通用行业"
        val position = positions.entries.maxByOrNull { (_, words) -> words.count { probe.contains(it, true) } }
            ?.takeIf { (_, words) -> words.any { probe.contains(it, true) } }?.key ?: "$industry 专员"
        val keywords = (CareerRecall.tokens("$cleanTitle $summary") +
            industries[industry].orEmpty().filter { probe.contains(it, true) } +
            positions[position].orEmpty().filter { probe.contains(it, true) })
            .distinct().take(12)
        val sopSteps = splitSentences(body).filter { it.length >= 8 }.take(5)
            .mapIndexed { i, s -> "${i + 1}. $s" }
        val sop = sopSteps.joinToString("\n").ifBlank {
            "1. 明确目标：$cleanTitle\n2. 收集资料并核对来源\n3. 执行关键步骤并记录结果\n4. 复核产出与风险\n5. 沉淀复盘与改进项"
        }
        return Extracted(cleanTitle, summary, industry, position, keywords, sop)
    }

    fun toCareerCard(e: Extracted, url: String): CareerCard = CareerCard(
        id = 0L,
        kind = "web_ingest",
        name = e.title,
        industry = e.industry,
        position = e.position,
        scenario = "浏览器提纯入库",
        goal = e.summary,
        keywords = e.keywords,
        sop = e.sop,
        script = "",
        steps = "",
        source = url
    )

    private fun splitSentences(text: String): List<String> =
        text.split(Regex("[。！？!?\\n]+")).map { it.trim() }.filter { it.isNotBlank() }
}
