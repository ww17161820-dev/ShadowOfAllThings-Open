package com.shadow.allthings

import com.shadow.allthings.data.KnowledgeEntry
import com.shadow.allthings.data.KnowledgeLibrary
import com.shadow.allthings.data.KnowledgeStage
import com.shadow.allthings.dialog.KnowledgeAnswer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 知识问答口径：首行点题、正文不截断、SOP 只抽真实步骤，不编造。 */
class KnowledgeAnswerTest {

    private fun entry(content: String, title: String = "物品质证") = KnowledgeEntry(
        id = 1L,
        library = KnowledgeLibrary.TROUBLESHOOTING,
        title = title,
        stage = KnowledgeStage.L2,
        tags = emptyList(),
        content = content
    )

    @Test
    fun firstLineIsTopicWithoutSmallTalk() {
        val text = KnowledgeAnswer.compose(entry("质检的核心是先把标准写死，再逐项比对。"), emptyList())
        assertTrue(text.startsWith("【物品质证】"))
        listOf("好的", "为您", "以下是").forEach { banned ->
            assertFalse("回答里不该出现废话：$banned", text.contains(banned))
        }
        assertTrue("必须标明本地库真实命中条数", text.contains("命中"))
    }

    @Test
    fun bodyIsKeptInFullWithoutTruncation() {
        val first = "第一段完整说明".repeat(200)
        val second = "第二段完整说明".repeat(200)
        val text = KnowledgeAnswer.compose(entry("$first\n\n$second"), emptyList())
        assertTrue(text.contains(first))
        assertTrue(text.contains(second))
    }

    @Test
    fun sopOnlyWhenAuthorWroteSteps() {
        val withSteps = KnowledgeAnswer.compose(
            entry("准备材料\n\n1. 取样 5 克\n2. 加水溶解\n3. 记录结果"),
            emptyList()
        )
        assertTrue(withSteps.contains("▍实操工序（SOP）"))
        assertTrue(withSteps.contains("1. 取样 5 克"))

        val plain = KnowledgeAnswer.compose(entry("这是一段说明，没有任何工序。"), emptyList())
        assertFalse("没有步骤行就不许编 SOP", plain.contains("SOP"))
    }
}
