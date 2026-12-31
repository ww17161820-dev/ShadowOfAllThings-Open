package com.shadow.allthings.core.expert

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExpertCareerNamingTest {

    @Test
    fun `old 问答抽出主题而不是整句问话`() {
        val name = ExpertCareerNaming.displayName(
            "[销售营销] 我正在写关于非股票证券的词条，想了解一下背景知识，你能详细介绍一下吗？",
            "销售营销", "old", 1L
        )
        assertEquals("非股票证券·销售营销主题画像", name)
        assertFalse(name.contains("？"))
        assertFalse(name.contains("你"))
    }

    @Test
    fun `百科撰写员人设句能抽出真实词条名`() {
        val name = ExpertCareerNaming.displayName(
            "[财务法务实务] 你是一名经管领域百科词条撰写员，请详细解释一下非营利组织清算，要求表达严谨",
            "财务法务实务", "work", 12L
        )
        assertEquals("非营利组织清算·财务法务实务主题画像", name)
    }

    @Test
    fun `样例前缀不会让所有卡片都叫样例`() {
        val name = ExpertCareerNaming.displayName(
            "样例：中层承接耗竭", "团队管理", "work", 8266L
        )
        assertEquals("中层承接耗竭·团队管理主题画像", name)
    }

    @Test
    fun `截断问句也能抽出主题`() {
        val name = ExpertCareerNaming.displayName(
            "[财务法务实务] 我想了解一下非股权支付额，你能非常详细地介绍一下吗，这样我就不",
            "财务法务实务", "work", 2L
        )
        assertEquals("非股权支付额·财务法务实务主题画像", name)
    }

    @Test
    fun `纯提示词开头不会被当成职业名`() {
        val name = ExpertCareerNaming.displayName(
            "你是一名经管领域百科词条撰写员",
            "财务法务实务", "work", 123L
        )
        assertEquals("财务法务实务·开源问答#123 画像", name)
    }

    @Test
    fun `骨架任务保留岗位与任务`() {
        val name = ExpertCareerNaming.displayName(
            "[B·职业分类骨架] 互联网与软件·项目经理｜任务排期",
            "项目经理", "skeleton", 9279L
        )
        assertEquals("互联网与软件·项目经理·任务排期·职业骨架画像", name)
    }

    @Test
    fun `官方证书用证书后岗位名`() {
        val name = ExpertCareerNaming.displayName(
            "[A·官方证书精编] 执业医师（临床类别）｜临床执业医师",
            "临床医师", "official_cert", 9241L
        )
        assertEquals("临床执业医师·职业资格画像", name)
    }

    @Test
    fun `繁体异体字统一成简体`() {
        assertEquals("全域进度总览", ExpertCareerNaming.simplified("全域進度總覽"))
        assertEquals("专案实作纪录", ExpertCareerNaming.simplified("專案實作紀錄"))
    }

    @Test
    fun `问答主题边界不冒充正式职业`() {
        val b = ExpertCareerNaming.boundary("work")
        assertTrue(b.contains("非正式职业"))
        assertTrue(b.contains("开源"))
        assertTrue(ExpertCareerNaming.boundary("skeleton").contains("骨架"))
        assertTrue(ExpertCareerNaming.boundary("official_cert").contains("非官方授权"))
    }
}
