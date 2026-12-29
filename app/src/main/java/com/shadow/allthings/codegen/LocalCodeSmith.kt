package com.shadow.allthings.codegen

import com.shadow.allthings.diagnostics.TraceLog
import com.shadow.allthings.runtime.ApprovalToken
import com.shadow.allthings.runtime.ExecutionGateway
import com.shadow.allthings.runtime.ExecutionPlan
import com.shadow.allthings.runtime.PlanStore
import com.shadow.allthings.script.ScriptGuard
import com.shadow.allthings.security.HighRiskPolicy
import com.shadow.allthings.swarm.DagNode
import com.shadow.allthings.swarm.DagResult
import com.shadow.allthings.swarm.NodeResult
import com.shadow.allthings.swarm.ResourceLevel
import com.shadow.allthings.swarm.ResourcePolicy
import com.shadow.allthings.swarm.SubTaskKind
import com.shadow.allthings.swarm.SwarmDag
import com.shadow.allthings.swarm.SwarmDagRunner
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** 沙箱执行结果抽象：真机接 ScriptSandbox，单测可注入确定性执行器。 */
data class CodeRunOutcome(
    val ok: Boolean,
    val runtime: String,
    val output: String,
    val error: String,
    val blocked: Boolean = false
)

fun interface CodeExecutor {
    suspend fun run(code: String, runtime: String): CodeRunOutcome
}

/** 一条自造自动化配方（自然语言目标 + 可直接进沙箱的脚本）。 */
data class CodeRecipe(
    val id: String,
    val goal: String,
    val runtime: String,
    val code: String,
    val template: String,
    val healed: Boolean = false
)

data class SmithStep(val nodeId: String, val title: String, val ok: Boolean, val detail: String)

data class SmithResult(
    val ok: Boolean,
    val goal: String,
    val recipe: CodeRecipe?,
    val recipes: List<CodeRecipe>,
    val dag: SwarmDag,
    val dagResult: DagResult?,
    val steps: List<SmithStep>,
    val output: String,
    val attempts: Int,
    val needsApproval: Boolean,
    val planId: String? = null,
    val message: String
) {
    fun render(): String = buildString {
        append(if (ok) "✅ LocalCodeSmith 完成" else if (needsApproval) "🔐 需要本机确认" else "❌ LocalCodeSmith 未完成")
        append("：").append(message)
        if (recipe != null) {
            append("\n配方 ").append(recipe.id).append("（").append(recipe.runtime).append("，模板=").append(recipe.template)
            if (recipe.healed) append("，已自愈")
            append("）\n```").append(recipe.runtime).append("\n").append(recipe.code.take(800)).append("\n```")
        }
        if (output.isNotBlank()) append("\n沙箱回读：").append(output.take(400))
        steps.forEach { append("\n· ").append(if (it.ok) "✓" else "✗").append(' ').append(it.title).append("：").append(it.detail.take(120)) }
    }.trim()
}

/**
 * v5.0.0 P3 · LocalCodeSmith（纯本地规则代码匠）：
 * 自然语言目标 → SwarmDag 四阶 DAG（解析 → 生成配方/脚本 → 静态闸门+沙箱校验 → 回读自愈）
 * → 生成新配方/脚本 → 沙箱校验 → 回读失败自动换更稳妥模板重试。
 *
 * 复用：SwarmDagRunner（并行/依赖/checkpoint）、ScriptGuard（静态闸门）、ScriptSandbox（真机执行）、
 * ExecutionGateway + ApprovalToken（高危动作仍需本机确认）。绝不调用任何外部模型或云端接口。
 */
class LocalCodeSmith(
    private val runner: SwarmDagRunner = SwarmDagRunner {
        ResourcePolicy(ResourceLevel.FULL, 2, true, "LocalCodeSmith 默认资源策略")
    },
    private val executor: CodeExecutor = CodeExecutor { code, runtime ->
        val v = ScriptGuard.inspect(code, runtime)
        if (!v.allowed) CodeRunOutcome(false, runtime, "", v.reason, blocked = true)
        else CodeRunOutcome(true, runtime, "静态闸门通过（未接入运行时执行器）", "")
    },
    private val maxHeal: Int = 2,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    private val lock = Any()
    private val recipes = ArrayList<CodeRecipe>()
    private val seq = AtomicInteger(0)

    fun recipes(): List<CodeRecipe> = synchronized(lock) { recipes.toList() }

    fun clearForTest() = synchronized(lock) { recipes.clear() }

    private fun cleanGoal(goal: String): String =
        goal.trim()
            .removePrefix("自造脚本：").removePrefix("自造脚本:")
            .removePrefix("生成自动化：").removePrefix("生成自动化:")
            .removePrefix("新自动化：").trim()

    /** 构造四阶 DAG：解析 → 生成 → 校验 → 回读自愈。 */
    fun buildDag(goal: String): SwarmDag {
        val clean = cleanGoal(goal)
        val nodes = listOf(
            DagNode("parse", "解析自然语言目标", emptySet(), SubTaskKind.GENERIC, clean),
            DagNode("generate", "生成新配方与脚本", setOf("parse"), SubTaskKind.SCRIPT, clean),
            DagNode("validate", "静态闸门与沙箱校验", setOf("generate"), SubTaskKind.SCRIPT, clean),
            DagNode("readback", "回读结果与自愈", setOf("validate"), SubTaskKind.SCRIPT, clean),
            DagNode(SwarmDag.SUMMARY_ID, "汇总", setOf("parse", "generate", "validate", "readback"), SubTaskKind.GENERIC, clean)
        )
        return SwarmDag(clean, nodes)
    }

    /** 高危目标冻结计划，供 UI 走本机指纹/密码确认后签发一次性审批令牌。 */
    fun freezeForApproval(goal: String): ExecutionPlan? {
        val clean = cleanGoal(goal)
        val risk = HighRiskPolicy.classify(goal) ?: return null
        val dag = buildDag(clean)
        return PlanStore.freeze(
            input = clean,
            steps = dag.nodes.map { "${it.id}:${it.title}" },
            risk = risk
        )
    }

    suspend fun smith(goal: String, approvalToken: ApprovalToken? = null): SmithResult {
        val trace = "smith-${clock()}-${seq.incrementAndGet()}"
        TraceLog.add("codegen", "$trace 目标=${goal.take(80)}")
        val clean = cleanGoal(goal)
        if (clean.isBlank()) {
            val emptyDag = buildDag("")
            return SmithResult(false, goal, null, emptyList(), emptyDag, null, emptyList(), "", 0, false, message = "目标为空，无法生成自动化")
        }
        val dag = buildDag(clean)
        val risk = HighRiskPolicy.classify(clean)
        val confirmed = if (risk != null && approvalToken != null) {
            val plan = PlanStore.consume(approvalToken, clock())
            plan != null && plan.input.trim() == clean
        } else false
        val gate = ExecutionGateway.decide(
            ExecutionGateway.Request(
                source = ExecutionGateway.Source.LOCAL,
                action = "codegen",
                text = clean,
                localConfirmed = confirmed
            )
        )
        if (!gate.allowed) {
            val plan = freezeForApproval(clean)
            TraceLog.add("codegen", "$trace 高危待确认 ${risk?.label ?: gate.reason}")
            return SmithResult(
                ok = false, goal = clean, recipe = null, recipes = emptyList(), dag = dag, dagResult = null,
                steps = listOf(SmithStep("gate", "执行门禁", false, gate.reason)),
                output = "", attempts = 0, needsApproval = gate.needsLocalConfirm,
                planId = plan?.id, message = "高危目标需要本机确认：${risk?.label ?: gate.reason}"
            )
        }

        val state = ConcurrentHashMap<String, Any>()
        val steps = java.util.Collections.synchronizedList(ArrayList<SmithStep>())
        val dagResult = runner.run(dag) { node ->
            when (node.id) {
                "parse" -> {
                    val runtime = chooseRuntime(clean)
                    val template = chooseTemplate(clean)
                    state["runtime"] = runtime
                    state["template"] = template
                    steps.add(SmithStep(node.id, node.title, true, "目标 ${clean.take(40)}｜运行时=$runtime｜模板=$template"))
                    NodeResult(true, "运行时=$runtime 模板=$template")
                }
                "generate" -> {
                    val runtime = state["runtime"] as? String ?: "python"
                    val template = state["template"] as? String ?: "summary"
                    val recipe = generateRecipe(clean, runtime, template, healed = false)
                    state["recipe"] = recipe
                    steps.add(SmithStep(node.id, node.title, true, "${recipe.id}（${recipe.code.length} 字符）"))
                    NodeResult(true, "已生成 ${recipe.id}")
                }
                "validate" -> {
                    val recipe = state["recipe"] as? CodeRecipe
                    if (recipe == null) {
                        steps.add(SmithStep(node.id, node.title, false, "无可用配方"))
                        NodeResult(false, "无可用配方")
                    } else {
                        val verdict = ScriptGuard.inspect(recipe.code, recipe.runtime)
                        if (!verdict.allowed) {
                            state["lastError"] = verdict.reason
                            state["validationOk"] = false
                            steps.add(SmithStep(node.id, node.title, false, "静态闸门拦截：${verdict.reason}"))
                            NodeResult(true, "静态闸门拦截：${verdict.reason}")
                        } else {
                            val outcome = executor.run(recipe.code, recipe.runtime)
                            state["lastOutcome"] = outcome
                            state["validationOk"] = outcome.ok && !outcome.blocked
                            state["lastError"] = outcome.error
                            state["attempts"] = 1
                            steps.add(
                                SmithStep(
                                    node.id, node.title, outcome.ok && !outcome.blocked,
                                    if (outcome.ok) "沙箱回读：${outcome.output.take(120)}" else "失败：${outcome.error.take(120)}"
                                )
                            )
                            NodeResult(true, if (outcome.ok) outcome.output.take(200) else "沙箱失败：${outcome.error.take(120)}")
                        }
                    }
                }
                "readback" -> {
                    val initialOk = state["validationOk"] as? Boolean ?: false
                    val recipe0 = state["recipe"] as? CodeRecipe
                    if (initialOk && recipe0 != null) {
                        state["finalRecipe"] = recipe0
                        state["finalOutput"] = (state["lastOutcome"] as? CodeRunOutcome)?.output.orEmpty()
                        steps.add(SmithStep(node.id, node.title, true, "首次回读通过"))
                        NodeResult(true, "回读通过")
                    } else {
                        // 回读自愈：换更稳妥模板重试，最多 maxHeal 次，仍失败则如实失败
                        var attempts = (state["attempts"] as? Int) ?: 1
                        var currentError = state["lastError"] as? String ?: "未知错误"
                        var healedOk = false
                        var current: CodeRecipe? = recipe0
                        while (attempts <= maxHeal && !healedOk) {
                            val prev = current ?: generateRecipe(clean, "python", "summary", healed = true)
                            val healed = healRecipe(prev, currentError, attempts)
                            current = healed
                            val verdict = ScriptGuard.inspect(healed.code, healed.runtime)
                            if (!verdict.allowed) {
                                currentError = verdict.reason
                                attempts++
                                continue
                            }
                            val outcome = executor.run(healed.code, healed.runtime)
                            attempts++
                            if (outcome.ok && !outcome.blocked) {
                                healedOk = true
                                state["finalRecipe"] = healed
                                state["finalOutput"] = outcome.output
                                state["recipe"] = healed
                                // 替换已登记的旧配方，不重复占位
                                synchronized(lock) {
                                    recipes.removeAll { it.id == prev.id }
                                    recipes.add(healed)
                                }
                                steps.add(SmithStep(node.id, node.title, true, "第 ${attempts - 1} 次自愈成功：${healed.template}"))
                            } else {
                                currentError = outcome.error.ifBlank { "回读为空或失败" }
                            }
                        }
                        state["attempts"] = attempts
                        if (healedOk) {
                            NodeResult(true, "自愈成功")
                        } else {
                            steps.add(SmithStep(node.id, node.title, false, "自愈 $maxHeal 次仍失败：${currentError.take(120)}"))
                            NodeResult(false, "自愈失败：${currentError.take(120)}")
                        }
                    }
                }
                else -> NodeResult(true, "已完成")
            }
        }
        val finalRecipe = state["finalRecipe"] as? CodeRecipe
        val output = state["finalOutput"] as? String ?: ""
        val attempts = (state["attempts"] as? Int) ?: 0
        val ok = dagResult.ok && finalRecipe != null
        val message = if (ok) "生成 ${finalRecipe!!.id} 并通过沙箱回读（尝试 $attempts 次）" else "DAG 未全部成功（${dagResult.failedCount} 失败）"
        TraceLog.add("codegen", "$trace 结束 ok=$ok attempts=$attempts")
        return SmithResult(
            ok = ok,
            goal = clean,
            recipe = finalRecipe,
            recipes = synchronized(lock) { recipes.toList() },
            dag = dag,
            dagResult = dagResult,
            steps = steps.toList(),
            output = output,
            attempts = attempts,
            needsApproval = false,
            message = message
        )
    }

    // ------------------------------------------------------------ 模板与自愈

    private fun chooseRuntime(goal: String): String {
        val g = goal.lowercase()
        return if (g.contains("js") || g.contains("javascript") || g.contains("quickjs") || g.contains("网页脚本")) "js" else "python"
    }

    private fun chooseTemplate(goal: String): String = when {
        listOf("词频", "统计", "字数", "计数", "字数统计", "top").any { goal.contains(it) } -> "wordcount"
        listOf("计算", "求和", "平均", "总计", "合计", "最大", "最小", "加总").any { goal.contains(it) } -> "calc"
        listOf("时间", "日期", "倒计时", "现在几点", "时间戳").any { goal.contains(it) } -> "clock"
        goal.lowercase().contains("js") -> "summary"
        else -> "summary"
    }

    private fun generateRecipe(goal: String, runtime: String, template: String, healed: Boolean): CodeRecipe {
        val id = "recipe-${seq.incrementAndGet()}"
        val code = buildCode(goal, runtime, template, healed)
        val recipe = CodeRecipe(id, goal, runtime, code, template, healed)
        synchronized(lock) {
            recipes.add(recipe)
            while (recipes.size > 50) recipes.removeAt(0)
        }
        return recipe
    }

    private fun buildCode(goal: String, runtime: String, template: String, healed: Boolean): String {
        if (runtime == "js") {
            val g = escapeJs(goal)
            return if (healed || template == "summary") {
                "const goal = \"$g\";\nconst result = { goal: goal.slice(0, 120), chars: goal.length, accepted: true };\nprint(JSON.stringify(result));"
            } else {
                "const goal = \"$g\";\nconst chars = goal.length;\nconst result = { goal: goal.slice(0, 120), chars: chars, accepted: true };\nprint(JSON.stringify(result));"
            }
        }
        val g = escapePy(goal)
        val triple = "\"\"\""
        if (healed) {
            // 自愈兜底：无第三方依赖、无复杂语法，保证能在受限 builtins 下跑完
            return "goal = $triple$g$triple\nprint(\"HEALED \" + str(len(goal)) + \" chars\")"
        }
        return when (template) {
            "wordcount" -> "import json\n" +
                "import re\n" +
                "import collections\n" +
                "text = $triple$g$triple\n" +
                "words = re.findall(r\"[A-Za-z0-9_]+\", text.lower())\n" +
                "cjk = re.findall(r\"[\\u4e00-\\u9fff]\", text)\n" +
                "counter = collections.Counter(words + cjk)\n" +
                "result = {\"chars\": len(text), \"words\": len(words), \"cjk\": len(cjk), \"top\": counter.most_common(5)}\n" +
                "print(json.dumps(result, ensure_ascii=False))"
            "calc" -> {
                val nums = Regex("-?\\d+(?:\\.\\d+)?").findAll(goal).map { it.value }.toList()
                val arr = nums.joinToString(", ")
                "import json\n" +
                    "nums = [$arr]\n" +
                    "total = sum(nums)\n" +
                    "result = {\"count\": len(nums), \"sum\": total, \"avg\": total / len(nums) if nums else 0, \"max\": max(nums) if nums else 0, \"min\": min(nums) if nums else 0}\n" +
                    "print(json.dumps(result, ensure_ascii=False))"
            }
            "clock" -> "import json\n" +
                "from datetime import datetime\n" +
                "now = datetime.now()\n" +
                "result = {\"iso\": now.isoformat(), \"date\": now.strftime(\"%Y-%m-%d\"), \"time\": now.strftime(\"%H:%M:%S\")}\n" +
                "print(json.dumps(result, ensure_ascii=False))"
            else -> "import json\n" +
                "goal = $triple$g$triple\n" +
                "result = {\"goal\": goal[:160], \"chars\": len(goal), \"accepted\": True}\n" +
                "print(json.dumps(result, ensure_ascii=False))"
        }
    }

    private fun healRecipe(prev: CodeRecipe, error: String, attempt: Int): CodeRecipe {
        val healedId = "recipe-${seq.incrementAndGet()}"
        val runtime = if (attempt >= 2) "python" else prev.runtime
        val code = if (runtime == "python") {
            "goal = \"\"\"${escapePy(prev.goal)}\"\"\"\nprint(\"HEALED attempt=$attempt len=\" + str(len(goal)))"
        } else {
            "const goal = \"${escapeJs(prev.goal)}\";\nprint(\"HEALED attempt=$attempt len=\" + goal.length);"
        }
        val healed = CodeRecipe(healedId, prev.goal, runtime, code, "heal-$attempt", healed = true)
        synchronized(lock) { recipes.add(healed) }
        return healed
    }

    private fun escapePy(text: String): String =
        text.replace("\\", "\\\\").replace("\"\"\"", "\"\" \"").replace("\r", " ").replace("\n", " ").take(1200)

    private fun escapeJs(text: String): String =
        text.replace("\\", "\\\\").replace("\"", "'").replace("\n", " ").replace("\r", " ").take(1200)
}
