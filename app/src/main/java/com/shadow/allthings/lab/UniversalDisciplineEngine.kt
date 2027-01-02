package com.shadow.allthings.lab

import com.shadow.allthings.cas.CasEngine
import com.shadow.allthings.core.ShadowRuntime
import com.shadow.allthings.data.CareerCard
import com.shadow.allthings.data.KnowledgeEntry
import com.shadow.allthings.script.JsRuntime
import com.shadow.allthings.script.QuickJsBridge
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/** 全学科统一总引擎的一条公式模型（可求值模型带 ASCII eval_expr）。 */
data class FormulaModel(
    val name: String,
    val expr: String,
    val note: String,
    val vars: List<String> = emptyList(),
    val evalExpr: String = "",
    val aliases: Map<String, List<String>> = emptyMap(),
    val unit: String = ""
)

/** 一级学科完整卡：定义、公理/定律、公式、工具、场景、职业联动与执业边界。 */
data class FirstLevelDiscipline(
    val id: String,
    val code: String,
    val index: Int,
    val name: String,
    val category: String,
    val categoryCode: String,
    val keywords: List<String>,
    val definition: String,
    val axioms: List<String>,
    val tools: List<String>,
    val applications: List<String>,
    val careers: List<String>,
    val certifications: List<String>,
    val boundary: String,
    val distilledCard: String,
    val formulas: List<FormulaModel>,
    val externalSource: String = ""
)

data class DisciplineMatch(
    val discipline: FirstLevelDiscipline,
    val confidence: Double,
    val matched: List<String>
)

data class CareerLink(
    val name: String,
    val kind: String,
    val industry: String,
    val sop: String,
    val source: String,
    val boundary: String
)

data class KnowledgeSnippet(
    val title: String,
    val content: String,
    val source: String,
    val evidence: String
)

data class UniversalResult(
    val ok: Boolean,
    val discipline: FirstLevelDiscipline?,
    val title: String,
    val output: String,
    val harness: String,
    val elapsedMs: Long,
    val error: String = "",
    val matchedTerms: List<String> = emptyList(),
    val selectedFormula: FormulaModel? = null,
    val providedParams: Map<String, Double> = emptyMap(),
    val computedValue: String = "",
    val careers: List<CareerLink> = emptyList(),
    val knowledge: List<KnowledgeSnippet> = emptyList(),
    val boundaryNote: String = "",
    val pythonUsed: Boolean = false,
    val mountedSources: List<String> = emptyList()
)

data class CategoryCoverage(
    val label: String,
    val code: String,
    val disciplineCount: Int,
    val names: List<String>
)

data class ExternalMountInfo(
    val id: String,
    val name: String,
    val uri: String,
    val entryCount: Int,
    val loadedAt: Long,
    val note: String
)

/**
 * v2.3.3 统一全学科知识、公式推演与职业联动总引擎。
 *
 * 整合：1) 118 一级学科蒸馏知识库（14 大门类，资产 disciplines/universal_disciplines.json）；
 * 2) CasEngine 符号代数/求导/数值求值；3) QuickJS/Rhino 与 Python 沙箱复核；
 * 4) 专业公式模型库（125+ 公式，可求值模型带变量别名）；5) 职业卡查询回调（生产环境接入 14,640 张卡）；
 * 6) 外置扩展知识库热挂载（本地/U盘扩展包运行时追加，不删改内置数据）。
 */
object UniversalDisciplineResultFactory {
    fun failure(query: String, error: String, elapsedMs: Long = 0): UniversalResult =
        UniversalResult(false, null, "全学科总引擎", query.take(80), "CAS-Kotlin", elapsedMs, error = error.ifBlank { "全学科引擎执行失败" })
}

object UniversalDisciplineEngine {

    @Volatile private var runtime: ShadowRuntime? = null

    /** 装配层注入核心运行时（仅用于资产读取；未注入时回落 JVM 工作目录/类路径）。 */
    fun attach(runtime: ShadowRuntime) {
        this.runtime = runtime
    }
    const val VERSION = "2.3.3-all-disciplines"
    const val CARD_ID = OmniDisciplineLab.CARD_ID
    const val ASSET_PATH = "disciplines/universal_disciplines.json"
    const val EXPECTED_CATEGORY_COUNT = 14
    const val MIN_FIRST_LEVEL_DISCIPLINES = 110

    private val lock = Any()
    @Volatile private var baseLoaded = false
    private var baseDisciplines: List<FirstLevelDiscipline> = emptyList()
    private val externalDisciplines = ArrayList<FirstLevelDiscipline>()
    private val mountInfos = ArrayList<ExternalMountInfo>()

    val disciplines: List<FirstLevelDiscipline>
        get() {
            ensureLoaded()
            synchronized(lock) { return baseDisciplines + externalDisciplines }
        }
    val mounts: List<ExternalMountInfo>
        get() = synchronized(lock) { mountInfos.toList() }
    val categoryCount: Int get() = disciplines.map { it.category }.distinct().size
    val formulaCount: Int get() = disciplines.sumOf { it.formulas.size }

    /** 强制从 JSON 文本加载基础学科库（测试/预加载用）。 */
    fun loadFromJson(jsonText: String) {
        val parsed = parseDisciplines(jsonText, "base")
        require(parsed.isNotEmpty()) { "全学科数据为空" }
        synchronized(lock) {
            baseDisciplines = parsed
            baseLoaded = true
        }
    }

    /** 仅测试重置用：清空内存挂载和基础缓存。 */
    fun resetRuntimeForTest() {
        synchronized(lock) {
            baseLoaded = false
            baseDisciplines = emptyList()
            externalDisciplines.clear()
            mountInfos.clear()
        }
    }

    /** 通用 JSON 解析：支持根对象 disciplines 数组或根数组。 */
    fun parseDisciplines(jsonText: String, origin: String = "base"): List<FirstLevelDiscipline> {
        val root = jsonText.trim()
        if (root.isEmpty()) return emptyList()
        val array: JSONArray = if (root.startsWith("[")) JSONArray(root) else JSONObject(root).optJSONArray("disciplines") ?: JSONArray()
        val out = ArrayList<FirstLevelDiscipline>(array.length())
        for (i in 0 until array.length()) {
            val o = array.optJSONObject(i) ?: continue
            val name = o.optString("name").trim()
            val code = o.optString("code").ifBlank { "EXT-${i + 1}" }.trim()
            val category = o.optString("category").trim().ifBlank { "交叉学科" }
            val def = o.optString("definition").trim()
            val formulas = ArrayList<FormulaModel>()
            val fa = o.optJSONArray("formulas") ?: JSONArray()
            for (j in 0 until fa.length()) {
                val f = fa.optJSONObject(j) ?: continue
                val vars = ArrayList<String>()
                f.optJSONArray("vars")?.let { va -> for (k in 0 until va.length()) vars.add(va.optString(k)) }
                val aliases = LinkedHashMap<String, List<String>>()
                f.optJSONObject("aliases")?.let { ao ->
                    for (key in ao.keys()) aliases[key] = listOf(ao.optString(key))
                }
                formulas.add(
                    FormulaModel(
                        name = f.optString("name", "公式"),
                        expr = f.optString("expr"),
                        note = f.optString("note"),
                        vars = vars,
                        evalExpr = f.optString("eval_expr"),
                        aliases = aliases,
                        unit = f.optString("unit")
                    )
                )
            }
            if (name.isBlank() && def.isBlank() && formulas.isEmpty()) continue
            val id = if (origin == "base") o.optString("id").ifBlank { code } else "ext:$origin:$code"
            out.add(
                FirstLevelDiscipline(
                    id = id,
                    code = code,
                    index = o.optInt("index", i + 1),
                    name = name.ifBlank { code },
                    category = category,
                    categoryCode = o.optString("category_code").ifBlank { "EXT" },
                    keywords = o.optJSONArray("keywords")?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() } } ?: emptyList(),
                    definition = def.ifBlank { o.optString("distilled_card") },
                    axioms = strings(o, "axioms"),
                    tools = strings(o, "tools"),
                    applications = strings(o, "applications"),
                    careers = strings(o, "careers"),
                    certifications = strings(o, "certifications"),
                    boundary = o.optString("boundary"),
                    distilledCard = o.optString("distilled_card").ifBlank { def },
                    formulas = formulas,
                    externalSource = if (origin == "base") "" else origin
                )
            )
        }
        return out
    }

    private fun strings(o: JSONObject, key: String): List<String> {
        val a = o.optJSONArray(key) ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optString(it).takeIf { s -> s.isNotBlank() } }
    }

    private fun ensureLoaded() {
        if (baseLoaded) return
        synchronized(lock) {
            if (baseLoaded) return
            val text = readAssetText()
            val parsed = parseDisciplines(text, "base")
            check(parsed.size >= MIN_FIRST_LEVEL_DISCIPLINES) { "一级学科数据不足：${parsed.size}" }
            check(parsed.map { it.category }.distinct().size == EXPECTED_CATEGORY_COUNT) { "学科门类数量异常" }
            baseDisciplines = parsed
            baseLoaded = true
        }
    }

    private fun readAssetText(): String {
        // 1) Android 资产（生产环境）
        runCatching {
            val ctx = runtime?.appContext ?: error("核心运行时未就绪")
            ctx.assets.open(ASSET_PATH).bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrNull()?.let { if (it.isNotBlank()) return it }
        // 2) JVM 单测工作目录
        for (p in listOf("src/main/assets/$ASSET_PATH", "app/src/main/assets/$ASSET_PATH", "../app/src/main/assets/$ASSET_PATH")) {
            val f = File(p)
            if (f.exists()) return f.readText(Charsets.UTF_8)
        }
        // 3) 类路径资源（测试打包场景）
        javaClass.classLoader?.getResourceAsStream(ASSET_PATH)?.bufferedReader(Charsets.UTF_8)?.use { return it.readText() }
        error("找不到全学科资产 $ASSET_PATH；请确认 APK 资产或工作目录")
    }

    fun find(key: String): FirstLevelDiscipline? {
        val k = key.trim().lowercase(Locale.ROOT)
        if (k.isEmpty()) return null
        return disciplines.firstOrNull {
            it.id.lowercase(Locale.ROOT) == k || it.code.lowercase(Locale.ROOT) == k ||
                it.name.lowercase(Locale.ROOT) == k
        } ?: disciplines.firstOrNull { it.name.lowercase(Locale.ROOT).contains(k) || k.contains(it.name.lowercase(Locale.ROOT)) }
    }

    fun categoryCoverage(): List<CategoryCoverage> {
        val ds = disciplines
        return ds.groupBy { it.category }.map { (cat, list) ->
            CategoryCoverage(cat, list.firstOrNull()?.categoryCode ?: "", list.size, list.map { it.name })
        }
    }

    /** 14 门类 118 一级学科总览（不省略、不截断）。 */
    fun overviewText(): String {
        val ds = disciplines
        val sb = StringBuilder()
        sb.append("【全学科总引擎 · 14 大学科门类 · ${ds.size} 个一级学科】\n")
        sb.append("标准口径：").append("对齐全球通用学科分类框架与国务院学位委员会/教育部学科目录口径（14 门类）；具体学位授予与专业目录以主管部门最新文件为准，非官方授权。\n")
        sb.append("公式模型：共 ${ds.sumOf { it.formulas.size }} 条；外置热挂载：${mounts.size} 个\n")
        for (cov in categoryCoverage()) {
            sb.append("\n▌${cov.label}（${cov.code}，${cov.disciplineCount} 个）\n")
            sb.append(cov.names.joinToString("、")).append('\n')
        }
        return sb.toString().trim()
    }

    fun route(query: String, history: String = ""): DisciplineMatch? {
        val q = normalize(query)
        if (q.isBlank()) return null
        val scored = ArrayList<DisciplineMatch>()
        for (d in disciplines) {
            var score = 0.0
            val hits = ArrayList<String>()
            val dn = d.name.lowercase(Locale.ROOT)
            if (q == dn || q == d.code.lowercase(Locale.ROOT) || q == d.id.lowercase(Locale.ROOT)) score += 20.0
            else if (dn.length >= 2 && q.contains(dn)) { score += 12.0; hits.add(d.name) }
            else if (dn.length >= 2 && normalize(history).contains(dn)) { score += 5.0; hits.add("历史:$dn") }
            for (kw in d.keywords) {
                val k = kw.lowercase(Locale.ROOT)
                if (k.length < 2) continue
                if (q.contains(k)) {
                    score += if (k == d.name.lowercase(Locale.ROOT)) 10.0 else if (k.any { it.code in 0x4e00..0x9fff }) 2.5 + k.length * 0.3 else 0.8
                    hits.add(kw)
                }
            }
            // 公式名称/表达式命中也可路由（如“牛顿第二定律 F=ma”）
            for (f in d.formulas) {
                val fn = normalize(f.name)
                if (fn.length >= 2 && q.contains(fn)) { score += 4.0; hits.add("公式:${f.name}") }
                val fe = normalize(f.expr)
                if (fe.length >= 4 && q.contains(fe)) { score += 4.0; hits.add("公式:${f.name}") }
            }
            if (score > 0) {
                val conf = (score / 20.0).coerceIn(0.0, 1.0)
                scored.add(DisciplineMatch(d, conf, hits.distinct().take(8)))
            }
        }
        return scored.maxByOrNull { it.confidence }?.takeIf { it.confidence >= 0.12 }
    }

    private fun normalize(s: String): String = s.trim().lowercase(Locale.ROOT)
        .replace('：', ':').replace('，', ',').replace('。', '.')
        .replace(Regex("\\s+"), " ")

    /**
     * 统一求解：学科蒸馏精髓卡 + 公式模型/现场计算 + 职业 SOP 联动 + 证据/执业边界。
     * 同步路径使用 CAS-Kotlin → QuickJS → Rhino 兜底；Python 复核由 solveWithSandbox 完成。
     */
    fun solve(
        query: String,
        disciplineId: String? = null,
        history: String = "",
        careerLookup: ((String, Int) -> List<CareerCard>)? = null,
        knowledgeLookup: ((String) -> List<KnowledgeEntry>)? = null
    ): UniversalResult {
        val started = System.currentTimeMillis()
        val raw = query.trim()
        if (raw.isBlank()) {
            return UniversalResult(false, null, "全学科总引擎", "", "CAS-Kotlin", 0, "问题为空")
        }
        val wantsOverview = listOf("全学科", "学科总览", "14 门类", "14个门类", "一级学科目录", "有哪些学科", "全部学科", "专业目录", "学科列表")
            .any { raw.contains(it) }
        val matched = when {
            disciplineId != null -> find(disciplineId)?.let { DisciplineMatch(it, 1.0, listOf("指定:$disciplineId")) }
            else -> route(raw, history)
        }
        if (matched == null) {
            if (wantsOverview) {
                val text = overviewText()
                return UniversalResult(true, null, "全学科总览", text, "CAS-Kotlin", System.currentTimeMillis() - started,
                    mountedSources = mounts.map { it.name })
            }
            val suggestions = disciplines.flatMap { it.keywords + it.name }.filter { it.length >= 2 && normalize(raw).contains(normalize(it)) }.distinct().take(5)
            return UniversalResult(false, null, "全学科总引擎", "", "CAS-Kotlin", System.currentTimeMillis() - started,
                error = "未能匹配具体一级学科，请补充学科名/关键词" + if (suggestions.isNotEmpty()) "（可能相关：${suggestions.joinToString("、")}）" else "")
        }
        val d = matched.discipline
        val sb = StringBuilder()
        sb.append("【全学科总引擎 · ${d.name}（${d.code}）｜${d.category}】\n")
        if (d.externalSource.isNotBlank()) sb.append("【外置热挂载来源】${d.externalSource}\n")
        sb.append("【蒸馏精髓卡】").append(d.distilledCard).append('\n')
        sb.append("【公理/定律】").append(d.axioms.joinToString("；")).append('\n')
        sb.append("【研究工具】").append(d.tools.joinToString("、")).append('\n')
        sb.append("【应用场景】").append(d.applications.joinToString("、")).append('\n')

        // ---- 公式模型与现场计算 ----
        val harness = StringBuilder("CAS-Kotlin")
        var selectedFormula: FormulaModel? = null
        var provided = emptyMap<String, Double>()
        var computed = ""
        var formulaError = ""
        val formula = chooseFormula(d, raw)
        selectedFormula = formula
        if (formula != null) {
            sb.append("【公式模型】").append(formula.name).append("：").append(formula.expr)
            if (formula.note.isNotBlank()) sb.append("（").append(formula.note).append("）")
            sb.append('\n')
            val params = extractParams(raw, formula)
            provided = params
            if (formula.evalExpr.isBlank()) {
                sb.append("【公式推演】该模型为概念/结构性公式，当前以符号模型给出；涉及数值时请提供明确变量与单位。\n")
            } else if (params.isEmpty() && formula.vars.isNotEmpty()) {
                sb.append("【公式推演】需要参数：").append(formula.vars.joinToString("、") { v ->
                    val a = formula.aliases[v]?.joinToString("/")?.takeIf { it.isNotBlank() }
                    if (a != null) "$v($a)" else v
                }).append("；未提供前只展示模型，不伪造数值。\n")
            } else if (formula.vars.all { params.containsKey(it) }) {
                val evalRes = evaluateExpression(formula.evalExpr, params, formula.unit)
                if (evalRes != null) {
                    computed = evalRes.second
                    if (evalRes.first.isNotBlank() && evalRes.first != harness.toString()) {
                        harness.append("+").append(evalRes.first)
                    }
                    sb.append("【公式推演】代入 ")
                        .append(params.entries.joinToString("，") { "${it.key}=${trimNum(it.value)}" })
                        .append(" → ").append(evalRes.second)
                        .append(if (formula.unit.isNotBlank()) " ${formula.unit}" else "").append('\n')
                    sb.append("【计算验证】harness=").append(harness).append("；结果由真实 CAS/JS 求值，不做假计算。\n")
                } else {
                    formulaError = "公式求值失败：${formula.evalExpr}"
                    sb.append("【公式推演】参数已给出，但真实求值失败，如实说明：").append(formulaError).append('\n')
                }
            } else {
                val missing = formula.vars.filterNot { params.containsKey(it) }
                sb.append("【公式推演】缺少参数：").append(missing.joinToString("、")).append("；不伪造计算结果。\n")
            }
        } else {
            sb.append("【公式模型】该学科当前无匹配公式模型，请补充具体问题。\n")
        }

        // ---- 数学符号求导（CAS 专项） ----
        if (d.code == "0701" && Regex("求导|导数|微分|derivative|d/dx").containsMatchIn(raw)) {
            val expr = extractMathExpr(raw)
            if (expr.isNotBlank()) {
                val dr = runCatching { CasEngine.derivative(expr, "x") }
                dr.getOrNull()?.let { der ->
                    sb.append("【符号推演】d/dx($expr) = $der（CasEngine 符号求导）\n")
                    if (computed.isBlank()) computed = der
                    if (!harness.contains("CAS-derivative")) harness.append("+CAS-derivative")
                } ?: run {
                    val e = dr.exceptionOrNull()?.message ?: "无法求导"
                    sb.append("【符号推演】求导失败：").append(e).append('\n')
                    if (formulaError.isBlank()) formulaError = e
                }
            }
        }

        // ---- 职业联动 ----
        val careerLinks = ArrayList<CareerLink>()
        if (careerLookup != null) {
            val seen = HashSet<String>()
            val queries = (listOf(d.name) + d.careers + d.keywords.take(2)).distinct()
            for (cq in queries) {
                val cards = runCatching { careerLookup(cq, 3) }.getOrNull() ?: emptyList()
                for (c in cards) {
                    if (seen.add(c.name)) {
                        careerLinks.add(CareerLink(c.name, c.kind, c.industry, c.sop.take(180), c.source, d.boundary))
                    }
                    if (careerLinks.size >= 4) break
                }
                if (careerLinks.size >= 4) break
            }
        }
        sb.append("【职业联动】现实岗位：").append(d.careers.joinToString("、")).append('\n')
        if (d.certifications.isNotEmpty()) {
            sb.append("【执业资格参考】").append(d.certifications.joinToString("、")).append("（依据公开证书大纲/职业标准整理，非官方授权，报考与执业以主管部门最新公告为准）\n")
        }
        if (careerLinks.isNotEmpty()) {
            sb.append("【职业卡 SOP 联动】\n")
            careerLinks.forEach { c ->
                sb.append("• ${c.name}［${c.kind}${if (c.industry.isNotBlank()) "·${c.industry}" else ""}］")
                if (c.sop.isNotBlank()) sb.append("：${c.sop}")
                sb.append('\n')
            }
        } else {
            sb.append("【职业卡 SOP 联动】当前职业卡服务未就绪或未命中，已给出学科对应岗位与资格边界；不伪造 SOP。\n")
        }

        // ---- 知识库蒸馏条目联动 ----
        val knowledgeSnippets = ArrayList<KnowledgeSnippet>()
        if (knowledgeLookup != null) {
            val cleanedQ = raw.replace(Regex("[？?。！!，,：:]"), " ").trim()
            val queries = listOf(d.name, "$d.name $cleanedQ", d.keywords.firstOrNull() ?: d.name).distinct().filter { it.isNotBlank() }
            for (kq in queries) {
                val list = runCatching { knowledgeLookup(kq) }.getOrNull() ?: emptyList()
                for (e in list) {
                    if (knowledgeSnippets.none { it.title == e.title }) {
                        knowledgeSnippets.add(KnowledgeSnippet(e.title, e.content.take(220), e.source, e.evidenceLabel))
                    }
                    if (knowledgeSnippets.size >= 3) break
                }
                if (knowledgeSnippets.size >= 3) break
            }
        }
        if (knowledgeSnippets.isNotEmpty()) {
            sb.append("【离线知识库联动】\n")
            knowledgeSnippets.forEach { k ->
                sb.append("• ${k.title}［${k.evidence}］：${k.content.replace('\n', ' ')}")
                if (k.source.isNotBlank()) sb.append("（来源：${k.source}）")
                sb.append('\n')
            }
        }

        // ---- 边界与诚实声明 ----
        val boundary = boundaryFor(d)
        if (boundary.isNotBlank()) sb.append("【执业/专业边界】").append(boundary).append('\n')
        if (formulaError.isNotBlank()) sb.append("【异常如实说明】").append(formulaError).append('\n')
        sb.append("【引擎状态】").append(VERSION).append("；学科 ${disciplines.size} 个 / ${categoryCount} 门类；公式模型 ${formulaCount} 条；")
        sb.append("harness=").append(harness).append("；外置挂载=").append(mounts.size).append('\n')
        sb.append("【证据声明】学科卡为公开学科分类与通识蒸馏整理，非官方授权；公式求值基于模型假设，工程/医疗/法律/金融决策需结合专业复核。")

        return UniversalResult(
            ok = formulaError.isBlank(),
            discipline = d,
            title = "全学科总引擎 · ${d.name}",
            output = sb.toString().trim(),
            harness = harness.toString(),
            elapsedMs = System.currentTimeMillis() - started,
            error = formulaError,
            matchedTerms = matched.matched,
            selectedFormula = selectedFormula,
            providedParams = provided,
            computedValue = computed,
            careers = careerLinks,
            knowledge = knowledgeSnippets,
            boundaryNote = boundary,
            mountedSources = mounts.map { it.name }
        )
    }

    /** 带 Python 沙箱复核的异步入口：CAS/JS 同步求解后，用 Python 对数值公式做独立复核。 */
    suspend fun solveWithSandbox(
        query: String,
        disciplineId: String? = null,
        history: String = "",
        careerLookup: ((String, Int) -> List<CareerCard>)? = null,
        knowledgeLookup: ((String) -> List<KnowledgeEntry>)? = null,
        pythonEvaluator: (suspend (String) -> String?)? = null
    ): UniversalResult {
        val base = solve(query, disciplineId, history, careerLookup, knowledgeLookup)
        if (!base.ok || pythonEvaluator == null) return base
        val f = base.selectedFormula ?: return base
        if (f.evalExpr.isBlank() || f.vars.isEmpty() || !f.vars.all { base.providedParams.containsKey(it) }) return base
        val pyExpr = toPythonExpr(f.evalExpr).replace("ln(", "math.log(").replace("sqrt(", "math.sqrt(")
        val code = buildString {
            append("import math\n")
            for ((k, v) in base.providedParams) append("$k = ${trimNum(v)}\n")
            append("print($pyExpr)\n")
        }
        val pyOut = runCatching { pythonEvaluator(code) }.getOrNull()?.trim()
        if (pyOut.isNullOrBlank()) return base
        val first = pyOut.lines().firstOrNull { it.trim().isNotEmpty() }?.trim().orEmpty()
        val pyResult = first.toDoubleOrNull()
        val casResult = base.computedValue.toDoubleOrNull()
        val agree = pyResult != null && casResult != null && kotlin.math.abs(pyResult - casResult) <= 1e-5 * kotlin.math.max(1.0, kotlin.math.abs(casResult))
        val note = "【Python 沙箱复核】$pyExpr → ${first.ifBlank { pyOut.take(80) }}；与 CAS 结果" +
            (if (agree) "一致（独立双算通过）" else "不一致或无法比对，请人工复核模型与单位")
        return base.copy(
            output = base.output + "\n" + note,
            harness = base.harness + "+Python",
            pythonUsed = true,
            error = if (!agree && base.error.isBlank()) "" else base.error
        )
    }

    private fun toPythonExpr(expr: String): String {
        var s = expr.replace("^", "**")
        s = s.replace(Regex("\\b(asin|acos|atan|sin|cos|tan|exp|abs)\\("), "math.$1(")
        return s
    }

    private fun boundaryFor(d: FirstLevelDiscipline): String {
        val parts = ArrayList<String>()
        if (d.boundary.isNotBlank()) parts.add(d.boundary)
        if (d.category == "医学" && d.boundary.contains("不构成诊疗建议").not()) {
            parts.add("医疗健康内容仅作通识学习参考，不构成诊疗建议；具体诊断用药请咨询执业医师/药师。")
        }
        if (d.name == "法学" && d.boundary.contains("不构成法律意见").not()) {
            parts.add("法律内容仅作通识参考，不构成法律意见；具体案件请咨询执业律师。")
        }
        if (d.category == "经济学" && d.boundary.contains("不构成投资建议").not()) {
            parts.add("经济金融内容仅作学习参考，不构成投资建议；市场有风险，决策请咨询持牌专业人士。")
        }
        if (d.certifications.isNotEmpty() && d.boundary.contains("非官方授权").not()) {
            parts.add("执业资格内容依据公开证书大纲/职业标准整理，非官方授权；报考与执业以主管部门最新公告为准。")
        }
        return parts.joinToString(" ")
    }

    private fun chooseFormula(d: FirstLevelDiscipline, q: String): FormulaModel? {
        if (d.formulas.isEmpty()) return null
        val nq = normalize(q)
        d.formulas.firstOrNull { f ->
            (f.name.length >= 2 && nq.contains(normalize(f.name))) ||
                (f.expr.length >= 3 && nq.contains(normalize(f.expr)))
        }?.let { return it }
        if (d.formulas.size > 1) {
            val complete = d.formulas.firstOrNull { f ->
                f.evalExpr.isNotBlank() && f.vars.isNotEmpty() && f.vars.all { extractParams(q, f).containsKey(it) }
            }
            if (complete != null) return complete
        }
        return d.formulas.first()
    }

    private fun extractParams(q: String, f: FormulaModel): Map<String, Double> {
        val out = LinkedHashMap<String, Double>()
        val source = q.replace('＝', '=').replace('：', ':')
        for (v in f.vars) {
            val aliases = (listOf(v) + (f.aliases[v] ?: emptyList())).distinct().sortedByDescending { it.length }
            var found: Double? = null
            for (alias in aliases) {
                val esc = Regex.escape(alias)
                // 注意：大小写敏感，避免 m（质量）与 M（摩尔质量）互相误匹配
                val patterns = listOf(
                    Regex("(?<![A-Za-z0-9_])$esc\\s*(?:=|:|为|是)\\s*(-?\\d+(?:\\.\\d+)?(?:[eE][+-]?\\d+)?)"),
                    Regex("(?<![A-Za-z0-9_])$esc\\s*(-?\\d+(?:\\.\\d+)?(?:[eE][+-]?\\d+)?)")
                )
                for (rx in patterns) {
                    val m = rx.find(source) ?: continue
                    val num = m.groupValues[1].toDoubleOrNull()
                    if (num != null) { found = num; break }
                }
                if (found != null) break
            }
            if (found != null) out[v] = found
        }
        return out
    }

    private fun evaluateExpression(expr: String, params: Map<String, Double>, unit: String): Pair<String, String>? {
        // 1) CasEngine 数值求值（变量名 e/pi 与 CAS 内置常数冲突时先安全重命名）
        val (casExpr, casParams) = renameReservedForCas(expr, params)
        runCatching { CasEngine.evaluate(casExpr, casParams) }.getOrNull()?.let { v ->
            if (v.isFinite()) return "CAS-Kotlin" to formatNum(v)
        }
        // 2) QuickJS / Rhino 兜底（显式绑定全部参数变量）
        val jsExpr = toJsExpr(expr)
        val decls = params.entries
            .filter { Regex("^[A-Za-z_][A-Za-z0-9_]*$").matches(it.key) }
            .joinToString(";") { "var ${it.key} = ${it.value};" }
        val js = "$decls var out = $jsExpr; print(out);"
        val quick = runCatching { QuickJsBridge.run(js, 1200) }.getOrNull()
        if (quick != null && quick.available && quick.ok) {
            val num = quick.output.trim().lines().lastOrNull()?.toDoubleOrNull()
            if (num != null && num.isFinite()) return "QuickJS" to formatNum(num)
        }
        val rhino = runCatching { JsRuntime.run(js, 1200) }.getOrNull()
        if (rhino != null && rhino.ok) {
            val num = rhino.output.trim().lines().lastOrNull()?.toDoubleOrNull()
            if (num != null && num.isFinite()) return "Rhino-JS" to formatNum(num)
        }
        return null
    }

    /** 参数名与 CAS 内置常数 e/pi 冲突时，对表达式与参数做词边界安全重命名。 */
    private fun renameReservedForCas(expr: String, params: Map<String, Double>): Pair<String, Map<String, Double>> {
        val conflicts = params.keys.filter { it.equals("e", ignoreCase = true) || it.equals("pi", ignoreCase = true) }
        if (conflicts.isEmpty()) return expr to params
        var newExpr = expr
        val newParams = params.toMutableMap()
        for (name in conflicts) {
            val safe = "__u_$name"
            newExpr = newExpr.replace(
                Regex("(?<![A-Za-z0-9_])${Regex.escape(name)}(?![A-Za-z0-9_])"),
                safe
            )
            val value = newParams.remove(name)
            if (value != null) newParams[safe] = value
        }
        return newExpr to newParams
    }

    private fun toJsExpr(expr: String): String {
        var s = expr.replace("^", "**")
        s = s.replace(Regex("\\b(asin|acos|atan|sin|cos|tan|exp|abs|sqrt|ln|log)\\(")) { m ->
            when (m.groupValues[1]) {
                "ln", "log" -> "Math.log("
                else -> "Math.${m.groupValues[1]}("
            }
        }
        return s
    }

    private fun extractMathExpr(q: String): String {
        val cleaned = q.replace("求导", " ").replace("导数", " ").replace("微分", " ").replace("derivative", " ")
            .replace("d/dx", " ").replace("求", " ")
        val candidates = Regex("[0-9a-zA-Zx+\\-*/^(). ]+").findAll(cleaned).map { it.value.trim() }.filter { it.any { c -> c.isLetter() || c.isDigit() } && it.length >= 2 }
        return candidates.maxByOrNull { it.length }?.replace("在", " ")?.trim().orEmpty()
    }

    private fun formatNum(v: Double): String = trimNum(v)

    private fun trimNum(v: Double): String {
        if (!v.isFinite()) return "NaN"
        val r = Math.round(v * 1_000_000.0) / 1_000_000.0
        return if (r == r.toLong().toDouble()) r.toLong().toString() else r.toString()
    }

    // ---------------- 外置扩展知识库热挂载 ----------------

    /**
     * 运行时热挂载扩展学科包（JSON：根数组或 {"disciplines":[...]}）。
     * 不修改内置资产；同 name 重挂会替换旧扩展条目并保留基础数据。
     */
    fun mountExternalJson(name: String, jsonText: String, uri: String = "local"): ExternalMountInfo {
        val safeName = name.trim().ifBlank { "external-${System.currentTimeMillis()}" }
        val parsed = parseDisciplines(jsonText, safeName)
        require(parsed.isNotEmpty()) { "扩展包未包含有效学科条目（需 disciplines JSON / 数组）" }
        val info = ExternalMountInfo(
            id = "mount:$safeName", name = safeName, uri = uri, entryCount = parsed.size,
            loadedAt = System.currentTimeMillis(), note = "已热挂载；不覆盖内置学科，运行时参与检索与路由"
        )
        synchronized(lock) {
            externalDisciplines.removeAll { it.externalSource == safeName }
            externalDisciplines.addAll(parsed)
            mountInfos.removeAll { it.name == safeName }
            mountInfos.add(info)
        }
        return info
    }

    fun unmountExternal(name: String): Boolean {
        synchronized(lock) {
            val removed = externalDisciplines.removeAll { it.externalSource == name }
            val removedInfo = mountInfos.removeAll { it.name == name }
            return removed || removedInfo
        }
    }

    fun clearExternal() {
        synchronized(lock) { externalDisciplines.clear(); mountInfos.clear() }
    }
}
