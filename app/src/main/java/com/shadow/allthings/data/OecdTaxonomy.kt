package com.shadow.allthings.data

/**
 * OECD 六大一级领域分类法。
 *
 * 硬约束：一级分类只有 [KnowledgeLibrary] 六项，绝不新增；所有细分一律落到
 * [subTags]（例如「漏洞挖掘」「临床医疗」）与 [KnowledgeStage]（四阶）上。
 *
 * 这里的规则与 scripts/fetch_and_pack_skills.py 的 OECD_RULES 一一对应，
 * 保证打包期与运行期的分库、分阶、溯源判定完全一致，便于单测锁定。
 */
object OecdTaxonomy {

    /** 六大一级领域下的 sub_tags 白名单（界面筛选与蒸馏规划共用）。 */
    val SUB_TAGS: Map<KnowledgeLibrary, List<String>> = mapOf(
        KnowledgeLibrary.TROUBLESHOOTING to listOf(
            "闪退崩溃", "网络连接", "性能卡顿", "安装权限", "数据恢复", "系统异常"
        ),
        KnowledgeLibrary.GAME to listOf(
            "游戏机制", "阵容搭配", "资源规划", "对局策略", "现实推演"
        ),
        KnowledgeLibrary.REALITY to listOf(
            "法律法规", "办事流程", "经济理财", "心理情绪", "临床医疗", "职场发展", "生活事务"
        ),
        KnowledgeLibrary.ENCYCLOPEDIA to listOf(
            "数学", "物理化学", "生命科学", "天文地理", "农林农业", "历史", "哲学", "文学艺术", "通识问答"
        ),
        KnowledgeLibrary.PROGRAMMING to listOf(
            "编程语言", "框架架构", "数据库", "前端后端", "自动化脚本", "算法数据结构", "调试测试"
        ),
        KnowledgeLibrary.SECURITY to listOf(
            "安全原理", "漏洞挖掘", "代码审计", "攻防演练", "威胁溯源", "逆向研究", "隐私保护"
        ),
        KnowledgeLibrary.WORK to listOf(
            "标准SOP", "办公效率", "销售营销", "项目管理", "财务法务实务", "求职面试", "团队管理", "行业实战"
        )
    )

    /** 医疗 / 法律类 sub_tag：强制权威溯源。 */
    val AUTHORITY_SUB_TAGS = setOf("临床医疗", "法律法规", "办事流程")

    /** 权威来源域名白名单（政府 / 学术 / 权威医学与百科）。 */
    private val AUTHORITY_HOSTS = listOf(
        "gov.cn", ".gov", "who.int", "nih.gov", "cdc.gov", "nhc.gov.cn", "nmpa.gov.cn",
        ".edu.cn", ".edu", ".ac.cn", "wikipedia.org", "msdmanuals.cn",
        "court.gov.cn", "npc.gov.cn", "moj.gov.cn", "mohrss.gov.cn"
    )

    /** 分类规则：顺序即优先级，与 python 打包脚本保持一致。 */
    data class Rule(val library: KnowledgeLibrary, val subTag: String, val keywords: List<String>)

    /**
     * 2.1.1 P1-12：权威优先规则。
     *
     * 法律 / 临床 / 政务类提问必须先命中 REALITY 的权威子标签并置 needsAuthority，
     * 不能因为出现「合同 / 流程 / 预算」等通用词就被 WORK（财务法务实务、标准SOP）抢走。
     */
    private val PRIORITY_RULES: List<Rule> = listOf(
        Rule(KnowledgeLibrary.REALITY, "法律法规", listOf(
            "法律", "法条", "法规", "条例", "民法典", "刑法", "劳动法", "劳动合同", "劳动纠纷",
            "合同纠纷", "维权", "诉讼", "起诉", "仲裁", "赔偿", "违法", "条款", "判决", "律师"
        )),
        Rule(KnowledgeLibrary.REALITY, "临床医疗", listOf(
            "症状", "疾病", "用药", "剂量", "诊疗", "诊断", "处方", "临床", "副作用",
            "病历", "手术", "疫苗", "血糖", "血压", "药物"
        )),
        Rule(KnowledgeLibrary.REALITY, "办事流程", listOf(
            "政务", "社保", "医保", "公积金", "身份证办理", "户口", "驾照", "签证", "办理",
            "证明", "行政审批", "营业执照", "居住证", "落户"
        ))
    )

    val RULES: List<Rule> = listOf(
        Rule(KnowledgeLibrary.WORK, "标准SOP", listOf(
            "sop", "标准操作流程", "操作流程", "作业指导", "检查清单", "checklist", "流程规范"
        )),
        Rule(KnowledgeLibrary.WORK, "办公效率", listOf(
            "周报", "日报", "月报", "述职", "汇报", "会议纪要", "邮件", "文档", "表格", "ppt", "excel"
        )),
        Rule(KnowledgeLibrary.WORK, "销售营销", listOf(
            "销售", "营销", "获客", "转化率", "品牌", "推广", "话术", "客户"
        )),
        Rule(KnowledgeLibrary.WORK, "项目管理", listOf(
            "项目管理", "排期", "里程碑", "复盘", "需求评审", "跨部门", "敏捷", "迭代"
        )),
        Rule(KnowledgeLibrary.WORK, "财务法务实务", listOf(
            "预算", "报销", "合同", "发票", "对账", "成本核算", "合规"
        )),
        Rule(KnowledgeLibrary.WORK, "求职面试", listOf(
            "面试", "简历", "offer", "求职", "跳槽"
        )),
        Rule(KnowledgeLibrary.WORK, "团队管理", listOf(
            "团队管理", "带团队", "绩效", "考核", "招聘", "下属", "领导力"
        )),
        Rule(KnowledgeLibrary.WORK, "行业实战", listOf(
            "行业", "岗位", "交付物", "实战", "落地方案", "业务流程"
        )),
        Rule(KnowledgeLibrary.PROGRAMMING, "编程语言", listOf(
            "代码", "编程", "python", "java", "kotlin", "c++", "golang", "rust",
            "函数", "变量", "类库", "语法", "编译"
        )),
        Rule(KnowledgeLibrary.PROGRAMMING, "框架架构", listOf(
            "框架", "架构", "微服务", "组件", "设计模式", "spring", "compose", "react", "vue"
        )),
        Rule(KnowledgeLibrary.PROGRAMMING, "数据库", listOf(
            "数据库", "sql", "索引", "事务", "查询", "建表", "mysql", "redis", "sqlite"
        )),
        Rule(KnowledgeLibrary.PROGRAMMING, "前端后端", listOf(
            "前端", "后端", "接口", "api", "http", "并发", "协程", "线程", "服务端"
        )),
        Rule(KnowledgeLibrary.PROGRAMMING, "自动化脚本", listOf(
            "脚本", "自动化", "正则", "shell", "bash", "批处理", "爬虫"
        )),
        Rule(KnowledgeLibrary.PROGRAMMING, "算法数据结构", listOf(
            "算法", "数据结构", "复杂度", "排序", "递归", "动态规划"
        )),
        Rule(KnowledgeLibrary.PROGRAMMING, "调试测试", listOf(
            "调试", "测试", "单元测试", "断点", "日志", "异常", "重构", "git", "编译报错"
        )),
        Rule(KnowledgeLibrary.SECURITY, "安全原理", listOf(
            "加密", "密码学", "哈希", "证书", "tls", "签名", "权限模型", "零信任",
            "安全", "防护", "风险控制", "身份认证"
        )),
        Rule(KnowledgeLibrary.SECURITY, "漏洞挖掘", listOf(
            "漏洞", "cve", "poc", "越权", "注入", "xss", "csrf", "内存破坏"
        )),
        Rule(KnowledgeLibrary.SECURITY, "代码审计", listOf(
            "代码审计", "加固", "安全扫描", "静态分析", "污点分析", "合规审计"
        )),
        Rule(KnowledgeLibrary.SECURITY, "攻防演练", listOf(
            "渗透", "攻防", "红队", "蓝队", "钓鱼", "提权", "横向移动", "应急响应"
        )),
        Rule(KnowledgeLibrary.SECURITY, "威胁溯源", listOf(
            "溯源", "威胁情报", "ioc", "木马", "勒索", "病毒", "后门", "反制"
        )),
        Rule(KnowledgeLibrary.SECURITY, "逆向研究", listOf(
            "逆向", "反编译", "脱壳", "汇编", "frida", "hook", "协议分析"
        )),
        Rule(KnowledgeLibrary.SECURITY, "隐私保护", listOf(
            "隐私", "个人信息", "数据安全", "脱敏", "防诈骗", "诈骗"
        )),
        Rule(KnowledgeLibrary.GAME, "游戏机制", listOf(
            "游戏", "机制", "数值", "buff", "抽卡", "概率", "天赋"
        )),
        Rule(KnowledgeLibrary.GAME, "阵容搭配", listOf(
            "阵容", "角色", "配队", "装备", "技能搭配", "克制"
        )),
        Rule(KnowledgeLibrary.GAME, "资源规划", listOf(
            "副本", "关卡", "刷图", "资源", "体力", "材料", "金币", "日常任务"
        )),
        Rule(KnowledgeLibrary.GAME, "对局策略", listOf(
            "排位", "对局", "战术", "走位", "开局", "运营", "boss", "攻略"
        )),
        Rule(KnowledgeLibrary.GAME, "现实推演", listOf(
            "博弈", "推演", "概率决策", "期望值", "策略选择"
        )),
        Rule(KnowledgeLibrary.TROUBLESHOOTING, "闪退崩溃", listOf(
            "闪退", "崩溃", "crash", "死机", "蓝屏", "无响应", "停止运行", "黑屏", "白屏", "打不开"
        )),
        Rule(KnowledgeLibrary.TROUBLESHOOTING, "网络连接", listOf(
            "连不上", "断网", "无法连接", "超时", "dns", "wifi", "局域网", "蓝牙", "掉线",
            "登录不了", "连接失败"
        )),
        Rule(KnowledgeLibrary.TROUBLESHOOTING, "性能卡顿", listOf(
            "卡顿", "掉帧", "发热", "耗电", "内存不足", "变慢", "占用高", "卡住", "没反应", "不流畅"
        )),
        Rule(KnowledgeLibrary.TROUBLESHOOTING, "安装权限", listOf(
            "安装失败", "无法安装", "授权", "签名", "未知来源", "权限被拒", "不显示", "扫不出来"
        )),
        Rule(KnowledgeLibrary.TROUBLESHOOTING, "数据恢复", listOf(
            "数据丢失", "误删", "恢复", "找回", "备份", "格式化", "恢复出厂"
        )),
        Rule(KnowledgeLibrary.TROUBLESHOOTING, "系统异常", listOf(
            "报错", "故障", "异常", "修复", "排查", "失败", "错误代码", "重启", "排障", "六段式"
        )),
        Rule(KnowledgeLibrary.REALITY, "法律法规", listOf(
            "法律", "劳动法", "合同", "维权", "诉讼", "赔偿", "违法", "条款", "起诉", "仲裁"
        )),
        Rule(KnowledgeLibrary.REALITY, "办事流程", listOf(
            "社保", "医保", "公积金", "身份证", "户口", "驾照", "签证", "办理", "流程", "证明"
        )),
        Rule(KnowledgeLibrary.REALITY, "经济理财", listOf(
            "理财", "投资", "税", "贷款", "利率", "保险", "预算", "存钱", "记账"
        )),
        Rule(KnowledgeLibrary.REALITY, "心理情绪", listOf(
            "心理", "情绪", "焦虑", "抑郁", "压力", "沟通", "人际", "关系", "说服"
        )),
        Rule(KnowledgeLibrary.REALITY, "临床医疗", listOf(
            "症状", "疾病", "用药", "体检", "治疗", "医生", "药物", "医院", "健康", "睡眠"
        )),
        Rule(KnowledgeLibrary.REALITY, "职场发展", listOf(
            "职场", "面试", "简历", "晋升", "同事", "加班", "离职", "职业规划"
        )),
        Rule(KnowledgeLibrary.REALITY, "生活事务", listOf(
            "做饭", "租房", "装修", "旅行", "宠物", "家务", "育儿", "购物"
        )),
        Rule(KnowledgeLibrary.ENCYCLOPEDIA, "数学", listOf(
            "数学", "几何", "代数", "概率", "统计", "微积分", "方程"
        )),
        Rule(KnowledgeLibrary.ENCYCLOPEDIA, "物理化学", listOf(
            "物理", "化学", "力学", "电磁", "量子", "分子", "元素", "反应"
        )),
        Rule(KnowledgeLibrary.ENCYCLOPEDIA, "生命科学", listOf(
            "生物", "细胞", "基因", "进化", "生态", "植物", "动物", "医学研究"
        )),
        Rule(KnowledgeLibrary.ENCYCLOPEDIA, "天文地理", listOf(
            "天文", "宇宙", "行星", "地理", "气候", "地质", "海洋", "地震"
        )),
        Rule(KnowledgeLibrary.ENCYCLOPEDIA, "农林农业", listOf(
            "农业", "农学", "作物", "土壤", "施肥", "林业", "养殖", "园艺"
        )),
        Rule(KnowledgeLibrary.ENCYCLOPEDIA, "历史", listOf(
            "历史", "朝代", "战争", "年代", "文明", "考古"
        )),
        Rule(KnowledgeLibrary.ENCYCLOPEDIA, "哲学", listOf(
            "哲学", "逻辑", "伦理", "认识论", "思想家", "形而上"
        )),
        Rule(KnowledgeLibrary.ENCYCLOPEDIA, "文学艺术", listOf(
            "文学", "艺术", "诗歌", "小说", "绘画", "音乐", "电影", "文化"
        )),
        // 兜底通识规则放在最后，避免抢占前面五个领域的专属词
        Rule(KnowledgeLibrary.ENCYCLOPEDIA, "通识问答", listOf(
            "是什么", "为什么", "区别"
        ))
    )

    /** 深度关键词：用于四阶判定。 */
    private val TIER_HINTS: Map<KnowledgeStage, List<String>> = mapOf(
        KnowledgeStage.L4 to listOf(
            "前沿", "论文", "博士", "研究进展", "极端", "疑难", "零日", "内核实现", "编译器实现", "形式化验证"
        ),
        KnowledgeStage.L3 to listOf(
            "架构", "设计", "权衡", "优化", "分布式", "并发", "源码", "底层", "系统设计", "性能剖析"
        ),
        KnowledgeStage.L2 to listOf(
            "原理", "区别", "对比", "流程", "步骤", "实战", "实现", "配置"
        )
    )

    /** 空态标记：采集失败或无匹配时统一显示，但入口保留。 */
    const val NO_RECORD = "【暂无记录】"

    /** 纯文本分类：返回 (库, sub_tag)，无法归类返回 null。 */
    fun classify(text: String): Pair<KnowledgeLibrary, String>? {
        val low = text.lowercase()
        if (low.isBlank()) return null
        // P1-12：权威子标签优先，禁止 WORK 抢词
        PRIORITY_RULES.forEach { rule ->
            if (rule.keywords.any { low.contains(it) }) return rule.library to rule.subTag
        }
        RULES.forEach { rule ->
            if (rule.keywords.any { low.contains(it) }) return rule.library to rule.subTag
        }
        return null
    }

    /** 兼容老接口：只返回库。 */
    fun classifyLibrary(question: String, answer: String = ""): KnowledgeLibrary? =
        classify(question + " " + answer.take(200))?.first

    /**
     * 四阶判定：先看深度关键词，再按内容长度分档。
     *
     * 2.1.1 P2-17：与打包脚本统一四阶长度分档——<90 L1、90..219 L2、220..419 L3、>=420 L4。
     */
    fun tierOf(title: String, content: String): KnowledgeStage {
        val text = title + " " + content
        listOf(KnowledgeStage.L4, KnowledgeStage.L3, KnowledgeStage.L2).forEach { stage ->
            if (TIER_HINTS[stage].orEmpty().any { text.contains(it) }) return stage
        }
        val n = content.length
        return when {
            n < 90 -> KnowledgeStage.L1
            n < 220 -> KnowledgeStage.L2
            n < 420 -> KnowledgeStage.L3
            else -> KnowledgeStage.L4
        }
    }

    /** 该 sub_tag 是否强制权威溯源（医疗 / 法律类，与所属一级领域无关）。 */
    fun needsAuthority(library: KnowledgeLibrary, subTags: List<String>): Boolean =
        subTags.any { it in AUTHORITY_SUB_TAGS }

    /** 来源域名是否属于权威白名单（2.1.1 P1-11：URI 取纯 host + 严格点边界）。 */
    fun isAuthoritativeSource(url: String): Boolean {
        val raw = url.trim()
        val host = runCatching { java.net.URI(raw).host?.lowercase() }.getOrNull()
            ?: Regex("^https?://([^/:?#]+)", RegexOption.IGNORE_CASE)
                .find(raw)?.groupValues?.getOrNull(1)?.substringAfterLast('@')?.lowercase()
            ?: return false
        val clean = host.removePrefix("[").substringBefore("]").substringBefore(":")
        return AUTHORITY_HOSTS.any { entry ->
            val d = entry.removePrefix(".")
            clean == d || clean.endsWith(".$d")
        }
    }

    /** 该库可用的 sub_tags（界面筛选 chips）。 */
    fun subTags(library: KnowledgeLibrary): List<String> = SUB_TAGS[library].orEmpty()
}
