package com.shadow.allthings.runtime

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 对标 ARTEMIS Checker：独立、只读、证据化验收，出动作的模型不能自己判成功。 */
class GoalCheckerTest {

    @Test
    fun `屏幕出现目标关键词才算验收通过`() {
        val r = GoalChecker.check("打开设置", listOf("首页", "设置", "蓝牙"))
        assertTrue(r.verified())
        assertTrue(r.allowsRelease())
        assertTrue(r.evidence().contains("通过"))
        assertTrue(r.verdicts.first().evidence.contains("设置"))
    }

    @Test
    fun `模型自称完成但证据含糊时判证据不足而不是通过`() {
        val r = GoalChecker.check(
            goal = "打开设置",
            screenTexts = listOf("首页"),
            outcomes = listOf("已点击「首页」"),
            declaredDone = true,
            declaredEvidence = "好了"
        )
        assertFalse(r.verified())
        assertTrue(r.allowsRelease())
        assertTrue(r.verdicts.first().status == GoalChecker.Status.INCONCLUSIVE)
        assertTrue(r.evidence().contains("证据不足"))
    }

    @Test
    fun `模型声明完成且证据与屏幕对得上时通过`() {
        val r = GoalChecker.check(
            goal = "发送消息",
            screenTexts = listOf("消息已发送"),
            declaredDone = true,
            declaredEvidence = "消息已发送"
        )
        assertTrue(r.verified())
    }

    @Test
    fun `界面明确报错时判未通过并阻断释放`() {
        val r = GoalChecker.check("下载文件", listOf("下载失败，请重试"), emptyList())
        assertFalse(r.verified())
        assertFalse(r.allowsRelease())
        assertTrue(r.unmet.isNotEmpty())
        assertTrue(r.verdicts.first().suggestion.contains("失败"))
    }

    @Test
    fun `空证据的失败结论降级为证据不足且断言失败不阻断`() {
        val bad = GoalChecker.sanitize("检查", GoalChecker.Kind.VERIFY, GoalChecker.Status.FAILED, " ")
        assertTrue(bad.status == GoalChecker.Status.INCONCLUSIVE)
        val onlyAssert = listOf(
            GoalChecker.Verdict("附加断言", GoalChecker.Kind.ASSERT, GoalChecker.Status.FAILED, "断言不成立"),
            GoalChecker.Verdict("主目标", GoalChecker.Kind.VERIFY, GoalChecker.Status.PASSED, "已看到设置页")
        )
        assertTrue(GoalChecker.allowsRelease(onlyAssert))
    }

    @Test
    fun `关键词提取去掉口语填充词`() {
        val k = GoalChecker.keywords("帮我把设置打开一下")
        assertTrue(k.any { it.contains("设置") })
        assertFalse(k.any { it == "帮我" })
        assertTrue(GoalChecker.verify().isEmpty())
    }
}
