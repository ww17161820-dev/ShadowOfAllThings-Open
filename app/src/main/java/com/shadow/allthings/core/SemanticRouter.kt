package com.shadow.allthings.core

import kotlin.math.sqrt

/**
 * 第 33 卡增强 · 端侧语义泛化路由内核（纯 Kotlin，零网络、零大模型依赖）。
 *
 * 三件武器：
 *  1. 字符 N-gram（2/3-gram）余弦相似度，口语不必命中标准关键词；
 *  2. 同义词扩展图谱，把「切线斜率 / 导数 / 微积分」归到同一语义簇；
 *  3. 多轮上下文指代补全，把「再算一个 / 那它呢」自动接回上一轮主题。
 *
 * 只做本地置信度判定；置信度不足时由上层决定是否联网走四阶求知。
 */
object SemanticRouter {

    /** 置信度阈值：低于 HIGH 视为本地泛化把握不足，可联网四阶求知补全。 */
    const val HIGH_CONFIDENCE = 0.55
    const val MIN_ROUTE = 0.30

    data class Doc(
        val id: String,
        val title: String,
        val keywords: List<String>,
        val text: String = ""
    )

    data class Hit(
        val id: String,
        val score: Double,
        val matchedTerms: List<String>
    )

    /** 同义词扩展图谱：任一词命中，整组词都进入语义扩展。 */
    private val SYNONYM_GROUPS: List<Set<String>> = listOf(
        // 五大页面与器官
        setOf("浏览器", "网页", "网站", "上网", "冲浪", "浏览", "看网页", "打开网页", "上上网"),
        setOf("连接", "设备", "配对", "局域网", "蓝牙", "智能家居", "物联网", "连一下", "智能灯泡", "音箱", "路由器"),
        setOf("武器库", "技能库", "技能卡", "技能", "工具箱", "工作台", "能力库", "积木"),
        setOf("知识库", "资料库", "百科", "查资料", "搜知识", "知识", "题库"),
        setOf("主体", "首页", "主界面", "主页", "回首页", "主页面"),
        setOf("清理", "清缓存", "释放内存", "清垃圾", "腾内存", "加速"),
        setOf("自检", "体检", "状态", "检查系统", "诊断系统", "健康检查"),
        setOf("电量", "电池", "生命体征", "温度", "内存", "发热", "耗电"),
        setOf("截屏", "截图", "看屏", "识屏", "屏幕识别", "屏幕内容"),

        // 24 学科
        setOf("数学", "求导", "导数", "微积分", "微分", "斜率", "切线", "变化率", "方程", "矩阵", "行列式", "概率", "代数", "几何", "求解"),
        setOf("物理", "速度", "加速度", "位移", "力学", "欧姆", "电压", "电阻", "电流", "功率", "电路", "牛顿", "动能", "重力"),
        setOf("化学", "配平", "方程式", "分子量", "摩尔质量", "化学反应", "反应物", "生成物"),
        setOf("生物", "遗传", "DNA", "RNA", "基因", "碱基", "密码子", "育种", "作物", "孟德尔", "氨基酸"),
        setOf("天文", "地理", "经纬度", "大圆距离", "时区", "轨道", "行星", "开普勒", "距离", "太阳"),
        setOf("历史", "时间轴", "年代", "文献", "词频", "古籍", "文本分析", "朝代", "战争"),
        setOf("哲学", "逻辑", "三段论", "命题", "真值表", "推理有效性", "苏格拉底", "论证", "悖论"),
        setOf("法律", "合同", "协议", "条款", "违约金", "押金", "退租", "租房", "霸王条款", "诉讼时效", "赔偿", "签约", "合法", "维权"),
        setOf("经济", "金融", "复利", "贷款", "利率", "理财", "利息", "投资", "收益", "基金", "房贷", "存钱", "本金"),
        setOf("医学", "健康", "血压", "血糖", "心率", "体温", "药理", "药物", "用药", "禁忌", "生病", "看病", "肚子疼", "头疼", "吃药", "医院", "处方", "症状", "药"),
        setOf("心理", "认知偏差", "沉没成本", "确认偏误", "锚定", "损失厌恶", "压力", "情绪", "焦虑", "沟通", "行为", "偏误"),
        setOf("五险一金", "个税", "工资", "社保", "公积金", "政务", "民生", "养老金", "到手", "扣税", "薪资", "纳税"),
        setOf("算法", "复杂度", "大O", "时间复杂度", "空间复杂度", "嵌套循环", "递归", "排序复杂度", "性能", "循环"),
        setOf("软件工程", "造物", "项目骨架", "架构设计", "生成工程", "多文件", "脚手架", "写个项目", "开发一个系统", "搭架子", "代码文件", "工程架构"),
        setOf("数据库", "SQL", "索引", "慢查询", "表结构", "诊断SQL", "查询慢", "数据表", "查起来慢", "卡顿", "变慢", "提速"),
        setOf("硬件", "嵌入式", "电路", "分压", "滤波", "PWM", "芯片", "单片机", "电阻电容", "RC", "输出电压"),
        setOf("密码学", "加密", "解密", "Base64", "Hex", "JWT", "哈希", "密钥强度", "ROT13", "编码", "密文"),
        setOf("安全审计", "审计脚本", "危险命令", "钓鱼", "流量", "数据包", "代码审计", "安全检查", "删库", "恶意"),
        setOf("博弈", "纳什均衡", "囚徒困境", "胜率", "蒙特卡洛", "博弈论", "策略", "背叛"),
        setOf("游戏数值", "伤害期望", "暴击", "CD", "冷却", "技能循环", "DPS", "伤害", "技能时间轴"),
        setOf("故障树", "根因", "根因反推", "FTA", "无法联网", "断网", "告警", "故障", "排查", "根因分析"),
        setOf("报错", "日志", "异常", "修复脚本", "崩溃", "错误日志", "闪退", "报错日志", "日志诊断"),
        setOf("财务", "利润", "毛利率", "成本", "收入", "数据透视", "报表", "商业财务", "费用", "营收", "透视"),
        setOf("项目管理", "甘特图", "CPM", "排期", "关键路径", "项目进度", "任务排期", "工期", "任务")
    )

    private val termToGroup: Map<String, Set<String>> = HashMap<String, Set<String>>().apply {
        SYNONYM_GROUPS.forEach { group ->
            group.forEach { term -> put(term.lowercase(), group) }
        }
    }

    private val REFERENCE_STARTS = listOf("它", "这个", "那个", "继续", "再来", "还有", "换成", "那", "再")
    private val REFERENCE_CONTAINS = listOf("刚才", "上面", "前面", "它")
    private val FOLLOW_UPS = listOf("详细点", "为什么", "怎么算", "举个例子", "继续说", "然后呢", "还有呢", "展开说说")
    private val QUESTION_HINTS = listOf(
        "?", "？", "怎么", "为什么", "如何", "是什么", "多少", "能不能", "可不可以", "可以吗",
        "吗", "请问", "帮我看", "分析", "诊断", "排查", "算一下", "求", "解释", "原理"
    )

    fun normalize(text: String): String =
        text.lowercase().replace(Regex("[\\s\\p{Punct}，。！？、；：“”‘’（）《》【】·…—]+"), "")

    private fun grams(text: String, n: Int): List<String> {
        val s = normalize(text)
        if (s.length < n) return if (s.isEmpty()) emptyList() else listOf(s)
        return (0..s.length - n).map { s.substring(it, it + n) }
    }

    /** 字符 2-gram + 3-gram 余弦相似度，中文不需要分词即可泛化。 */
    fun ngramSimilarity(a: String, b: String): Double {
        val ga = grams(a, 2) + grams(a, 3)
        val gb = grams(b, 2) + grams(b, 3)
        if (ga.isEmpty() || gb.isEmpty()) return 0.0
        val ca = HashMap<String, Int>()
        val cb = HashMap<String, Int>()
        ga.forEach { ca[it] = (ca[it] ?: 0) + 1 }
        gb.forEach { cb[it] = (cb[it] ?: 0) + 1 }
        var dot = 0.0
        var na = 0.0
        var nb = 0.0
        ca.forEach { (k, v) -> na += v * v.toDouble(); val o = cb[k]; if (o != null) dot += v * o.toDouble() }
        cb.forEach { (_, v) -> nb += v * v.toDouble() }
        if (na == 0.0 || nb == 0.0) return 0.0
        return (dot / (sqrt(na) * sqrt(nb))).coerceIn(0.0, 1.0)
    }

    /** 把文本做同义词扩展，返回扩展后的词集合（保留原文本）。 */
    fun expandTerms(text: String): Set<String> {
        val t = text.lowercase()
        val out = LinkedHashSet<String>()
        val norm = normalize(text)
        if (norm.isNotEmpty()) out.add(norm)
        t.split(Regex("[\\s，。！？、；：,.!?;:]+")).filter { it.isNotBlank() }.forEach { out.add(it) }
        SYNONYM_GROUPS.forEach { group ->
            if (group.any { t.contains(it.lowercase()) || norm.contains(normalize(it)) }) {
                out.addAll(group)
            }
        }
        return out
    }

    /** 同义词扩展后的语义相关度：词项命中 + 字符 n-gram 相似度混合。 */
    fun relevance(query: String, target: String): Double {
        if (query.isBlank() || target.isBlank()) return 0.0
        val qNorm = normalize(query)
        val tNorm = normalize(target)
        if (qNorm.isEmpty() || tNorm.isEmpty()) return 0.0
        if (qNorm.contains(tNorm) || tNorm.contains(qNorm)) return 1.0
        val qTerms = expandTerms(query)
        val tTerms = expandTerms(target)
        var hit = 0.0
        var total = 0.0
        tTerms.forEach { term ->
            val nt = normalize(term)
            if (nt.length < 2) return@forEach
            total += nt.length.coerceAtMost(6)
            if (qTerms.any { it.length >= 2 && (it.contains(nt) || nt.contains(it)) }) {
                hit += nt.length.coerceAtMost(6)
            }
        }
        val tokenScore = if (total > 0.0) hit / total else 0.0
        val sim = ngramSimilarity(query, target)
        return (0.55 * tokenScore + 0.45 * sim).coerceIn(0.0, 1.0)
    }

    /** 从候选文档里选出最匹配的一项；低于阈值返回 null。 */
    fun best(query: String, docs: List<Doc>, threshold: Double = MIN_ROUTE): Hit? {
        if (query.isBlank() || docs.isEmpty()) return null
        var bestDoc: Doc? = null
        var bestScore = 0.0
        var bestMatched = emptyList<String>()
        val expandedQuery = expandTerms(query)
        docs.forEach { doc ->
            val matched = ArrayList<String>()
            var kwScore = 0.0
            val kwScores = ArrayList<Double>()
            doc.keywords.forEach { kw ->
                val nk = normalize(kw)
                if (nk.length < 2) return@forEach
                val kLower = kw.lowercase()
                val exact = query.lowercase().contains(kLower) || expandedQuery.any { it.contains(kLower) }
                val score = if (exact) {
                    matched.add(kw)
                    0.85 + 0.03 * nk.length.coerceAtMost(5)
                } else {
                    ngramSimilarity(query, kw) * 0.55
                }
                kwScores.add(score.coerceAtMost(1.0))
            }
            val top = kwScores.sortedDescending().take(3)
            if (top.isNotEmpty()) kwScore = top.average()
            val textSim = ngramSimilarity(query, doc.title + " " + doc.text)
            val titleSim = ngramSimilarity(query, doc.title)
            val score = (0.68 * kwScore + 0.22 * maxOf(textSim, titleSim) + 0.10 * titleSim).coerceIn(0.0, 1.0)
            if (score > bestScore) {
                bestScore = score
                bestDoc = doc
                bestMatched = matched.take(5)
            }
        }
        val doc = bestDoc ?: return null
        if (bestScore < threshold) return null
        return Hit(doc.id, bestScore, bestMatched)
    }

    /** 是否需要借助上一轮上下文补全。 */
    fun needsContext(query: String): Boolean {
        val q = query.trim()
        if (q.isEmpty()) return false
        if (FOLLOW_UPS.any { q == it || q.startsWith(it) }) return true
        if (REFERENCE_STARTS.any { q.startsWith(it) }) return true
        if (q.endsWith("呢") || q.endsWith("呢？") || q.endsWith("呢?")) return true
        return REFERENCE_CONTAINS.any { q.contains(it) }
    }

    /** 赋值参数正则：x=2 / R1=1000 / vin=5（长度前缀编码与幂等键无关，仅用于参数覆盖）。 */
    private val assignParam = Regex("([A-Za-z_][A-Za-z0-9_]*)\\s*=\\s*(-?\\d+(?:\\.\\d+)?)")

    /**
     * 多轮上下文指代自动补全：把「再算一个 / 那它呢」接回上一轮主题。
     *
     * 2.1.1 P1-7：本轮新输入的赋值参数（如新 x=3）必须覆盖上一轮同名参数（旧 x=2），
     * 否则模型会拿到两个互相矛盾的 x 而算错。
     */
    fun complete(query: String, history: List<String>): String {
        val q = query.trim()
        if (q.isEmpty() || history.isEmpty()) return q
        var prev = history.asReversed().firstOrNull { it.isNotBlank() } ?: return q
        if (!needsContext(q)) return q
        if (q.contains(prev.trim()) || prev.contains(q)) return q
        val fresh = assignParam.findAll(q).map { it.groupValues[1].lowercase() to it.groupValues[2] }.toMap()
        if (fresh.isNotEmpty()) {
            prev = assignParam.replace(prev) { m ->
                val key = m.groupValues[1].lowercase()
                if (fresh.containsKey(key)) "" else m.value
            }.replace(Regex("\\s+"), " ").trim()
        }
        if (prev.isBlank()) return q
        return "$prev $q"
    }

    fun isQuestionLike(text: String): Boolean {
        val t = text.trim()
        return QUESTION_HINTS.any { t.contains(it) }
    }

    /** 本地置信度不足且联网、像知识问题时，无感转四阶求知。 */
    fun shouldEscalate(confidence: Double, online: Boolean, questionLike: Boolean): Boolean =
        online && questionLike && confidence < HIGH_CONFIDENCE
}
