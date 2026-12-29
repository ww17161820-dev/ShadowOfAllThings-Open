package com.shadow.allthings

import com.shadow.allthings.digital.ActionAttemptOutcome
import com.shadow.allthings.digital.ActionRecovery
import com.shadow.allthings.digital.ActionSpec
import com.shadow.allthings.digital.DigitalLifeController
import com.shadow.allthings.digital.DigitalPersona
import com.shadow.allthings.digital.DigitalPlanner
import com.shadow.allthings.digital.RecoveryKind
import com.shadow.allthings.digital.TaskStatus
import com.shadow.allthings.digital.UnifiedScreenState
import com.shadow.allthings.digital.VerifiedActionLoop
import com.shadow.allthings.spatial.Spatial3DEngine
import com.shadow.allthings.spatial.Spatial3DMode
import com.shadow.allthings.spatial.Spatial3DMood
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/** v2.1.3-3d-ultra 数字生命专项验收：程序化黑曜机神网格 + 规则内核随机变异。 */
class Ultra2130Test {

    @Test
    fun `数字生命黑曜机神场景网格完整且可动画`() {
        val partsA = Spatial3DEngine.buildScene(Spatial3DMode.AVATAR, emptyList(), Spatial3DMood.IDLE, 0L)
        val partsB = Spatial3DEngine.buildScene(Spatial3DMode.AVATAR, emptyList(), Spatial3DMood.IDLE, 650L)
        assertTrue(partsA.isNotEmpty())
        // v5.2 P3.1：12 层机身 + 脚下深空全息光阵 + 六翼流光拖尾 = 14 层 draw call
        assertEquals(14, partsA.size)
        assertTrue(partsA.any { it.additive })
        assertTrue(partsA.any { it.emissive > 0f })
        assertTrue(partsA.any { it.alpha < 1f })
        assertFalse(partsA.any { it.mesh.indices.isEmpty() })

        var vertices = 0
        var triangles = 0
        for (part in partsA) {
            val pos = part.mesh.positions
            val idx = part.mesh.indices
            assertEquals(0, pos.size % 3)
            assertEquals(0, idx.size % 3)
            assertTrue(pos.isNotEmpty())
            assertTrue(idx.isNotEmpty())
            assertTrue(pos.all { it.isFinite() })
            val vCount = pos.size / 3
            assertTrue(idx.all { it in 0 until vCount })
            vertices += vCount
            triangles += idx.size / 3
        }
        assertTrue("顶点数异常偏少: $vertices", vertices > 2000)
        assertTrue("三角面预算超限: $triangles", triangles in 2000..250000)
        assertTrue(partsA.zip(partsB).any { (a, b) -> !a.mesh.positions.contentEquals(b.mesh.positions) })

        val started = System.nanoTime()
        repeat(20) { Spatial3DEngine.buildScene(Spatial3DMode.AVATAR, emptyList(), Spatial3DMood.THINKING, it * 50L) }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000L
        println("AVATAR_SCENE vertices=$vertices triangles=$triangles build20=${elapsedMs}ms")
        assertTrue("场景重建耗时过高: ${elapsedMs}ms", elapsedMs < 2500)
    }

    @Test
    fun `数字生命规则内核随机变异不崩溃且保持不变量`() = runBlocking {
        val rng = Random(20261226L)
        val alphabet = "打开搜索点击输入发消息提醒我查知识库\u0000\u200B💥ABCxyz0123，。！？：;,.!? \n```✅❌"
        val intents = listOf(
            "GREETING", "CHITCHAT", "SEARCH_KB", "LIST_KB", "UNKNOWN", "SWARM",
            "SCAN_LAN", "DEVICE_PROBE", "TOOL_RUN", "CLEAR_MEMORY", "SCHEDULE"
        )
        val types = listOf(
            "OPEN_APP", "TAP_TEXT", "INPUT_TEXT", "CHAT", "SWIPE", "SCRIPT", "WAIT",
            "NOTIFY", "HTTP", "SCROLL_FORWARD", "SCREENSHOT_CHECK", "UNKNOWN"
        )
        fun randomText(maxLen: Int): String = buildString {
            repeat(rng.nextInt(maxLen + 1)) { append(alphabet[rng.nextInt(alphabet.length)]) }
        }
        val loop = VerifiedActionLoop(maxAttempts = 2, retryDelayMs = 0, pause = {})
        val mirror = UnifiedScreenState.from(
            packageName = "com.android.settings",
            labels = listOf("WLAN", "蓝牙", "取消", "允许", "加载中"),
            clickableCount = 4,
            editableCount = 1,
            fingerprint = "fp-seed"
        )

        repeat(20_000) {
            val text = randomText(64)
            DigitalPersona.clarifyQuestion(text)
            DigitalPersona.style(text)
            DigitalPersona.greeting()
            ActionRecovery.classify(text, verified = rng.nextBoolean(), ok = rng.nextBoolean())

            val labels = List(rng.nextInt(7)) { randomText(20) }
            val obs = UnifiedScreenState.from(
                packageName = if (rng.nextBoolean()) "com.android.settings" else randomText(12),
                labels = labels,
                clickableCount = rng.nextInt(301),
                editableCount = rng.nextInt(31),
                fingerprint = randomText(10)
            )
            assertTrue(obs.summary.isNotBlank())
            assertTrue(obs.contains(""))
            assertEquals(obs.texts.size, obs.elementCount)

            val actions = List(rng.nextInt(6)) {
                ActionSpec(
                    type = types[rng.nextInt(types.size)],
                    target = randomText(12),
                    value = randomText(8),
                    expect = if (rng.nextBoolean()) randomText(6) else ""
                )
            }
            val plan = DigitalPlanner.plan(
                input = text,
                actions = actions,
                skillTitle = if (rng.nextInt(6) == 0) randomText(8) else null,
                hasScript = rng.nextInt(8) == 0,
                scriptRuntime = if (rng.nextBoolean()) "python" else null,
                hasSchedule = rng.nextInt(8) == 0,
                scheduleDaily = rng.nextBoolean(),
                intent = intents[rng.nextInt(intents.size)]
            )
            if (plan != null) {
                assertTrue(plan.title.isNotBlank())
                assertTrue(plan.steps.isNotEmpty())
                assertTrue(plan.steps.size <= 6)
                assertTrue(plan.progress in 0f..1f)
            }
            val controller = DigitalLifeController()
            if (plan != null) {
                controller.begin(plan)
                val outcome = controller.finishIfActive(rng.nextBoolean(), text.ifBlank { "结果" }, rng.nextBoolean())
                assertTrue(outcome != null)
                assertTrue(controller.task!!.status != TaskStatus.RUNNING)
                assertTrue(controller.task!!.progress in 0f..1f)
                // 已完成任务不允许被后续异步结果覆盖
                assertTrue(controller.finishIfActive(false, "late") == null)
            }
        }

        // 动作闭环随机变异：最多重试一次、成功/失败状态与建议一致
        repeat(3_000) {
            val text = randomText(32)
            val actions = List(rng.nextInt(5)) {
                ActionSpec(
                    type = types[rng.nextInt(types.size)],
                    target = randomText(10),
                    expect = if (rng.nextBoolean()) randomText(5) else ""
                )
            }
            var attempts = 0
            val outcome = loop.run(
                title = text.ifBlank { "任务" },
                actions = actions,
                observe = {
                    if (rng.nextBoolean()) mirror else null
                },
                execute = {
                    attempts++
                    ActionAttemptOutcome(
                        ok = rng.nextBoolean(),
                        detail = if (rng.nextBoolean()) text.ifBlank { "执行完成" } else "假成功：未找到目标",
                        verified = rng.nextBoolean()
                    )
                },
                allowRetry = rng.nextBoolean()
            )
            assertTrue(outcome.attempts in 1..2)
            assertEquals(attempts, outcome.attempts)
            if (outcome.ok) {
                assertEquals(RecoveryKind.NONE, outcome.advice.kind)
            } else {
                assertTrue(outcome.advice.kind != RecoveryKind.NONE)
            }
            assertTrue(outcome.detail.isNotBlank())
            assertTrue(outcome.report.isNotBlank())
        }
    }
}
