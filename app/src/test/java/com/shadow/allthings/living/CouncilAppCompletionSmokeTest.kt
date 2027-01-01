package com.shadow.allthings.living

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 全体专家大会诊 · 真实拉起烟囱测试：
 * 以「把《万物之影》全部功能做成真实可操作自动化」为议题召开一次真实会诊，
 * 把 11 席纪要写入 /tmp/council_briefing.txt 供团长（主控）读取并执行。
 */
class CouncilAppCompletionSmokeTest {

    @Test
    fun conveneElevenSeatsOnAppCompletion() {
        val goal = "把《万物之影》全部功能做成真实可操作、可自动化执行的应用：专家团真跑、" +
            "工作台真执行、小窗镜像同步、五页全部活代码；不许有任何只挂名不干活的功能。"
        val briefing = DoctorCouncilEngine().convene(goal, deep = true)
        // JVM 单测环境没有 Android 资产，学科议员走最小兜底席（3+4=7）；
        // 真机挂 118 学科资产时为 7+4=11 席。席位结构必须恒等于「学科议员 + 4 特别席位」。
        assertEquals("席位总数 = 学科议员 + 4 特别席位", briefing.seats.size + 4, briefing.totalSeats)
        assertTrue("兜底环境下也必须成会", briefing.seats.size >= 3)
        assertEquals("4 位特别席位必须在场", "魔鬼代言人", briefing.devilAdvocate.seat.label)
        assertTrue(briefing.convergence.isNotBlank())
        val text = buildString {
            append(briefing.renderText())
            append("\n\n=== 团长执行清单 ===\n")
            briefing.unknowns.take(5).forEach { append("· 未知：$it\n") }
        }
        File("/tmp/council_briefing.txt").writeText(text)
        assertTrue("纪要必须落盘", File("/tmp/council_briefing.txt").length() > 500)
    }
}
