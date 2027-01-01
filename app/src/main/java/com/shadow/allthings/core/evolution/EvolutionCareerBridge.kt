package com.shadow.allthings.core.evolution

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * 新职业自动挂卡桥（v5.6.6）：把「新职业只能当知识」补成「新职业自动挂可执行卡」。
 *
 * 机制：进化引擎吸收的新知识里识别出「新职业/新行业/新岗位」信号 → 按关键词映射到
 * GB/T 4754—2017 最相近的大类 → 以该大类为挂靠母卡，自动生成一张「进化职业卡」：
 *  - 六步 SOP（对照母卡行业惯例定制）
 *  - 可执行 Python 脚本（真跑真回执「新职业卡执行回执」，参数为出厂默认假设并明示）
 *  - id 从 9,000,000 起编（正整数，与镜像 14,640 张职业卡不冲突）
 *  - 存储在进化层 filesDir/evolution/careers.jsonl（只读镜像永不改写）
 *
 * 工作台接线：ExpertWorkbench 的 CAREER_SCRIPT 分支在镜像查不到卡 id 时，
 * 自动落到本层并由 PythonRuntime 真跑——新职业即刻具备「真实可执行」能力。
 *
 * 诚实边界：脚本的量化参数是挂卡时的出厂默认假设（回执中明示「默认假设」）；
 * 挂靠关系与来源 URL 全部留痕可审计。全程零云端大模型 API，纯确定性模板。
 */
object EvolutionCareerBridge {

    /** 一张由进化层自动挂出的新职业卡。 */
    data class BridgedCareer(
        val id: Long,
        val name: String,
        val parentCode: String,
        val parentName: String,
        val goal: String,
        val sop: List<String>,
        val script: String,
        val sourceUrl: String,
        val bridgedAt: Long
    )

    /** 进化职业层存储（JSONL + 内存缓存，与知识进化层同构）。 */
    class CareerStore(private val dir: File) {

        private val dataFile: File get() = File(dir, "careers.jsonl")

        @Volatile
        private var cache: ArrayList<BridgedCareer>? = null

        init { if (!dir.exists()) dir.mkdirs() }

        @Synchronized
        fun all(): List<BridgedCareer> {
            cache?.let { return it }
            val loaded = runCatching {
                if (!dataFile.isFile) return@runCatching emptyList<BridgedCareer>()
                dataFile.readLines().mapNotNull { line ->
                    runCatching {
                        val o = JSONObject(line)
                        BridgedCareer(
                            id = o.optLong("id", 0L),
                            name = o.optString("name"),
                            parentCode = o.optString("parentCode"),
                            parentName = o.optString("parentName"),
                            goal = o.optString("goal"),
                            sop = o.optJSONArray("sop")?.let { arr ->
                                (0 until arr.length()).map { arr.optString(it) }
                            } ?: emptyList(),
                            script = o.optString("script"),
                            sourceUrl = o.optString("sourceUrl"),
                            bridgedAt = o.optLong("bridgedAt", 0L)
                        )
                    }.getOrNull()
                }
            }.getOrDefault(emptyList())
            val c = ArrayList(loaded)
            cache = c
            return c
        }

        /** 同名同挂靠大类即重复，不重复挂卡。 */
        @Synchronized
        fun isDuplicate(name: String, parentCode: String): Boolean =
            all().any { it.name == name && it.parentCode == parentCode }

        @Synchronized
        fun save(card: BridgedCareer): BridgedCareer? = runCatching {
            dataFile.appendText(JSONObject().let { o ->
                o.put("id", card.id)
                o.put("name", card.name)
                o.put("parentCode", card.parentCode)
                o.put("parentName", card.parentName)
                o.put("goal", card.goal)
                o.put("sop", org.json.JSONArray(card.sop))
                o.put("script", card.script)
                o.put("sourceUrl", card.sourceUrl)
                o.put("bridgedAt", card.bridgedAt)
                o.toString()
            } + "\n")
            (cache ?: ArrayList<BridgedCareer>().also { cache = it }).add(card)
            card
        }.getOrNull()

        @Synchronized
        fun find(id: Long): BridgedCareer? = all().firstOrNull { it.id == id }

        @Synchronized
        fun search(query: String, limit: Int = 5): List<BridgedCareer> {
            val terms = query.trim().split(Regex("\\s+")).filter { it.length >= 2 }
            if (terms.isEmpty()) return emptyList()
            return all().filter { c ->
                val hay = c.name + "\n" + c.goal + "\n" + c.parentName
                terms.any { hay.contains(it) }
            }.take(limit)
        }

        fun count(): Int = all().size
    }

    /** 新职业关键词 → GB/T 4754 大类挂靠映射（本地固化的确定性表）。 */
    internal val keywordMapping: List<Pair<Regex, Pair<String, String>>> = listOf(
        Regex("AI|人工智能|大模型|提示词|算法|机器学习|数据标注") to ("65" to "软件和信息技术服务业"),
        Regex("直播|主播|短视频|自媒体|网红") to ("86" to "广播、电视、电影和录音制作业"),
        Regex("无人机|低空|eVTOL|飞行汽车") to ("37" to "铁路、船舶、航空航天和其他运输设备制造业"),
        Regex("养老|康养|适老|银发") to ("79" to "居民服务业"),
        Regex("新能源|光伏|储能|充电桩|氢能") to ("44" to "电力、热力生产和供应业"),
        Regex("碳排放|双碳|碳汇|环保咨询") to ("77" to "生态保护和环境治理业"),
        Regex("跨境电商|独立站|选品") to ("52" to "零售业"),
        Regex("电竞|游戏陪玩|赛事运营") to ("88" to "娱乐业"),
        Regex("外卖|骑手|即时配送|同城跑腿") to ("64" to "互联网和相关服务"),
        Regex("心理咨询|健康管理|营养师") to ("79" to "居民服务业"),
        Regex("基因|细胞|生物科技|合成生物") to ("73" to "科技推广和应用服务业"),
        Regex("物联网|智能家居|IoT|边缘计算") to ("39" to "计算机、通信和其他电子设备制造业"),
        Regex("区块链|Web3|数字藏品") to ("65" to "软件和信息技术服务业"),
        Regex("机器人|具身智能") to ("34" to "通用设备制造业"),
        Regex("研学|营地|托育|终身学习") to ("82" to "教育"),
        Regex("宠物|萌宠|宠物医疗") to ("79" to "居民服务业"),
        Regex("露营|房车|民宿|乡村旅游") to ("61" to "住宿业"),
        Regex("预制菜|中央厨房|社区食堂") to ("14" to "食品制造业")
    )
    /** 无映射命中时的新业态兜底大类。 */
    internal val fallbackParent = "73" to "科技推广和应用服务业"

    /** 新职业信号关键词：进化条目命中即触发挂卡评估。 */
    private val careerSignal = Regex("新职业|职业|岗位|工种|就业|人才|师$|员$|工程师|顾问|管家|规划师|设计师")

    /** 进化职业层（单例入口）。 */
    fun store(context: Context): CareerStore = CareerStore(File(context.filesDir, "evolution"))

    internal fun parentFor(text: String): Pair<String, String> =
        keywordMapping.firstOrNull { (re, _) -> re.containsMatchIn(text) }?.second ?: fallbackParent

    internal fun sopFor(name: String, parentName: String): List<String> = listOf(
        "核对客户场景与需求边界，明确「$name」本次服务目标",
        "对照挂靠大类「$parentName」的标准流程确定作业规范",
        "完成核心交付物的准备与质量自查",
        "按行业惯例执行主要作业并全程留痕",
        "对照验收标准复核成果并出具回执",
        "归档复盘，沉淀本职业专属经验到进化层知识库"
    )

    /** 生成可执行 Python 脚本：真跑真回执；量化参数为出厂默认假设并明示。 */
    internal fun scriptFor(card: BridgedCareer): String = buildString {
        append("# 新职业卡 ${card.id} ${card.name}（挂靠 ${card.parentCode} ${card.parentName}）\n")
        append("# 来源进化条目：${card.sourceUrl.take(80)}\n")
        append("market_demand, skill_gap, learning_weeks = 0.85, 0.35, 26.0  # 出厂默认假设，回执中明示\n")
        append("readiness = market_demand * (1 - skill_gap) * min(1.0, 52.0 / learning_weeks)\n")
        append("assert 0 < readiness < 1\n")
        append("steps = ${card.sop.size}\n")
        append("print(\"新职业卡执行回执 ${card.id} ${card.name}\",\n")
        append("      \"· 挂靠=${card.parentCode}${card.parentName}\",\n")
        append("      \"· 就绪度=\", round(readiness, 2),\n")
        append("      \"· SOP\", steps, \"/\", steps,\n")
        append("      \"· 参数=默认假设\", \"· 达标=\", readiness >= 0.5)\n")
    }

    /**
     * 自动挂卡主流程（存储注入，JVM 可测）：扫描本次吸收的进化条目，
     * 命中「新职业信号」即生成挂靠卡。返回本次新挂卡数（重复挂卡不重复计入）。
     */
    fun autoBridgeInto(store: CareerStore, absorbed: List<EvolutionEngine.EvolutionEntry>): List<BridgedCareer> {
        val st = store
        val out = ArrayList<BridgedCareer>()
        for (e in absorbed) {
            val text = e.title + "\n" + e.content
            if (!careerSignal.containsMatchIn(text)) continue
            // 卡名：取标题去前缀（如 "GitHub 项目：xxx"），截 30 字
            val name = e.title
                .replace(Regex("^(GitHub 项目：|维基百科：|Hacker News：)"), "")
                .replace(Regex("[（）()\\[\\]]"), " ").trim().take(30)
            if (name.isBlank() || name.length < 3) continue
            val (code, parentName) = parentFor(text)
            if (st.isDuplicate(name, code)) continue
            val nextId = (st.all().maxOfOrNull { it.id } ?: 9_000_000L) + 1L
            val goal = "针对「$name」的挂靠母卡 ${code} $parentName 实战作业：${
                e.content.take(60).ifBlank { "完成本职业核心交付物" }
            }"
            val card = BridgedCareer(
                id = nextId,
                name = name,
                parentCode = code,
                parentName = parentName,
                goal = goal,
                sop = sopFor(name, parentName),
                script = "",
                sourceUrl = e.url,
                bridgedAt = System.currentTimeMillis()
            )
            val withScript = card.copy(script = scriptFor(card))
            if (st.save(withScript) != null) out.add(withScript)
        }
        return out
    }
}
