package com.shadow.allthings.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 顶部 30% 图纸 = 同一主体「我叫它干什么 → 它开口 → 它动手」的契约验收。 */
class ConsciousnessIdentityTest {

    private fun repoRoot(): File {
        var d = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (d.parentFile != null) {
            if (File(d, "app/build.gradle.kts").exists()) return d
            d = d.parentFile
        }
        return File(".").absoluteFile
    }

    private fun source(rel: String): String =
        File(repoRoot(), "app/src/main/java/com/shadow/allthings/$rel").readText()

    @Test
    fun `本体契约零问题且五个同源环节齐全`() {
        assertTrue(ConsciousnessIdentity.verify().joinToString("; "), ConsciousnessIdentity.verify().isEmpty())
        assertEquals("影子意识", ConsciousnessIdentity.NAME)
        assertEquals(5, ConsciousnessIdentity.links.size)
        assertEquals(
            listOf("下指令", "开口", "动手", "回合互斥", "本体呈现"),
            ConsciousnessIdentity.links.map { it.name }
        )
        ConsciousnessIdentity.links.forEach {
            assertTrue("${it.name} 缺生产入口", it.productionEntry.contains("→") ||
                it.productionEntry.contains("MinimalPageFrame"))
            assertTrue("${it.name} 缺开源对标", it.openSourceAnchor.isNotBlank())
        }
        // 契约必须挂进运行期自检链，不能只是文件里的一段说明
        assertTrue(source("core/LiveWiringContract.kt").contains("ConsciousnessIdentity.verify()"))
    }

    @Test
    fun `状态条四行真源严格映射不另写台词`() {
        val turn = ConsciousnessIdentity.Turn("执行", "打开设置", "我来打开设置", "点击设置图标")
        assertEquals(
            listOf("影子意识 · 执行", "你：打开设置", "它说：我来打开设置", "它做：点击设置图标"),
            turn.lines
        )
        val idle = ConsciousnessIdentity.Turn("待机", "", "", "")
        assertEquals("你：直接说话或输入指令", idle.lines[1])
        assertEquals("它说：待命中", idle.lines[2])
        assertEquals("它做：待命", idle.lines[3])
    }

    @Test
    fun `图纸点击下指令与发声动手同源且状态条只读真源`() {
        val vm = source("ui/ShadowViewModel.kt")
        val frame = source("ui/components/MinimalPageFrame.kt")
        // 批次 F4：SubjectScreen 已迁入 :feature:subject
        val subject = File(repoRoot(), "feature/subject/src/main/java/com/shadow/feature/subject/SubjectScreen.kt").readText()

        assertTrue("fun onConsciousnessTap() = toggleListening()" in vm)
        assertTrue("vm.onConsciousnessTap()" in frame)
        assertTrue("VoiceStreamBridge.speak(speakable)" in vm)
        assertTrue("lastSpokenLine = speakable" in vm)
        assertTrue("UniversalAgentRunner.run(" in vm)
        assertTrue("VoiceStreamBridge.gate" in vm)
        // 5.6.11 极简单行：相位 / 真实发声 / 真实执行链均读唯一真源；用户指令不再在顶栏重复占行
        for (token in listOf("vm.digitalPhase.label", "vm.lastSpokenLine", "vm.consciousnessAction")) {
            assertTrue("状态条未读真源 $token", token in frame)
        }
        // 意识页内容区不得再重复占 30%，顶部 30% 只归图纸与本体状态条
        assertTrue("weight(if (imeVisible) 0.12f else 0.30f)" !in subject)
        assertTrue("weight(0.70f)" !in subject)
        assertTrue("R.drawable.shadow_consciousness" in frame)
        assertTrue("val bannerHeight = maxHeight * 0.3f" in frame)
    }
}
