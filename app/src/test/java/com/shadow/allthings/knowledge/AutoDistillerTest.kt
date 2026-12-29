package com.shadow.allthings.knowledge

import com.shadow.allthings.data.KnowledgeLibrary
import com.shadow.allthings.data.KnowledgeStage
import com.shadow.allthings.data.OecdTaxonomy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 自动蒸馏的主题规划必须是纯函数：轮转、限定库内 sub_tag、不给空主题。 */
class AutoDistillerTest {

    @Test
    fun `规划的主题不会为空且只来自本库`() {
        KnowledgeLibrary.entries.forEach { lib ->
            val plan = AutoDistiller.planFor(lib, KnowledgeStage.L2, 0)
            assertEquals(lib, plan.library)
            assertTrue(plan.topics.isNotEmpty())
            plan.topics.forEach { topic ->
                assertTrue("主题不应为空", topic.isNotBlank())
                assertTrue(
                    "主题 $topic 应属于 ${lib.label} 的白名单",
                    OecdTaxonomy.subTags(lib).contains(topic) ||
                        topic == lib.label
                )
            }
            plan.subTags.forEach { tag ->
                assertTrue(OecdTaxonomy.subTags(lib).contains(tag))
            }
        }
    }

    @Test
    fun `不同轮次会轮转到不同主题`() {
        val first = AutoDistiller.planFor(KnowledgeLibrary.ENCYCLOPEDIA, KnowledgeStage.L1, 0).topics
        val second = AutoDistiller.planFor(KnowledgeLibrary.ENCYCLOPEDIA, KnowledgeStage.L1, 1).topics
        assertFalse(first == second)
    }

    @Test
    fun `轮次取模不会越界`() {
        val plan = AutoDistiller.planFor(KnowledgeLibrary.GAME, KnowledgeStage.L4, 97)
        assertTrue(plan.topics.isNotEmpty())
        assertTrue(plan.topics.size <= 3)
        assertTrue(AutoDistiller.planFor(KnowledgeLibrary.GAME, KnowledgeStage.L4, -3).topics.isNotEmpty())
    }

    @Test
    fun `联网自动追新有 30 分钟节流窗口`() {
        assertEquals(30 * 60 * 1000L, AutoDistiller.AUTO_TRACK_INTERVAL_MS)
    }

    @Test
    fun `轮转游标按七大知识库四阶覆盖`() {
        val libs = HashSet<KnowledgeLibrary>()
        repeat(KnowledgeLibrary.entries.size * 4) { turn ->
            val lib = KnowledgeLibrary.entries[turn % KnowledgeLibrary.entries.size]
            val stage = KnowledgeStage.of(turn % 4 + 1)
            val plan = AutoDistiller.planFor(lib, stage, turn)
            libs.add(plan.library)
        }
        assertEquals(KnowledgeLibrary.entries.size, libs.size)
    }
}
