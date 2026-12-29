package com.shadow.allthings.data

/**
 * 职业卡同义词别名扩展 + 分词倒排召回辅助（纯逻辑，零 Android 依赖）。
 * 解决口语别名（如「月度复盘」）在 14,640 张职业卡里零命中的问题，并在零命中时给出相近推荐。
 */
object CareerRecall {

    /** 口语/行业别名 → 镜像中实际可能出现的标准词。 */
    val synonyms: Map<String, List<String>> = mapOf(
        "月度复盘" to listOf("月度总结", "经营复盘", "月度报告", "复盘", "总结"),
        "复盘" to listOf("总结", "月度总结", "经营复盘", "回顾", "分析报告"),
        "周报" to listOf("周总结", "周度报告", "工作总结"),
        "日报" to listOf("日总结", "工作日志", "交接班"),
        "拉新" to listOf("获客", "用户增长", "增长", "引流", "推广"),
        "促活" to listOf("用户运营", "活跃度", "留存", "社区运营"),
        "转化" to listOf("成交", "转化率", "销售漏斗", "线索跟进"),
        "客服" to listOf("客户服务", "售后", "客诉", "工单"),
        "KA" to listOf("大客户", "重点客户", "客户经理"),
        "私域" to listOf("社群运营", "会员运营", "微信运营"),
        "投放" to listOf("广告优化", "信息流", "竞价", "媒介"),
        "选品" to listOf("商品运营", "采购", "供应链", "品类"),
        "排班" to listOf("值班", "考勤", "排产", "调度"),
        "对账" to listOf("财务核算", "结算", "账务", "出纳"),
        "报销" to listOf("费用", "财务", "发票", "会计"),
        "巡检" to listOf("设备点检", "安全巡检", "运维巡检", "检查"),
        "质检" to listOf("质量检验", "品控", "QA", "抽检"),
        "客服话术" to listOf("客服", "客户服务", "沟通话术", "售后"),
        "招商" to listOf("渠道", "加盟", "商务拓展", "BD"),
        "面试" to listOf("招聘", "HR", "人才筛选", "录用"),
        "辞退" to listOf("解雇", "离职", "人事", "劳动关系"),
        "团建" to listOf("员工活动", "企业文化", "组织活动"),
        "立项" to listOf("项目启动", "项目管理", "需求评审", "立项评审"),
        "验收" to listOf("交付", "项目验收", "测试验收", "结项")
    )

    private val stopChars = setOf('的', '了', '和', '与', '及', '在', '对', '把', '给', '我', '你', '他', '请', '帮', '做', '搞', '弄', '找', '查')
    private val splitRegex = Regex("[\\s,，。、;；:：/|()（）\\[\\]【】\"'“”‘’]+")

    /** 查询扩展：原词 + 同义词 + 分词（2 字窗口），去重保序。 */
    fun expand(query: String): List<String> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val out = LinkedHashSet<String>()
        out.add(q)
        synonyms[q]?.forEach { out.add(it) }
        tokens(q).forEach { tok ->
            out.add(tok)
            synonyms[tok]?.forEach { out.add(it) }
        }
        // 包含关系：查询里包含某个别名（如「帮我做月度复盘」）
        synonyms.keys.filter { it.length >= 2 && q.contains(it, true) }.forEach { key ->
            synonyms[key]?.forEach { out.add(it) }
        }
        return out.filter { it.isNotBlank() }.take(16)
    }

    /** 中文按 2 字滑窗 + 英文数字按词切分，得到可做倒排召回的词元。 */
    fun tokens(query: String): List<String> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        val out = LinkedHashSet<String>()
        splitRegex.split(q).filter { it.isNotBlank() }.forEach { part ->
            val cjk = part.filter { it.code >= 0x4E00 && it.code <= 0x9FFF }
            val ascii = Regex("[a-z0-9]+").findAll(part).map { it.value }.toList()
            ascii.forEach { if (it.length >= 2) out.add(it) }
            if (cjk.length == 1) {
                if (cjk[0] !in stopChars) out.add(cjk.toString())
            } else if (cjk.length >= 2) {
                for (i in 0 until cjk.length - 1) {
                    val pair = cjk.substring(i, i + 2)
                    if (pair.none { it in stopChars }) out.add(pair)
                }
            }
        }
        return out.toList()
    }

    /** 对一条职业卡按名称/行业/岗位/关键词/目标/SOP 打分，分数越高越靠前。 */
    fun score(
        query: String,
        name: String,
        industry: String,
        position: String,
        keywords: List<String>,
        goal: String = "",
        sop: String = ""
    ): Int {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return 0
        val terms = expand(q)
        val nameL = name.lowercase()
        val indL = industry.lowercase()
        val posL = position.lowercase()
        val kwL = keywords.joinToString(" ").lowercase()
        val goalL = goal.lowercase()
        val sopL = sop.lowercase()
        var score = 0
        terms.forEachIndexed { idx, term ->
            val t = term.lowercase()
            if (t.isBlank()) return@forEachIndexed
            val weight = if (idx == 0) 6 else if (synonyms[q]?.contains(term) == true) 4 else 2
            when {
                nameL.contains(t) -> score += weight * 5
                posL.contains(t) -> score += weight * 4
                kwL.contains(t) -> score += weight * 3
                indL.contains(t) -> score += weight * 2
                goalL.contains(t) || sopL.contains(t) -> score += weight
            }
        }
        return score
    }

    /** 零命中时的智能推荐：从候选标签/别名里找最相近的几个，并给出「你是不是想找」措辞。 */
    fun suggest(query: String, candidates: List<String> = defaultTags(), limit: Int = 4): List<String> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val qTokens = (tokens(q) + expand(q)).distinct()
        val scored = candidates.mapNotNull { cand ->
            val c = cand.trim()
            if (c.isBlank() || c == q) return@mapNotNull null
            val cL = c.lowercase()
            var score = 0
            qTokens.forEach { t ->
                if (cL.contains(t.lowercase())) score += t.length.coerceAtLeast(1) * 2
            }
            if (q.contains(c, true) || c.contains(q, true)) score += 8
            // 共享字符兜底，保证至少给出相近标签而不是空手
            val shared = q.toSet().intersect(c.toSet()).count { it.code >= 0x4E00 }
            score += shared
            if (score > 0) c to score else null
        }.sortedByDescending { it.second }.map { it.first }.distinct()
        return scored.take(limit)
    }

    fun suggestionLine(query: String): String? {
        val s = suggest(query)
        return if (s.isEmpty()) null else "你是不是想找：${s.joinToString("、")}？"
    }

    fun defaultTags(): List<String> = (
        synonyms.keys + synonyms.values.flatten() +
            listOf("月度总结", "经营复盘", "工作总结", "客户服务", "项目管理", "财务核算", "招聘", "客服", "运营", "销售")
        ).distinct()
}
