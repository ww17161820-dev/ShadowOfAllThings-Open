package com.shadow.allthings

import com.shadow.allthings.automation.ScreenSnapshot
import com.shadow.allthings.automation.UiElement
import com.shadow.allthings.data.ActionStep
import com.shadow.allthings.data.ActionType
import com.shadow.allthings.world.owm.OwmActionBridge
import com.shadow.allthings.world.owm.OwmConfidence
import com.shadow.allthings.world.owm.OwmReflectionStore
import com.shadow.allthings.world.owm.OwmStateTable
import com.shadow.allthings.world.owm.OwmWorldBrain
import com.shadow.allthings.world.owm.UiPrimitiveLexicon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * 世界大脑 L4 守卫：真实动作链闭环（步前抓屏 → 执行 → 步后回写 → 反思提醒 → 落盘）。
 */
class OwmBridgeTest {

    private fun el(text: String = "", viewId: String = "", top: Int = 0): UiElement =
        UiElement(
            text = text, desc = "", viewId = viewId, className = "android.widget.Button",
            clickable = true, editable = false, focused = false, enabled = true,
            left = 0, top = top, right = 100, bottom = top + 40, depth = 0
        )

    private fun snap(pkg: String, fp: String, vararg elements: UiElement): ScreenSnapshot =
        ScreenSnapshot(pkg, elements.toList(), fp)

    private fun brain(dir: File? = null, autoSaveEvery: Int = 12): OwmWorldBrain {
        val d = dir?.also { it.mkdirs() }
        return OwmWorldBrain(
            UiPrimitiveLexicon(d?.let { File(it, "lexicon.json") }),
            OwmStateTable(d?.let { File(it, "state_table.json") }),
            OwmConfidence(d?.let { File(it, "confidence.json") }),
            reflection = OwmReflectionStore(d?.let { File(it, "reflections.json") }),
            autoSaveEvery = autoSaveEvery
        )
    }

    private fun repoRoot(): File {
        var dir = File(System.getProperty("user.dir"))
        while (!File(dir, "settings.gradle.kts").isFile) {
            dir = dir.parentFile ?: return File(".")
        }
        return dir
    }

    private fun read(rel: String): String = File(repoRoot(), rel).readText(Charsets.UTF_8)

    private val from = snap(
        "com.demo", "s0",
        el(text = "设置", viewId = "com.demo:id/settings", top = 10),
        el(text = "网络", viewId = "com.demo:id/network", top = 20)
    )
    private val to = snap(
        "com.demo", "s1",
        el(text = "WiFi", viewId = "com.demo:id/wifi", top = 10),
        el(text = "蓝牙", viewId = "com.demo:id/bt", top = 20)
    )
    private val tapSettings = ActionStep(type = ActionType.TAP_TEXT, target = "设置")

    @Test
    fun `动作标签_同类型同目标归一_非界面动作不记`() {
        val b = OwmActionBridge(brain(), { from })
        assertEquals("tap_text:设置", b.labelOf(tapSettings))
        assertEquals("tap_text:设置", b.labelOf(ActionStep(type = ActionType.TAP_VISION_TEXT, target = "设置")))
        assertEquals("tap_xy:10,20", b.labelOf(ActionStep(type = ActionType.TAP_POINT, x = 10, y = 20)))
        assertEquals("open_app:微信", b.labelOf(ActionStep(type = ActionType.OPEN_APP, target = "微信")))
        assertEquals("input:账号", b.labelOf(ActionStep(type = ActionType.INPUT_TEXT, target = "账号")))

        // 不改变界面的步骤：返回 null，且不抓屏
        var reads = 0
        val probe = OwmActionBridge(brain(), { reads++; from })
        listOf(
            ActionType.WAIT, ActionType.CHAT, ActionType.SCRIPT, ActionType.HTTP,
            ActionType.NOTIFY, ActionType.VISION_READ, ActionType.SCREENSHOT_CHECK
        ).forEach { type ->
            assertNull("$type 不应产生 OWM 动作标签", probe.labelOf(ActionStep(type = type)))
            assertNull("$type 不应抓屏", probe.beginStep(ActionStep(type = type)))
        }
        assertEquals("非界面动作不得触发抓屏", 0, reads)
    }

    @Test
    fun `步前抓屏_步后回写_三次成功后预测不再弃权`() {
        val brain = brain()
        var cur: ScreenSnapshot? = from
        val bridge = OwmActionBridge(brain, { cur })
        repeat(3) {
            val f = bridge.beginStep(tapSettings)
            assertEquals("s0", f?.fingerprint)
            cur = to
            val rec = bridge.finishStep(f, tapSettings, ok = true)
            assertNotNull(rec)
            assertEquals("tap_text:设置", rec!!.action)
            assertTrue(rec.ok)
            assertEquals("s0", rec.from)
            assertEquals("s1", rec.to)
            cur = from
        }
        val sig = brain.signatureOf(from).hash
        val edge = brain.table.edge("com.demo", "s0", sig, "tap_text:设置")
        assertNotNull(edge)
        assertEquals(3, edge!!.success)
        assertTrue(edge.known)

        val pred = brain.predict(from, "tap_text:设置")
        assertFalse("成功学到的迁移应不再弃权", pred.abstained)
        assertEquals("s1", pred.target)
        assertTrue("已有把握后回执 predicted 应为 true", bridge.finishStep(from, tapSettings, true)!!.predicted)
    }

    @Test
    fun `连续失败两次后反思生效_提醒换路且act弃权_一次成功即撤销`() {
        val brain = brain()
        val bridge = OwmActionBridge(brain, { to })
        repeat(2) { bridge.finishStep(from, tapSettings, ok = false, note = "找不到按钮") }

        val sig = brain.signatureOf(from).hash
        val edge = brain.table.edge("com.demo", "s0", sig, "tap_text:设置")
        assertNotNull(edge)
        assertEquals(2, edge!!.failure)
        assertEquals(0, edge.success)
        assertFalse("从未成功过不算 stale", edge.stale)
        assertTrue(brain.reflection.size() > 0)

        val tip = bridge.advisory(from, tapSettings)
        assertNotNull("失败两次后步前必须提醒", tip)
        assertTrue(tip!!.contains("失败"))

        val decision = brain.act(from, "tap_text:设置")
        assertNull("被反思否决的动作不得再被推荐", decision.action)
        assertEquals("abstain", decision.mode)

        // 成功一次 → 反思撤销，提醒消失
        bridge.finishStep(from, tapSettings, ok = true)
        assertNull(bridge.advisory(from, tapSettings))
        assertNull(brain.reflection.advise("com.demo", sig, "tap_text:设置"))
    }

    @Test
    fun `做对后连续失败退回不知道_提醒重新验证`() {
        val brain = brain()
        val bridge = OwmActionBridge(brain, { to })
        bridge.finishStep(from, tapSettings, ok = true)
        // 成功后的第一次失败：还没到"方式变了"的阈值
        bridge.finishStep(from, tapSettings, ok = false, note = "按钮换了")
        val sig = brain.signatureOf(from).hash
        val e1 = brain.table.edge("com.demo", "s0", sig, "tap_text:设置")!!
        assertFalse("只失败一次不算方式改变", e1.stale)

        // 第二次失败 → stale（退回不知道），反思也累计到两次
        bridge.finishStep(from, tapSettings, ok = false, note = "按钮换了")
        val e2 = brain.table.edge("com.demo", "s0", sig, "tap_text:设置")!!
        assertTrue("做对过的路连续失败两次应退回不知道", e2.stale)
        assertFalse(e2.known)
        assertEquals(1, e2.success)
        val tip = bridge.advisory(from, tapSettings)
        assertNotNull("状态已退回不知道，步前应提醒重新验证", tip)

        // 再成功一次 → 立刻恢复"知道"
        bridge.finishStep(from, tapSettings, ok = true)
        val e3 = brain.table.edge("com.demo", "s0", sig, "tap_text:设置")!!
        assertFalse(e3.stale)
        assertTrue(e3.known)
    }

    @Test
    fun `快照缺失或异常不拖垮动作链`() {
        val b = brain()
        val throwing = OwmActionBridge(b, { error("screen capture failed") })
        assertNull(throwing.beginStep(tapSettings))
        assertNull(throwing.finishStep(from, tapSettings, true))

        val empty = OwmActionBridge(b, { null })
        assertNull(empty.beginStep(tapSettings))
        assertNull(empty.finishStep(from, tapSettings, true))
        assertNull("无 from 时不得记录", OwmActionBridge(b, { to }).finishStep(null, tapSettings, true))

        val blank = OwmActionBridge(b, { snap("", "", el(text = "x")) })
        assertNull("包名为空的屏不可用", blank.beginStep(tapSettings))

        assertEquals("异常路径不应污染状态表", 0, b.table.size())
    }

    @Test
    fun `状态表落盘后重启仍记得`() {
        val dir = Files.createTempDirectory("owm-bridge").toFile()
        dir.deleteOnExit()

        val first = brain(dir)
        val bridge = OwmActionBridge(first, { to })
        repeat(3) { bridge.finishStep(from, tapSettings, ok = true) }
        first.save()

        // 模拟进程重启：同一目录新开一份世界大脑
        val restarted = brain(dir)
        restarted.load()
        val pred = restarted.predict(from, "tap_text:设置")
        assertFalse("重启后仍应记得做对过的路", pred.abstained)
        assertEquals("s1", pred.target)
    }

    @Test
    fun `在线学习自动落盘_摘要与最近经验可读`() {
        val dir = Files.createTempDirectory("owm-autosave").toFile()
        dir.deleteOnExit()

        val first = brain(dir, autoSaveEvery = 3)
        val bridge = OwmActionBridge(first, { to })
        repeat(3) { bridge.finishStep(from, tapSettings, ok = true) }
        assertTrue("摘要必须可读", first.summaryText().contains("已知"))
        assertTrue(first.summaryText().contains("词典"))
        assertTrue("最近学会应有内容", first.recentKnown().any { it.contains("tap_text:设置") })

        // 没有显式 save()：自动落盘的一批已经写到应用自己的目录
        val restarted = brain(dir)
        restarted.load()
        val pred = restarted.predict(from, "tap_text:设置")
        assertFalse("自动落盘后重启仍记得", pred.abstained)
        assertEquals("s1", pred.target)
    }

    @Test
    fun `跨层接线守卫_动作链_无障碍_运行时_生命舱`() {
        val executor = read("app/src/main/java/com/shadow/allthings/automation/ActionChainExecutor.kt")
        assertTrue("动作链必须有世界大脑闭环开关", executor.contains("private val owmEnabled: Boolean = true"))
        assertTrue(executor.contains("appRuntime.owmActionBridge"))
        assertTrue("步前抓屏", executor.contains("owmBridge.beginStep(step)"))
        assertTrue("步前提醒", executor.contains("advisory(owmFrom, step)"))
        assertTrue("学习结果必须落盘", executor.contains("appRuntime.owm.save()"))
        assertFalse("底层统一入口已回写，动作链不得重复记录", executor.contains("owmBridge?.finishStep"))

        val a11y = read("app/src/main/java/com/shadow/allthings/automation/AccessibilityBridge.kt")
        assertTrue("无障碍桥必须有世界大脑注入点", a11y.contains("var owmBridgeProvider"))
        assertTrue("所有真实动作统一经过 perform 包装", a11y.contains("private suspend fun performInner(step: ActionStep)"))
        assertTrue("动作后回写状态表", a11y.contains("bridge.finishStep("))
        assertTrue("动作前抓屏", a11y.contains("serviceRef.get()?.captureSnapshot()"))

        val runtime = read("app/src/main/java/com/shadow/allthings/core/ShadowRuntime.kt")
        assertTrue(runtime.contains("val owmActionBridge"))
        assertTrue(runtime.contains("OwmActionBridge("))
        assertTrue("初始化时把世界大脑注入无障碍统一入口", runtime.contains("owmBridgeProvider = { owmActionBridge }"))

        val bridge = read("app/src/main/java/com/shadow/allthings/world/owm/OwmActionBridge.kt")
        assertTrue(bridge.contains("brain.observe(f, action, to, ok"))
        assertTrue(bridge.contains("brain.predict(f, action"))
        assertTrue("OWM 出错不得拖垮动作链", bridge.contains("runCatching"))

        val panel = read("app/src/main/java/com/shadow/allthings/ui/components/WorldLivingPanel.kt")
        assertTrue("生命舱必须展示世界大脑摘要", panel.contains("vm.worldBrainSummary"))
        assertTrue(panel.contains("vm.worldBrainRecent"))
        assertTrue(panel.contains("vm.refreshWorldBrain()"))
        val vm = read("app/src/main/java/com/shadow/allthings/ui/ShadowViewModel.kt")
        assertTrue(vm.contains("fun refreshWorldBrain()"))
        assertTrue(vm.contains("appRuntime.owm.summaryText()"))
        assertTrue(vm.contains("appRuntime.owm.recentKnown(4)"))
        assertTrue(vm.contains("fun forgetWorldBrain()"))
    }
}
