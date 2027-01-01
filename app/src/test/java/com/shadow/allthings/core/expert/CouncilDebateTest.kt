package com.shadow.allthings.core.expert

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 会诊辩论收敛引擎（v5.6.4）单测：立场规范化 / 加权投票与仲裁升级 / 辩论修正 /
 * SOP 会诊处方。全部纯逻辑 JVM 可测，不依赖 Android。
 */
class CouncilDebateTest {

    private fun pos(
        name: String,
        evidence: ExpertEvidence,
        executed: Boolean = true,
        confidence: Int = 80
    ) = CouncilDebate.CouncilPosition(
        expertName = name,
        bindingLabel = "测试执行器",
        stance = CouncilDebate.CouncilStanceCode.fromEvidence(evidence, executed),
        confidence = confidence,
        executed = executed,
        keyPoint = "$name 的回执要点"
    )

    @Test
    fun stanceIsNormalizedFromEvidenceNotInvented() {
        // 立场一律由证据类型机械映射：真执行→支持；仅镜像→有条件支持；无回执→证据不足
        assertEquals(CouncilDebate.CouncilStanceCode.SUPPORT,
            CouncilDebate.CouncilStanceCode.fromEvidence(ExpertEvidence.EXECUTED_FACT, true))
        assertEquals(CouncilDebate.CouncilStanceCode.CONDITIONAL,
            CouncilDebate.CouncilStanceCode.fromEvidence(ExpertEvidence.LOCAL_KB, true))
        assertEquals(CouncilDebate.CouncilStanceCode.INSUFFICIENT,
            CouncilDebate.CouncilStanceCode.fromEvidence(ExpertEvidence.EXECUTED_FACT, false))
        assertEquals(CouncilDebate.CouncilStanceCode.INSUFFICIENT,
            CouncilDebate.CouncilStanceCode.fromEvidence(ExpertEvidence.UNVERIFIED, true))
    }

    @Test
    fun strongConsensusIsAdoptedDirectly() {
        val r = CouncilDebate.vote(listOf(
            pos("甲", ExpertEvidence.EXECUTED_FACT),
            pos("乙", ExpertEvidence.EXECUTED_FACT),
            pos("丙", ExpertEvidence.EXECUTED_FACT, confidence = 80)
        ))
        // 三席全为「已执行事实」级支持：加权 4+4+4=12/12=1.00 ≥ 0.75 直接采信
        assertEquals(CouncilDebate.CouncilStanceCode.SUPPORT, r.winner)
        assertFalse(r.escalated)
        assertTrue(r.ratio >= CouncilDebate.ESCALATION_RATIO)
        assertTrue(r.note.contains("直接采信"))
    }

    @Test
    fun splitVoteEscalatesToArbitration() {
        val r = CouncilDebate.vote(listOf(
            pos("甲", ExpertEvidence.EXECUTED_FACT),                 // 支持 4 票
            pos("乙", ExpertEvidence.LOCAL_KB, confidence = 65),      // 有条件 3 票
            pos("丙", ExpertEvidence.LOCAL_KB, confidence = 65)       // 有条件 3 票
        ))
        // 4/10 = 0.40 < 0.75 → 升级仲裁
        assertTrue(r.escalated)
        assertTrue(r.note.contains("升级"))
        assertNotNull(r.winner)
    }

    @Test
    fun noExecutedSeatsMeansEverythingEscalatesAndNoFakeConsensus() {
        val r = CouncilDebate.vote(listOf(
            pos("甲", ExpertEvidence.UNVERIFIED, executed = false),
            pos("乙", ExpertEvidence.UNVERIFIED, executed = false)
        ))
        assertNull(r.winner)
        assertTrue(r.escalated)
        assertTrue(r.note.contains("不构成决议"))
    }

    @Test
    fun emptyPositionsEscalates() {
        val r = CouncilDebate.vote(emptyList())
        assertTrue(r.escalated)
        assertNull(r.winner)
    }

    @Test
    fun reviseMaintainsOnRerunExecutedFact() {
        val p = pos("甲", ExpertEvidence.EXECUTED_FACT)
        val rerun = ExpertWorkbench.Outcome(true, "能力卡自检", "复跑回执", ExpertEvidence.EXECUTED_FACT)
        val rev = CouncilDebate.revise(p, rerun)
        assertTrue(rev.maintained)
        assertTrue(rev.executed)
        assertTrue(rev.reason.contains("维持"))
    }

    @Test
    fun reviseDowngradesHonestlyOnFailedRerun() {
        val p = pos("甲", ExpertEvidence.EXECUTED_FACT)
        val rerun = ExpertWorkbench.Outcome(false, "执行器", "脚本失败：超时", ExpertEvidence.UNVERIFIED)
        val rev = CouncilDebate.revise(p, rerun)
        assertFalse(rev.maintained)
        assertTrue(rev.reason.contains("未返回真实回执"))
    }

    @Test
    fun debatePromptContainsOwnStanceAndPeerPoints() {
        val self = pos("甲", ExpertEvidence.EXECUTED_FACT)
        val peers = listOf(pos("乙", ExpertEvidence.LOCAL_KB), pos("丙", ExpertEvidence.EXECUTED_FACT))
        val prompt = CouncilDebate.debatePrompt(self, peers, "量子纠错路线")
        assertTrue(prompt.contains("支持"))
        assertTrue(prompt.contains("乙"))
        assertTrue(prompt.contains("用你自己绑定的执行器"))
    }

    @Test
    fun prescriptionRendersStructuredSopWithStepsAndAcceptance() {
        val vote = CouncilDebate.vote(listOf(pos("甲", ExpertEvidence.EXECUTED_FACT)))
        val rx = CouncilDebate.prescription(
            query = "给家庭做一份年度保障方案",
            positions = listOf(pos("甲", ExpertEvidence.EXECUTED_FACT), pos("乙", ExpertEvidence.LOCAL_KB)),
            revisions = listOf(CouncilDebate.CouncilRevision("甲", true, "复跑维持", true)),
            vote = vote,
            unknowns = listOf("无法核验用户实际收入")
        )
        assertTrue(rx.contains("【会诊处方 · SOP 结构化交付物】"))
        assertTrue(rx.contains("目标："))
        assertTrue(rx.contains("一、共识（规范化投票）"))
        assertTrue(rx.contains("二、成员分工"))
        assertTrue(rx.contains("1. 甲"))
        assertTrue(rx.contains("依赖第 1 步"))
        assertTrue(rx.contains("四、验收标准"))
        assertTrue(rx.contains("已执行事实"))
        assertTrue(rx.contains("无法核验用户实际收入"))
    }

    @Test
    fun prescriptionDegradesWhenNoExecutedSeat() {
        val vote = CouncilDebate.vote(emptyList())
        val rx = CouncilDebate.prescription("任意目标", listOf(
            pos("甲", ExpertEvidence.UNVERIFIED, executed = false)
        ), emptyList(), vote, emptyList())
        assertTrue(rx.contains("需重新会诊"))
    }

    @Test
    fun constantsPinTerminationAndEscalation() {
        // LangGraph 条件边思想固化：轮数由代码钉死（程序保证终止），阈值 0.75
        assertEquals(1, CouncilDebate.DEBATE_ROUNDS)
        assertEquals(0.75, CouncilDebate.ESCALATION_RATIO, 0.0001)
        assertEquals(4, CouncilDebate.DEBATE_MAX_SEATS)
    }

    @Test
    fun archivePruneKeepsNewestAndDeletesOldest() {
        // v5.6.5 容量控制：保留最近 KEEP 份，删最旧
        val dir = org.junit.rules.TemporaryFolder().apply { create() }
        try {
            val keep = 5
            for (i in 1..8) {
                java.io.File(dir.root, "council-20270101-0000%02d-topic.txt".format(i)).writeText("简报$i")
            }
            val removed = CouncilArchive.prune(dir.root, keep)
            assertEquals(3, removed)
            val remain = dir.root.listFiles()!!.map { it.name }.sorted()
            assertEquals(5, remain.size)
            // 最旧的 1-3 被删，最新 4-8 保留
            assertTrue(remain.first().contains("000004"))
            assertTrue(remain.last().contains("000008"))
        } finally {
            dir.delete()
        }
    }

    @Test
    fun archivePruneNeverDeletesWhenUnderLimit() {
        val dir = org.junit.rules.TemporaryFolder().apply { create() }
        try {
            java.io.File(dir.root, "council-a.txt").writeText("x")
            java.io.File(dir.root, "council-b.txt").writeText("y")
            assertEquals(0, CouncilArchive.prune(dir.root, CouncilArchive.KEEP))
            assertEquals(2, dir.root.listFiles()!!.size)
        } finally {
            dir.delete()
        }
    }
}
