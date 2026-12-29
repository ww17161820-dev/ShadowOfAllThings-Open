package com.shadow.allthings.living

import com.shadow.allthings.lab.FirstLevelDiscipline
import com.shadow.allthings.lab.UniversalDisciplineEngine
import java.util.Locale

/**
 * 4.3.0 全学科主科议员卡：14 学科门类 × 118 个一级学科主科全部激活为可召集席位。
 * 数据唯一来源是既有 universal_disciplines.json，不删改、不抽样；每张卡绑定：
 *  - 学科核心公理/定律；
 *  - 125 个公式库索引（本学科公式；若外部挂载学科无公式则回退到同门类公式索引）；
 *  - 知识库检索权重；
 *  - 职业卡执业边界、职业与资格证书。
 */
data class DisciplineSeatCard(
    val id: String,
    val code: String,
    val name: String,
    val category: String,
    val categoryCode: String,
    val definition: String,
    val axioms: List<String>,
    val formulaRefs: List<String>,
    val formulaNames: List<String>,
    val keywords: List<String>,
    val kbWeight: Float,
    val careerBoundary: String,
    val careers: List<String>,
    val certifications: List<String>,
    val tools: List<String>
) {
    fun matches(token: String): Boolean {
        val t = token.trim().lowercase(Locale.ROOT)
        if (t.isBlank()) return false
        val clean = t.removeSuffix("博士").removeSuffix("议员").removePrefix("@").lowercase(Locale.ROOT)
        return name.lowercase(Locale.ROOT) == clean ||
            name.lowercase(Locale.ROOT).contains(clean) ||
            clean.contains(name.lowercase(Locale.ROOT)) ||
            code.equals(clean, ignoreCase = true) ||
            id.equals(clean, ignoreCase = true) ||
            keywords.any { it.lowercase(Locale.ROOT) == clean }
    }
}

data class FormulaIndexEntry(
    val refId: String,
    val discipline: String,
    val category: String,
    val name: String,
    val expr: String,
    val note: String
)

object DisciplineSeatCatalog {

    const val EXPECTED_CATEGORY_COUNT = 14
    const val EXPECTED_DISCIPLINE_COUNT = 118
    const val EXPECTED_FORMULA_COUNT = 125

    /** 14 门类稳定顺序（与全学科资产保持一致）。 */
    val categoryOrder: List<String> = listOf(
        "哲学", "经济学", "法学", "教育学", "文学", "历史学", "理学",
        "工学", "农学", "医学", "管理学", "艺术学", "军事学", "交叉学科"
    )

    private val lock = Any()
    @Volatile private var cachedCards: List<DisciplineSeatCard> = emptyList()
    @Volatile private var cachedFormulaIndex: List<FormulaIndexEntry> = emptyList()

    fun all(): List<DisciplineSeatCard> {
        cachedCards.takeIf { it.isNotEmpty() }?.let { return it }
        synchronized(lock) {
            if (cachedCards.isEmpty()) {
                val source = runCatching { UniversalDisciplineEngine.disciplines }.getOrDefault(emptyList())
                cachedCards = buildCards(source)
            }
            return cachedCards
        }
    }

    fun formulaIndex(): List<FormulaIndexEntry> {
        if (cachedFormulaIndex.isNotEmpty()) return cachedFormulaIndex
        all()
        return cachedFormulaIndex
    }

    /** 仅测试/数据重载时清空缓存。 */
    fun resetForTest() {
        synchronized(lock) {
            cachedCards = emptyList()
            cachedFormulaIndex = emptyList()
        }
    }

    fun categories(): List<String> {
        val present = all().map { it.category }.toSet()
        val ordered = categoryOrder.filter { it in present }
        return (ordered + present.filter { it !in ordered }).distinct()
    }

    fun byCategory(category: String): List<DisciplineSeatCard> {
        val key = category.trim().lowercase(Locale.ROOT)
        return all().filter {
            it.category.lowercase(Locale.ROOT) == key || it.categoryCode == key
        }
    }

    fun grouped(): Map<String, List<DisciplineSeatCard>> {
        val map = all().groupBy { it.category }
        return LinkedHashMap<String, List<DisciplineSeatCard>>().apply {
            for (c in categories()) put(c, map[c].orEmpty())
            for ((k, v) in map) if (k !in this) put(k, v)
        }
    }

    fun search(query: String): List<DisciplineSeatCard> {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isBlank()) return all()
        return all().filter { card ->
            card.name.lowercase(Locale.ROOT).contains(q) ||
                card.category.lowercase(Locale.ROOT).contains(q) ||
                card.code.contains(q) ||
                card.keywords.any { it.lowercase(Locale.ROOT).contains(q) } ||
                card.axioms.any { it.lowercase(Locale.ROOT).contains(q) }
        }
    }

    fun find(nameOrCode: String): DisciplineSeatCard? {
        val t = nameOrCode.trim()
        if (t.isBlank()) return null
        // 精确匹配优先，避免“地球物理学”被更短的“物理学”抢先匹配
        return all().firstOrNull {
            it.name.equals(t, ignoreCase = true) || it.code.equals(t, ignoreCase = true) || it.id.equals(t, ignoreCase = true)
        } ?: all().firstOrNull { it.matches(t) }
            ?: all().firstOrNull { it.name.contains(t) || t.contains(it.name) }
    }

    private fun buildCards(source: List<FirstLevelDiscipline>): List<DisciplineSeatCard> {
        if (source.isEmpty()) return emptyList()
        val formulas = ArrayList<FormulaIndexEntry>()
        for (d in source) {
            d.formulas.forEachIndexed { idx, f ->
                formulas.add(
                    FormulaIndexEntry(
                        refId = "${d.code}-F${idx + 1}",
                        discipline = d.name,
                        category = d.category,
                        name = f.name,
                        expr = f.expr,
                        note = f.note
                    )
                )
            }
        }
        cachedFormulaIndex = formulas
        val byCategory = formulas.groupBy { it.category }
        val allRefs = formulas.take(3)
        val cards = source.map { d ->
            val own = formulas.filter { it.discipline == d.name && it.category == d.category }
            // 外部挂载学科若没有自带公式，仍绑定同门类公式库索引；绝不出现空索引
            val bound = when {
                own.isNotEmpty() -> own
                byCategory[d.category]?.isNotEmpty() == true -> byCategory[d.category].orEmpty()
                else -> allRefs
            }
            val boundary = d.boundary.trim().ifBlank {
                if (d.certifications.isNotEmpty()) {
                    "${d.name}仅提供学科内参考；涉及${d.certifications.take(2).joinToString("、")}等执业事项须由持证专业人士处理"
                } else {
                    "${d.name}仅提供学科内参考与可验证假设，跨域决策需持证专业人士确认"
                }
            }
            val kbWeight = (
                0.45f +
                    d.keywords.size.coerceAtMost(12) * 0.025f +
                    d.axioms.size.coerceAtMost(5) * 0.04f +
                    own.size.coerceAtMost(5) * 0.045f +
                    if (d.definition.isNotBlank()) 0.05f else 0f
                ).coerceIn(0.3f, 1f)
            DisciplineSeatCard(
                id = d.id,
                code = d.code,
                name = d.name,
                category = d.category,
                categoryCode = d.categoryCode,
                definition = d.definition.ifBlank { d.distilledCard },
                axioms = d.axioms.ifEmpty { listOf("${d.name}以公认定义、适用前提与可检验证据为约束") },
                formulaRefs = bound.map { it.refId },
                formulaNames = bound.map { e ->
                    "【${e.refId}】${e.name}${if (e.expr.isNotBlank()) "（${e.expr}）" else ""}"
                },
                keywords = d.keywords,
                kbWeight = kbWeight,
                careerBoundary = boundary,
                careers = d.careers,
                certifications = d.certifications,
                tools = d.tools
            )
        }
        return cards
    }
}
