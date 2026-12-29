package com.shadow.allthings.skill

import com.shadow.allthings.data.ActionStep
import com.shadow.allthings.data.ActionType
import com.shadow.allthings.dialog.NluEngine

/**
 * 技能参数化：把技能卡里的"具体值"抽成可替换变量，复用同一轨迹时不锁死旧内容。
 *
 * 模板格式 {{name=默认值}}，目前支持：
 *   app    —— 要打开的应用名（"打开微信..." → 复用"打开设置..."自动换）
 *   text   —— 要输入的内容（"输入你好" → 复用"输入晚安"自动换）
 *   url    —— HTTP 步骤的目标地址
 *
 * 点击目标保持录制时的原值，避免多步点击互相串味。
 */
object SkillBinder {

    // 支持 {{name=默认值}} 与动态参数 {{query}} / {{text}} 等无默认值写法
    // 2.1.1 P2-31：变量名支持中文与 Unicode 标识符（{{金额=100}}）
    private val placeholder = Regex("""\{\{([\w\u4e00-\u9fa5]+)(?:=([^}]*))?\}\}""")

    private val appRegex = Regex("(?:打开|启动|运行)\\s*([^，,。；;\\s]{1,20}?)(?=然后|再|接着|并|，|,|。|；|;|\\s|$)")
    private val textRegex = Regex("(?:输入|填写|键入)\\s*[「\"']?([^」\"'\\n，,。；;]+)")
    private val urlRegex = Regex("https?://[^\\s，,。；;]+")

    fun templatize(steps: List<ActionStep>, goal: String): List<ActionStep> = steps.map { step ->
        when (step.type) {
            ActionType.OPEN_APP ->
                if (step.target.isNotBlank() && goal.contains(step.target)) {
                    step.copy(target = "{{app=${step.target}}}")
                } else step
            ActionType.INPUT_TEXT ->
                if (step.value.isNotBlank()) step.copy(value = "{{text=${step.value}}}") else step
            ActionType.HTTP ->
                if (step.target.isNotBlank()) step.copy(target = "{{url=${step.target}}}") else step
            ActionType.OPEN_URL ->
                if (step.target.isNotBlank() && goal.contains(step.target)) {
                    step.copy(target = "{{url=${step.target}}}")
                } else step
            else -> step
        }
    }

    // 2.1.1 P2-31：宽匹配所有 {{repeat:...}}，负数 / 非数字 / 超大数字一律显式拒绝
    private val repeatMarker = Regex("""\{\{repeat:([^}]*)\}\}""")

    const val REPEAT_MIN = 1
    const val REPEAT_MAX = 10

    /** 2.0.5：{{repeat:N}} 只接受 1..10；越界明确报错，绝不静默截断或撑爆动作链。 */
    private fun repeatTimes(raw: String): Int {
        val n = raw.toIntOrNull()
            ?: throw IllegalArgumentException("{{repeat:$raw}} 非法：重复次数必须是整数")
        if (n < REPEAT_MIN || n > REPEAT_MAX) {
            throw IllegalArgumentException("{{repeat:$n}} 越界：仅允许 $REPEAT_MIN..$REPEAT_MAX")
        }
        return n
    }

    private fun repeatOutOfRange(raw: String): Boolean {
        val n = raw.toIntOrNull() ?: return true
        return n < REPEAT_MIN || n > REPEAT_MAX
    }

    /** 跨 App 迁移的角色占位：与 SkillForge.kt 的角色骨架严格对齐。 */
    private val roleMarker = Regex("\\{\\{role:([A-Za-z_]{1,24})\\}\\}")
    private val roleLabels = mapOf(
        "SEARCH" to "搜索",
        "SEARCH_INPUT" to "搜索框",
        "FILL_FIELD" to "输入框",
        "FILTER" to "筛选",
        "SEND" to "发送",
        "CONFIRM" to "确认",
        "BACK" to "返回",
        "OPEN_APP" to "打开应用"
    )

    /** 展开 `{{role:XXX}}`：已知角色映射为可点击语义文本，未知角色原样保留交给上层追问。 */
    fun expandRoles(raw: String): String =
        if (!roleMarker.containsMatchIn(raw)) raw
        else roleMarker.replace(raw) { m ->
            roleLabels[m.groupValues[1].uppercase()] ?: m.value
        }

    /**
     * `{{repeat:N}}` 循环块展开（P0-5）：
     *  · 标记独占一步时，重复**下一步** N 次；
     *  · 标记与载荷同在一 step 时，重复该步 N 次；
     *  · N 收敛到 1..10，防止异常脚本把动作链撑爆。
     */
    fun expandRepeat(steps: List<ActionStep>): List<ActionStep> {
        val out = ArrayList<ActionStep>(steps.size)
        var i = 0
        while (i < steps.size) {
            val step = steps[i]
            val hit = repeatMarker.find(step.target) ?: repeatMarker.find(step.value)
            if (hit == null) {
                out.add(step)
                i++
                continue
            }
            val times = repeatTimes(hit.groupValues[1])
            val stripped = step.copy(
                target = repeatMarker.replace(step.target, "").trim(),
                value = repeatMarker.replace(step.value, "").trim()
            )
            if (stripped.target.isBlank() && stripped.value.isBlank()) {
                // P2-31：孤立的 {{repeat:N}} 没有后继步骤 → 显式报错，绝不静默丢弃
                val next = steps.getOrNull(i + 1)
                    ?: throw IllegalArgumentException("{{repeat:${hit.groupValues[1]}}} 没有后继步骤，无法循环")
                repeat(times) { out.add(next) }
                i += 2
            } else {
                repeat(times) { out.add(stripped) }
                i++
            }
        }
        return out
    }

    fun render(
        steps: List<ActionStep>,
        goal: String,
        vars: Map<String, String> = emptyMap()
    ): List<ActionStep> = expandRepeat(steps).map { step ->
        step.copy(
            target = fill(expandRoles(step.target), goal, vars),
            value = fill(expandRoles(step.value), goal, vars)
        )
    }

    fun hasParams(steps: List<ActionStep>): Boolean =
        steps.any {
            placeholder.containsMatchIn(it.target) || placeholder.containsMatchIn(it.value) ||
                roleMarker.containsMatchIn(it.target) || roleMarker.containsMatchIn(it.value)
        }

    /** 渲染后仍未填上的占位符参数名：执行器必须先追问，严禁拿录制时的旧值硬跑。 */
    fun unresolved(steps: List<ActionStep>): List<String> =
        steps.flatMap { listOf(it.target, it.value) }
            .flatMap { raw ->
                val named = placeholder.findAll(raw).map { it.groupValues[1] }.toList()
                // 未知角色同样是缺参，必须追问，不能硬点「搜索」以外的空白目标
                val roles = roleMarker.findAll(raw)
                    .filter { roleLabels[it.groupValues[1].uppercase()] == null }
                    .map { "role:" + it.groupValues[1] }
                    .toList()
                // 2.0.5：{{repeat:N}} 越界（N>10 或 N<=0）必须在 unresolved 中检出并报错
                val badRepeats = repeatMarker.findAll(raw)
                    .filter { repeatOutOfRange(it.groupValues[1]) }
                    .map { "repeat:${it.groupValues[1]}(越界，仅允许 $REPEAT_MIN..$REPEAT_MAX)" }
                    .toList()
                named + roles + badRepeats
            }
            .distinct()

    private fun fill(raw: String, goal: String, vars: Map<String, String>): String {
        if (!placeholder.containsMatchIn(raw)) return raw
        val result = placeholder.replace(raw) { match ->
            val name = match.groupValues[1]
            val fallback = match.groupValues.getOrNull(2).orEmpty()
            // 显式变量 > 从目标抽取 > 卡内默认值；三者都没有时保留占位符，交给上层追问
            vars[name]?.takeIf { it.isNotBlank() }
                ?: extract(name, goal)?.takeIf { it.isNotBlank() }
                ?: fallback.ifBlank { match.value }
        }
        return result
    }

    private fun extract(name: String, goal: String): String? = when (name) {
        "query" -> goal.trim()
        "app" -> NluEngine().extractApp(goal)
            ?: appRegex.find(goal)?.groupValues?.getOrNull(1)
        "text" -> textRegex.find(goal)?.groupValues?.getOrNull(1)?.trim()
        "url" -> urlRegex.find(goal)?.value
        else -> null
    }
}
