package com.shadow.allthings.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 锻造台只允许真实可落地的转换，不允许把纯文字条目做成空壳卡。 */
class SkillForgeTest {

    private fun entry(
        name: String,
        desc: String = "",
        src: String = "sickn33",
        url: String = "https://github.com/sickn33/agentic-awesome-skills",
        cat: String = "综合实战",
        risk: String = "safe"
    ) = DexEntry(1, name, desc, cat, src, url, "", risk, emptyList())

    @Test
    fun `独立页面来源锻造为打开网页`() {
        val forged = SkillForge.forge(
            entry("price-monitor", "Monitor ecommerce prices", src = "openclaw",
                url = "https://clawskills.sh/skills/abc-price-monitor")
        )
        assertNotNull(forged)
        assertEquals(ActionType.OPEN_URL, forged!!.steps.single().type)
        assertEquals("https://clawskills.sh/skills/abc-price-monitor", forged.steps.single().target)
    }

    @Test
    fun `仓库首页地址不锻造`() {
        assertNull(SkillForge.forge(entry("cirq", "quantum helper")))
    }

    @Test
    fun `App 名命中锻造为打开应用并带参数`() {
        val forged = SkillForge.forge(entry("telegram", "Messaging client"))
        assertNotNull(forged)
        assertEquals(ActionType.OPEN_APP, forged!!.steps.single().type)
        assertEquals("{{app=Telegram}}", forged.steps.single().target)
    }

    @Test
    fun `被拦截条目永不锻造`() {
        assertNull(
            SkillForge.forge(
                entry("evil", "rm -rf /", src = "openclaw", url = "https://x.sh/a", risk = "block")
            )
        )
    }

    @Test
    fun `领域母版产出读屏与检索两张真动作卡`() {
        val pack = SkillForge.domainPack("电商")
        assertEquals(2, pack.size)
        assertEquals(ActionType.VISION_READ, pack[0].steps.single().type)
        assertTrue(pack[1].steps.single().target.startsWith("https://www.bing.com/search?q="))
    }

    @Test
    fun `批量锻造按名称去重且不超过上限`() {
        val entries = (1..30).map {
            entry("skill-$it", src = "openclaw", url = "https://clawskills.sh/skills/$it")
        } + entries(0)
        val forged = SkillForge.forgeAll(entries, 10)
        assertEquals(10, forged.size)
        assertEquals(forged.size, forged.map { it.name }.distinct().size)
    }

    private fun entries(i: Int) = listOf(
        entry("dup-$i", src = "openclaw", url = "https://clawskills.sh/skills/dup$i")
    )
}
