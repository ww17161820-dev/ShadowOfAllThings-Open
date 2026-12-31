package com.shadow.allthings.omni

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/** 旁路轨迹持久化节流：不阻塞主链路，但关键状态变更立即落盘。 */
class DurableRunJournalThrottleTest {

    @Test
    fun `步骤回执节流写盘而状态变更强制落盘`() {
        val f = Files.createTempFile("shadow-journal", ".json").toFile()
        DurableRunJournal.resetForTest()
        DurableRunJournal.attachStorage(f)
        val rec = DurableRunJournal.start("防卡壳验证")
        assertTrue(f.readText().contains(rec.runId))

        f.writeText("SENTINEL")
        repeat(DurableRunJournal.PERSIST_EVERY - 1) { i ->
            DurableRunJournal.recordStep(rec.runId,
                JournalStep(index = i, status = JournalStepStatus.DONE, accepted = true))
        }
        assertEquals("SENTINEL", f.readText()) // 未满阈值不写盘

        DurableRunJournal.recordStep(rec.runId,
            JournalStep(index = DurableRunJournal.PERSIST_EVERY, status = JournalStepStatus.DONE))
        assertTrue(f.readText().contains(rec.runId)) // 达到阈值才落盘

        f.writeText("SENTINEL2")
        DurableRunJournal.updateStatus(rec.runId, JournalRunStatus.COMPLETED,
            accepted = true, acceptanceSummary = "全步通过")
        assertTrue(f.readText().contains(rec.runId)) // 状态变更强制落盘
        assertTrue(DurableRunJournal.get(rec.runId)?.steps.orEmpty().size >= DurableRunJournal.PERSIST_EVERY)
        assertTrue(DurableRunJournal.cacheEligible(rec.runId))
        DurableRunJournal.resetForTest()
        f.delete()
    }
}
