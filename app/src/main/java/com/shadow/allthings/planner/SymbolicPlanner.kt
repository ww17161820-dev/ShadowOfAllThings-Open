package com.shadow.allthings.planner

import com.shadow.allthings.automation.ScreenSnapshot
import com.shadow.allthings.cas.CasEngine
import com.shadow.allthings.data.ActionStep
import com.shadow.allthings.data.ActionType
import com.shadow.allthings.world.UiWorldModel

/**
 * v2.0 符号自主规划器（零模型）：
 * - HTN：规则化目标拆解为子任务；
 * - CSP：表单/日期/金额/手机号等约束回溯求解；
 * - 搜索：基于 UiWorldModel 的 A* 已知状态图寻路；
 * - 任务级 postcondition：验证目标真正达成，而不是“界面变了”。
 */
object SymbolicPlanner {

    enum class FieldType { TEXT, NUMBER, DATE, AMOUNT, PHONE, EMAIL, CHOICE }

    data class FormField(
        val name: String,
        val type: FieldType = FieldType.TEXT,
        val required: Boolean = true,
        val hint: String = "",
        val choices: List<String> = emptyList()
    )

    data class Constraint(
        val field: String,
        val equals: String? = null,
        val pattern: Regex? = null,
        val min: Double? = null,
        val max: Double? = null,
        val oneOf: List<String> = emptyList()
    )

    sealed interface Postcondition {
        val description: String

        data class ForegroundApp(val packageName: String) : Postcondition {
            override val description: String get() = "前台应用为 $packageName"
        }

        data class ScreenContains(val text: String) : Postcondition {
            override val description: String get() = "屏幕出现「$text」"
        }

        data class All(val items: List<Postcondition>) : Postcondition {
            override val description: String get() = items.joinToString(" 且 ") { it.description }
        }

        fun verify(snapshot: ScreenSnapshot?): Boolean = when (this) {
            is ForegroundApp -> snapshot?.packageName == packageName
            is ScreenContains -> {
                if (snapshot == null) false else snapshot.elements.any {
                    it.text.contains(text, true) || it.desc.contains(text, true) || it.label.contains(text, true)
                }
            }
            is All -> items.all { it.verify(snapshot) }
        }
    }

    data class Plan(
        val goal: String,
        val subtasks: List<String>,
        val steps: List<ActionStep>,
        val postcondition: Postcondition? = null,
        val answer: String? = null,
        val needsClarification: String? = null,
        val notes: List<String> = emptyList()
    )

    data class AppRef(val packageName: String, val label: String)

    /**
     * CSP 回溯求解：根据字段类型与约束为表单生成合法值；无解返回 null。
     * provided 是用户已明确给出的值，优先使用。
     */
    fun solveCsp(
        fields: List<FormField>,
        constraints: List<Constraint> = emptyList(),
        provided: Map<String, String> = emptyMap()
    ): Map<String, String>? {
        val result = LinkedHashMap<String, String>()
        fun valid(f: FormField, v: String): Boolean {
            if (v.isBlank()) return false
            if (constraints.any { it.field == f.name && it.equals != null && it.equals != v }) return false
            if (constraints.any { it.field == f.name && it.pattern != null && !it.pattern.matches(v) }) return false
            val num = v.toDoubleOrNull()
            if (f.type in setOf(FieldType.NUMBER, FieldType.AMOUNT)) {
                if (num == null) return false
                if (constraints.any { it.field == f.name && it.min != null && num < it.min!! }) return false
                if (constraints.any { it.field == f.name && it.max != null && num > it.max!! }) return false
            }
            if (f.type == FieldType.PHONE && !v.matches(Regex("1[3-9]\\d{9}"))) return false
            if (f.type == FieldType.EMAIL && !v.matches(Regex("[^@\\s]+@[^@\\s]+\\.[^@\\s]+"))) return false
            if (f.type == FieldType.DATE && !v.matches(Regex("\\d{4}-\\d{2}-\\d{2}"))) return false
            val oneOf = constraints.firstOrNull { it.field == f.name && it.oneOf.isNotEmpty() }?.oneOf ?: f.choices
            if (oneOf.isNotEmpty() && v !in oneOf) return false
            return true
        }
        fun candidates(f: FormField): List<String> {
            val providedValue = provided[f.name]
            if (providedValue != null) return listOf(providedValue)
            val eq = constraints.firstOrNull { it.field == f.name && it.equals != null }?.equals
            if (eq != null) return listOf(eq)
            val oneOf = constraints.firstOrNull { it.field == f.name && it.oneOf.isNotEmpty() }?.oneOf
                ?: f.choices
            if (oneOf.isNotEmpty()) return oneOf
            return when (f.type) {
                // 严禁填假数据：没有任何真实来源时直接无解，交给上层追问
                FieldType.TEXT, FieldType.NUMBER, FieldType.AMOUNT,
                FieldType.DATE, FieldType.PHONE, FieldType.EMAIL, FieldType.CHOICE -> emptyList()
            }
        }
        fun dfs(i: Int): Boolean {
            if (i == fields.size) return true
            val f = fields[i]
            for (c in candidates(f)) {
                if (!valid(f, c)) continue
                result[f.name] = c
                if (dfs(i + 1)) return true
                result.remove(f.name)
            }
            return false
        }
        return if (dfs(0)) result else null
    }

    /** 从文本抽取电话/日期/邮箱/数字，按字段类型填入；提取不到返回 null。 */
    fun fillFromText(fields: List<FormField>, text: String): Map<String, String>? {
        var rest = text
        val provided = HashMap<String, String>()
        for (f in fields) {
            when (f.type) {
                FieldType.PHONE -> {
                    val m = Regex("1[3-9]\\d{9}").find(rest) ?: continue
                    provided[f.name] = m.value
                    rest = rest.replaceFirst(m.value, " ")
                }
                FieldType.DATE -> {
                    val m = Regex("\\d{4}-\\d{2}-\\d{2}").find(rest) ?: continue
                    provided[f.name] = m.value
                    rest = rest.replaceFirst(m.value, " ")
                }
                FieldType.EMAIL -> {
                    val m = Regex("[^@\\s]+@[^@\\s]+\\.[^@\\s]+").find(rest) ?: continue
                    provided[f.name] = m.value
                    rest = rest.replaceFirst(m.value, " ")
                }
                else -> {}
            }
        }
        val nums = Regex("-?\\d+(?:\\.\\d+)?").findAll(rest).map { it.value }.toList()
        var idx = 0
        for (f in fields) {
            if (f.type == FieldType.NUMBER || f.type == FieldType.AMOUNT) {
                provided[f.name] = nums.getOrNull(idx++) ?: return null
            }
        }
        return solveCsp(fields, provided = provided)
    }

    /**
     * 将自然语言目标做规则化 HTN 拆解；没有模型时只承诺覆盖已定义意图，
     * 其余返回 needsClarification 让应用理智追问，绝不盲猜。
     */
    fun plan(
        goal: String,
        apps: List<AppRef> = emptyList(),
        snapshot: ScreenSnapshot? = null,
        formFields: List<FormField> = emptyList(),
        world: UiWorldModel? = null
    ): Plan {
        val g = goal.trim()
        if (g.isBlank()) return Plan(g, emptyList(), emptyList(), needsClarification = "目标为空，请告诉我要做什么")
        val notes = ArrayList<String>()

        // 1) 数学/符号计算：真实 CAS，不伪造示例
        val math = tryMath(g)
        if (math != null) return math

        // 2) 打开应用
        Regex("^(?:打开|启动|open|launch)\\s*(.+)$", RegexOption.IGNORE_CASE).find(g)?.let { m ->
            val name = m.groupValues[1].trim()
            val app = apps.firstOrNull { it.label == name || it.packageName == name }
                ?: apps.firstOrNull { it.label.contains(name, true) || name.contains(it.label, true) }
            return if (app != null) {
                val steps = ArrayList<ActionStep>()
                // 若世界模型已有已知路径，直接复用并把每一步都展开成可执行动作
                val known = world?.findPath(app.packageName, snapshot?.fingerprint.orEmpty()) { it.label.contains(name, true) }
                if (known != null && known.isNotEmpty()) {
                    notes.add("UiWorldModel 命中 ${known.size} 步已知路径")
                    known.forEach { transition ->
                        steps.add(
                            ActionStep(
                                ActionType.TAP_VISION_TEXT,
                                target = transition.action
                            )
                        )
                    }
                } else {
                    steps.add(ActionStep(ActionType.OPEN_APP, target = app.packageName))
                }
                Plan(
                    g,
                    listOf("打开${app.label}") + steps.map { "执行 ${it.target.ifBlank { it.type.name }}" },
                    steps,
                    Postcondition.ForegroundApp(app.packageName),
                    notes = notes
                )
            } else {
                Plan(g, emptyList(), emptyList(), needsClarification = "找不到应用「$name」，请确认已安装或给出包名")
            }
        }

        // 3) 表单填写：CSP 求解
        if (formFields.isNotEmpty()) {
            val values = fillFromText(formFields, g)
            if (values == null) {
                val missing = formFields.filter { it.required }.map { it.name }
                return Plan(
                    g, listOf("填写表单"), emptyList(),
                    needsClarification = "表单缺少必要参数：${missing.joinToString("、")}；" +
                        "请补充真实值后再执行（不会自动填假数据）"
                )
            }
            val steps = values.map { (k, v) -> ActionStep(ActionType.INPUT_TEXT, target = k, value = v) }
            notes.add("CSP 已求解参数字段：${values.keys.joinToString("、")}")
            return Plan(g, listOf("填写表单"), steps, notes = notes)
        }

        // 4) 搜索/查资料
        if (Regex("^(?:搜索|查一下|查|search)\\s*(.+)$", RegexOption.IGNORE_CASE).containsMatchIn(g)) {
            val q = g.replace(Regex("^(?:搜索|查一下|查|search)\\s*", RegexOption.IGNORE_CASE), "").trim()
            val url = "https://www.bing.com/search?q=" + java.net.URLEncoder.encode(q, "UTF-8")
            return Plan(
                g, listOf("搜索：$q"),
                listOf(ActionStep(ActionType.OPEN_URL, target = url)),
                Postcondition.ScreenContains(q.take(12)),
                notes = listOf("已生成搜索动作；如需多引擎/WebView 搜索请走 SearchRouter")
            )
        }

        // 5) 发送消息
        val send = Regex("(?:给|向)\\s*(.+?)\\s*(?:发消息|发送|说)\\s*[:：]?\\s*(.+)").find(g)
        if (send != null) {
            val who = send.groupValues[1].trim()
            val msg = send.groupValues[2].trim()
            val app = apps.firstOrNull { it.label == "微信" || it.label.contains("微信") }
            val steps = ArrayList<ActionStep>()
            if (app != null) steps.add(ActionStep(ActionType.OPEN_APP, target = app.packageName))
            steps.add(ActionStep(ActionType.TAP_TEXT, target = who))
            steps.add(ActionStep(ActionType.INPUT_TEXT, target = "输入框", value = msg))
            steps.add(ActionStep(ActionType.TAP_TEXT, target = "发送"))
            return Plan(
                g, listOf("打开通讯应用", "找到联系人 $who", "发送消息"),
                steps, Postcondition.ScreenContains(msg.take(10)), notes = listOf("需在真机核对联系人与发送按钮")
            )
        }

        // 6) 无法解析：严肃追问，不瞎点
        return Plan(
            g, emptyList(), emptyList(),
            needsClarification = "这句话我还没有可靠的符号规划规则；请换一种更明确的目标（如「打开微信」「搜索…」「计算…」），或先让我联网查证。"
        )
    }

    private fun tryMath(g: String): Plan? {        val normalized = g.replace("求导数", "求导").replace("导数值", "导数")
        val deriv = Regex("(?:求导|导数|d/dx)\\s*[:：]?\\s*\\(?([0-9a-zA-Z+\\-*/^().\\s]+?)\\)?(?=\\s*(?:在|当|，|,|$))").find(normalized)
        if (deriv != null) {
            val expr = deriv.groupValues[1].trim()
            return runCatching {
                val r = CasEngine.derivative(expr)
                val xAt = Regex("x\\s*=\\s*(-?\\d+(?:\\.\\d+)?)").find(normalized)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
                val answer = if (xAt != null) {
                    val v = CasEngine.evaluateExpr(CasEngine.parse(r).getOrThrow(), mapOf("x" to xAt))
                    "d/dx($expr) = $r；在 x=$xAt 处导数值 = ${fmt(v)}"
                } else "d/dx($expr) = $r"
                Plan(g, listOf("CAS 求导"), emptyList(), answer = answer, notes = listOf("由内置真符号计算 CAS 得出"))
            }.getOrElse {
                Plan(g, emptyList(), emptyList(), needsClarification = "CAS 无法求导：${it.message}")
            }
        }
        val calc = Regex("(?:计算|算出|等于多少|calculate)\\s*[:：]?\\s*([0-9a-zA-Z+\\-*/^().\\s]+)").find(g)
        if (calc != null) {
            val expr = calc.groupValues[1].trim()
            return runCatching {
                val v = CasEngine.evaluate(expr)
                Plan(g, listOf("CAS 表达式求值"), emptyList(), answer = "$expr = ${fmt(v)}", notes = listOf("由内置真符号计算 CAS 得出"))
            }.getOrElse {
                Plan(g, emptyList(), emptyList(), needsClarification = "CAS 无法计算：${it.message}")
            }
        }
        return null
    }

    private fun fmt(v: Double): String =
        if (v == v.toLong().toDouble()) v.toLong().toString() else "%.6g".format(v)
}
