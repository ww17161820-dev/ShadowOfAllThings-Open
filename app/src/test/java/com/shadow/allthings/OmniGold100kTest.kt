package com.shadow.allthings

import com.shadow.allthings.omni.OmniGold100kEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v5.1 阶段 7C：100,000 题终极金标 JVM 实测。
 * 直接调用主程序内置的 OmniGold100kEngine（确定性生成器 + 种子规则），不依赖测试专用题库文件。
 * review_status 如实为自动质检，不冒充人工复核或真机实测。
 */
class OmniGold100kTest {

    @Test
    fun `十万题终极金标100000全部通过0失败`() {
        val report = OmniGold100kEngine.runAll()
        println(
            "OMNI_GOLD_100K passed=${report.passed} failed=${report.failed} total=${report.total} " +
                "durationMs=${report.durationMs} seed=${report.seed} mirrorVerified=${report.mirrorVerified}"
        )
        report.cohorts.forEach { println("COHORT ${it.id} ${it.name}: ${it.passed}/${it.total} ${it.durationMs}ms") }
        if (report.firstFailures.isNotEmpty()) println("FIRST_FAILURES:\n" + report.firstFailures.joinToString("\n"))
        assertEquals(100_000, report.total)
        assertEquals(10, report.cohorts.size)
        assertTrue(report.cohorts.all { it.total == 10_000 })
        val diag = report.cohorts.joinToString("; ") { "#${it.id}:${it.passed}/${it.total}" } +
            "\n" + report.firstFailures.take(15).joinToString("\n")
        assertEquals("十万金标未满分：\n$diag", 100_000, report.passed)
        assertEquals(
            "十万金标存在失败：" + report.firstFailures.take(10).joinToString(" | "),
            0,
            report.failed
        )
        assertTrue(report.cohorts.all { it.passed == 10_000 && it.failed == 0 })
        assertTrue(report.mirrorVerified)
        assertTrue(report.reviewStatus.contains("确定性生成器"))
        assertTrue(report.render().contains("100000/100000"))
    }

    @Test
    fun `抽考十万题与单题复跑确定性一致`() {
        val a = OmniGold100kEngine.drawAndCheck(20, seed = 20261227L)
        val b = OmniGold100kEngine.drawAndCheck(20, seed = 20261227L)
        assertEquals(a.seed, b.seed)
        assertEquals(a.items.map { it.id to it.detail }, b.items.map { it.id to it.detail })
        assertEquals(20, a.items.size)
        assertEquals(a.items.size, a.passed + a.failed)
        assertEquals(0, a.failed)
        assertTrue(a.render().contains("十万金标抽考"))
        val first = a.items.first()
        val again = OmniGold100kEngine.runItem(first.cohortId, first.index, seed = a.seed)
        assertEquals(first.id, again.id)
        assertEquals(first.passed, again.passed)
        assertEquals(first.detail, again.detail)
    }
}
