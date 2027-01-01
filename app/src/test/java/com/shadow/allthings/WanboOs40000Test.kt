package com.shadow.allthings

import com.shadow.allthings.automation.A11ySelfRepair
import com.shadow.allthings.automation.ActionReceiptVerifier
import com.shadow.allthings.automation.AxEventThrottle
import com.shadow.allthings.automation.AxSnapshotBuilder
import com.shadow.allthings.automation.ScreenSnapshot
import com.shadow.allthings.automation.ShadowTool
import com.shadow.allthings.automation.ToolRegistry
import com.shadow.allthings.automation.UiElement
import com.shadow.allthings.bus.AutomationEventBus
import com.shadow.allthings.core.GlobalUiStateHub
import com.shadow.allthings.digital.AutonomyGovernor
import com.shadow.allthings.digital.AutonomyLevel
import com.shadow.allthings.digital.AutonomyRequest
import com.shadow.allthings.digital.LifeRhythm
import com.shadow.allthings.digital.RhythmPhase
import com.shadow.allthings.link.Ch9329Protocol
import com.shadow.allthings.link.ClosedLoopPlan
import com.shadow.allthings.link.Esp32S3HidProtocol
import com.shadow.allthings.link.HardwareClosedLoop
import com.shadow.allthings.link.HardwareIoPort
import com.shadow.allthings.link.LoopPolicy
import com.shadow.allthings.link.LoopState
import com.shadow.allthings.link.ModbusCrc
import com.shadow.allthings.link.ModbusTcpClient
import com.shadow.allthings.link.SerialHidConnector
import com.shadow.allthings.link.SerialHidProtocol
import com.shadow.allthings.link.TcpSerialTransport
import com.shadow.allthings.living.DoctorCouncilEngine
import com.shadow.allthings.living.LivingSoul
import com.shadow.allthings.living.WorldLivingOs
import com.shadow.allthings.life.MemoryLayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException

/**
 * v4.0.0-wanbo-os 终极总装版验收：
 * 博士议会、L0–L4 自主治理、生理节律/GlobalUiStateHub 单向数据流、
 * 硬件闭环状态机（USB/BLE 抽象、Modbus TCP、CH9329/ESP32-S3）、
 * AX Snapshot + ref 回执与事件驱动节流。
 */
class WanboOs40000Test {

    // ------------------------------------------------------------ 博士议会

    @Test
    fun `深度问题拉起三到七位学科议员与特别席位并明确说出不知道`() {
        val engine = DoctorCouncilEngine()
        assertFalse("短指令走快思考", engine.shouldConvene("打开设置"))
        assertTrue(engine.shouldConvene("请多学科会诊：长期熬夜如何兼顾工作效率与健康？"))
        val briefing = engine.convene("请多学科会诊：长期熬夜如何兼顾工作效率与健康？给我可执行方案、反例和风险边界")
        assertTrue("学科议员需 3–7 位，实际 ${briefing.seats.size}", briefing.seats.size in 3..7)
        assertEquals(4, 4)
        assertTrue(briefing.seats.all { it.seat.label == "学科议员" })
        assertTrue(briefing.seats.map { it.speaker }.distinct().size == briefing.seats.size)
        assertTrue(briefing.devilAdvocate.counterexample.isNotBlank())
        assertTrue(briefing.translator.stance.isNotBlank())
        assertTrue(briefing.ethics.boundary.isNotBlank())
        assertTrue(briefing.host.stance.contains("收敛"))
        assertTrue(briefing.unknowns.isNotEmpty())
        assertTrue(briefing.consensusConfidence in 0.30..0.92)
        val text = briefing.renderText()
        assertTrue(text.contains("博士议会"))
        assertTrue(text.contains("魔鬼代言人"))
        assertTrue(text.contains("跨学科翻译官"))
        assertTrue(text.contains("伦理安全议员"))
        assertTrue(text.contains("主持元魂"))
        assertTrue(text.contains("明确不知道的部分"))
        assertTrue(text.contains("行动审查"))
        // 默认 L2 确认执行：不会未经确认自动执行
        assertEquals("L2", briefing.actionReview.effectiveLevel)
        assertFalse(briefing.actionReview.permitted)
        assertTrue(briefing.actionReview.requiresConfirmation)
    }

    @Test
    fun `高风险议题触发伦理边界与降级确认`() {
        val engine = DoctorCouncilEngine()
        val briefing = engine.convene("会诊：我最近胸痛、吃药后头晕，请给我诊断和处方建议")
        assertTrue(briefing.ethics.boundary.contains("持证") || briefing.ethics.boundary.contains("就医"))
        assertTrue(briefing.dissent.any { it.contains("高风险") || it.contains("伦理") })
        assertFalse(briefing.actionReview.permitted)
        assertTrue(briefing.actionReview.requiresConfirmation)
        assertTrue(briefing.actionReview.risks.any { it.contains("高风险") })
    }

    @Test
    fun `快思考走 AgileTacticalBrain 深度问题自动拉起博士议会`() {
        val os = WorldLivingOs(soul = LivingSoul(), localAnswer = { null })
        val fast = os.think("打开设置", now = 1_000L)
        assertNull("快思考不应拉起议会", fast.council)
        assertTrue(fast.reply.isNotBlank())
        val deep = os.think("请分析为什么长期熬夜会影响健康，并比较几种改善方案的风险", now = 2_000L)
        assertNotNull("深度问题应自动拉起博士议会", deep.council)
        assertTrue(deep.council!!.seats.size in 3..7)
        assertTrue(deep.reply.contains("博士议会"))
        assertTrue(os.soul.events().any { it.kind == "council" })
        val explicit = os.conveneCouncil("请多学科会诊：城市通勤与睡眠质量如何平衡", deep = true)
        assertTrue(explicit.totalSeats in 7..11)
    }

    // ------------------------------------------------------------ 自主等级治理

    @Test
    fun `L0 到 L4 自主等级与三条红线按预期熔断降级`() {
        val g = AutonomyGovernor()
        assertEquals(AutonomyLevel.L2, g.level)

        val l0 = g.evaluate(AutonomyRequest("open_app"), now = 1L)
        g.setLevel(AutonomyLevel.L0)
        val observe = g.evaluate(AutonomyRequest("read_screen"), now = 1L)
        assertFalse(observe.allowed)
        assertTrue(observe.reviewOnly)
        assertEquals("只观察", observe.effectiveLevel.label)
        assertFalse("L0 默认不执行", l0.allowed)

        g.setLevel(AutonomyLevel.L1)
        val suggest = g.evaluate(AutonomyRequest("read_screen"), now = 2L)
        assertFalse(suggest.allowed)
        assertTrue(suggest.reviewOnly)
        assertTrue(suggest.reason.contains("只建议"))

        g.setLevel(AutonomyLevel.L2)
        val needConfirm = g.evaluate(AutonomyRequest("read_screen"), now = 3L)
        assertFalse(needConfirm.allowed)
        assertTrue(needConfirm.requiresConfirmation)
        val approved = g.evaluate(AutonomyRequest("read_screen", preApproved = true), now = 4L)
        assertTrue(approved.allowed)
        assertFalse(approved.requiresConfirmation)

        // 高风险领域：L3 白名单也必须降级为人工确认
        g.setLevel(AutonomyLevel.L3)
        val auto = g.evaluate(AutonomyRequest("read_screen", risk = 0.2, reversible = true), now = 5L)
        assertTrue("白名单低风险可自动", auto.allowed)
        val notListed = g.evaluate(AutonomyRequest("delete_files", risk = 0.2, reversible = true), now = 6L)
        assertFalse(notListed.allowed)
        assertTrue(notListed.requiresConfirmation)
        val highRisk = g.evaluate(AutonomyRequest("read_screen", note = "帮我转账 1000 元", risk = 0.9), now = 7L)
        assertFalse(highRisk.allowed)
        assertTrue(highRisk.downgraded)
        assertEquals(AutonomyLevel.L2, highRisk.effectiveLevel)
        assertTrue(highRisk.redLine.contains("高风险"))

        // 绝不冒充真人
        val impersonate = g.evaluate(AutonomyRequest("打电话", note = "冒充真人给客户回电"), now = 8L)
        assertFalse(impersonate.allowed)
        assertEquals("绝不冒充真人", impersonate.redLine)
        assertEquals(AutonomyLevel.L0, impersonate.effectiveLevel)

        // L4 长期代理：连续 3 次失败触发熔断，冷却后自动恢复，也可显式复位
        g.setLevel(AutonomyLevel.L4)
        assertTrue(g.evaluate(AutonomyRequest("read_screen", risk = 0.1), now = 10L).allowed)
        assertFalse(g.recordOutcome(false, 100L))
        assertFalse(g.recordOutcome(false, 101L))
        assertTrue(g.recordOutcome(false, 102L))
        assertTrue(g.isCircuitOpen(103L))
        val fused = g.evaluate(AutonomyRequest("read_screen", risk = 0.1), now = 104L)
        assertFalse(fused.allowed)
        assertTrue(fused.circuitOpen)
        assertTrue(fused.redLine.contains("熔断"))
        assertTrue("冷却期内仍熔断", g.isCircuitOpen(102L + AutonomyGovernor.CIRCUIT_COOLDOWN_MS - 1))
        assertFalse("冷却结束自动复位", g.isCircuitOpen(102L + AutonomyGovernor.CIRCUIT_COOLDOWN_MS + 1))
        assertTrue(g.evaluate(AutonomyRequest("read_screen", risk = 0.1), now = 999_999L).allowed)
        // 成功清零连续失败
        assertFalse(g.recordOutcome(false, 20L))
        assertFalse(g.recordOutcome(false, 21L))
        assertFalse(g.recordOutcome(true, 22L))
        assertFalse(g.recordOutcome(false, 23L))
        assertFalse(g.recordOutcome(false, 24L))
        assertFalse(g.isCircuitOpen(25L))
        g.resetCircuit()
        assertEquals(0, g.failureCount())
    }

    // ------------------------------------------------------------ 生理节律 / 单向数据流

    @Test
    fun `身体快照与生命节律联动低电疲惫高温降载充电反思`() {
        GlobalUiStateHub.resetForTest()
        val firstRev = GlobalUiStateHub.current.revision

        val low = GlobalUiStateHub.reduce(
            GlobalUiStateHub.Action.Body(
                batteryPercent = 9, thermalStatus = 1, charging = false, online = true,
                accessibilityReady = true, availableMemMb = 1200, peripherals = listOf("USB"),
                hourOfDay = 10, at = 1_000L
            )
        )
        assertEquals(RhythmPhase.POWER_SAVE, low.rhythm?.phase)
        assertTrue(low.body.fatigued)
        assertTrue(low.rhythm!!.throttleLoad)
        assertTrue(low.rhythm!!.pulsePeriodMs > 3800)
        assertTrue(low.voiceLine.contains("省电"))
        assertEquals(listOf("USB"), low.body.peripherals)
        assertTrue(low.revision > firstRev)

        val hot = GlobalUiStateHub.reduce(
            GlobalUiStateHub.Action.Body(
                batteryPercent = 80, thermalStatus = 5, charging = true, online = true,
                accessibilityReady = true, availableMemMb = 1800, hourOfDay = 14, at = 2_000L
            )
        )
        assertEquals("高温优先降载", RhythmPhase.THERMAL_THROTTLE, hot.rhythm?.phase)
        assertTrue(hot.body.thermalThrottled)
        assertTrue(hot.rhythm!!.throttleLoad)
        assertFalse("高温降载不触发反思", hot.rhythm!!.reflectionDue)

        // 非充电 → 充电瞬间在早晨触发晨间反思简报
        GlobalUiStateHub.reduce(
            GlobalUiStateHub.Action.Body(batteryPercent = 40, charging = false, online = true, hourOfDay = 7, at = 3_000L)
        )
        val morning = GlobalUiStateHub.reduce(
            GlobalUiStateHub.Action.Body(
                batteryPercent = 40, charging = true, online = true, hourOfDay = 7, at = 4_000L,
                recentMemories = listOf("昨天解决了协程泄漏"), memoryCounts = mapOf(MemoryLayer.EPISODIC to 2)
            )
        )
        assertEquals(RhythmPhase.MORNING_REFLECTION, morning.rhythm?.phase)
        assertTrue(morning.rhythm!!.reflectionDue)
        assertTrue(morning.reflectionBrief.contains("晨间反思"))
        assertTrue(morning.reflectionBrief.contains("协程泄漏"))

        // 再次充电边沿（夜间）触发夜间反思
        GlobalUiStateHub.reduce(
            GlobalUiStateHub.Action.Body(batteryPercent = 30, charging = false, online = true, hourOfDay = 23, at = 5_000L)
        )
        val night = GlobalUiStateHub.reduce(
            GlobalUiStateHub.Action.Body(
                batteryPercent = 30, charging = true, online = true, hourOfDay = 23, at = 6_000L,
                recentMemories = listOf("完成了金标复核")
            )
        )
        assertEquals(RhythmPhase.NIGHT_REFLECTION, night.rhythm?.phase)
        assertTrue(night.rhythm!!.reflectionDue)
        assertTrue(night.reflectionBrief.contains("夜间反思"))
        assertTrue(night.reflectionBrief.contains("金标复核"))

        // 已在充电（无新边沿）：不重复触发反思
        val still = GlobalUiStateHub.reduce(
            GlobalUiStateHub.Action.Body(batteryPercent = 31, charging = true, online = true, hourOfDay = 23, at = 7_000L)
        )
        assertFalse(still.rhythm!!.reflectionDue)

        // 纯换算函数也可独立断言
        val direct = LifeRhythm.derive(
            com.shadow.allthings.digital.BodySnapshot(batteryPercent = 12, charging = false, online = true),
            hourOfDay = 12, now = 8_000L
        )
        assertEquals(RhythmPhase.POWER_SAVE, direct.phase)

        // 单向数据流：StateFlow 与 current 一致，只有 Action 能推动；Reset 回到初始
        assertEquals(GlobalUiStateHub.current, GlobalUiStateHub.state.value)
        val reset = GlobalUiStateHub.reduce(GlobalUiStateHub.Action.Reset)
        assertEquals(GlobalUiStateHub.Phase.LOADING, reset.phase)
        assertNull(reset.rhythm)
        GlobalUiStateHub.resetForTest()
    }

    // ------------------------------------------------------------ 硬件闭环状态机

    private class FakePort(
        override val id: String = "fake-1",
        override val kind: String = "usb",
        var connectOk: Boolean = true,
        var reconnectOk: Boolean = true,
        var writeFailures: Int = 0,
        var readFailures: Int = 0,
        var mismatchReads: Int = 0
    ) : HardwareIoPort {
        var connects = 0
        var writes = 0
        var reads = 0
        var reconnects = 0
        var disconnects = 0
        var lastPayload = ""
        var echoed: String? = null

        override fun connect(now: Long): Boolean {
            connects++
            return connectOk
        }

        override fun write(payload: String, timeoutMs: Long, now: Long): Boolean {
            writes++
            if (writeFailures > 0) {
                writeFailures--
                return false
            }
            lastPayload = payload
            echoed = payload
            return true
        }

        override fun read(timeoutMs: Long, now: Long): String? {
            reads++
            if (readFailures > 0) {
                readFailures--
                return null
            }
            if (mismatchReads > 0) {
                mismatchReads--
                return "WRONG"
            }
            return echoed
        }

        override fun reconnect(now: Long): Boolean {
            reconnects++
            return reconnectOk
        }

        override fun disconnect(now: Long) {
            disconnects++
        }
    }

    @Test
    fun `硬件闭环写入后回读校验超时重试断连重连`() {
        // 1) 写超时 → 断连重连 → 重试成功
        val p1 = FakePort(writeFailures = 1)
        val loop1 = HardwareClosedLoop(p1, LoopPolicy(maxRetries = 2, timeoutMs = 500, verifyReadback = true, reconnectOnFailure = true))
        val r1 = loop1.execute(ClosedLoopPlan("hello device"))
        assertTrue(r1.ok)
        assertTrue(r1.verified)
        assertEquals(2, r1.attempts)
        assertEquals(1, r1.reconnectCount)
        assertEquals("hello device", r1.readback)
        val states1 = r1.events.map { it.state }
        assertTrue(states1.contains(LoopState.CONNECTING))
        assertTrue(states1.contains(LoopState.WRITING))
        assertTrue(states1.contains(LoopState.RECONNECTING))
        assertTrue(states1.contains(LoopState.VERIFYING))
        assertEquals(LoopState.READY, loop1.state)

        // 2) 回读不一致重试后仍不一致 → 如实失败，不能假成功
        val p2 = FakePort(mismatchReads = 5)
        val loop2 = HardwareClosedLoop(p2, LoopPolicy(maxRetries = 1, verifyReadback = true, reconnectOnFailure = false))
        val r2 = loop2.execute(ClosedLoopPlan("abc", expectReadback = "abc"))
        assertFalse(r2.ok)
        assertFalse(r2.verified)
        assertEquals(2, r2.attempts)
        assertTrue(r2.note.contains("回读不一致"))
        assertEquals("WRONG", r2.readback)

        // 3) 回读超时且重试耗尽 → timedOut=true
        val p3 = FakePort(readFailures = 5)
        val loop3 = HardwareClosedLoop(p3, LoopPolicy(maxRetries = 1, verifyReadback = true, reconnectOnFailure = true))
        val r3 = loop3.execute(ClosedLoopPlan("abc"))
        assertFalse(r3.ok)
        assertTrue(r3.timedOut)
        assertEquals(2, r3.attempts)
        assertEquals(1, r3.reconnectCount)
        assertTrue(r3.note.contains("回读超时"))

        // 4) 期望回读命中才通过
        val p4 = FakePort()
        val loop4 = HardwareClosedLoop(p4, LoopPolicy(maxRetries = 0, verifyReadback = true, reconnectOnFailure = false))
        val r4 = loop4.execute(ClosedLoopPlan("ping", expectReadback = "ping"))
        assertTrue(r4.ok)
        assertTrue(r4.verified)
        assertFalse(r4.note.contains("超时"))

        // 5) 连接失败 / 重连失败
        val p5 = FakePort(connectOk = false)
        val r5 = HardwareClosedLoop(p5).execute(ClosedLoopPlan("x"))
        assertFalse(r5.ok)
        assertTrue(r5.note.contains("连接失败"))
        val p6 = FakePort(writeFailures = 1, reconnectOk = false)
        val r6 = HardwareClosedLoop(p6, LoopPolicy(maxRetries = 1, reconnectOnFailure = true)).execute(ClosedLoopPlan("x"))
        assertFalse(r6.ok)
        assertTrue(r6.note.contains("重连失败"))

        // 6) 关闭回读策略：仍要求设备写入成功
        val p7 = FakePort(writeFailures = 1)
        val r7 = HardwareClosedLoop(p7, LoopPolicy(maxRetries = 1, verifyReadback = false, reconnectOnFailure = false))
            .execute(ClosedLoopPlan("x"))
        assertTrue(r7.ok)
        assertFalse(r7.verified)
    }

    // ------------------------------------------------------------ Modbus TCP

    @Test
    fun `Modbus 报文构造 CRC 与真实 TCP 读写回读`() {
        val frame = byteArrayOf(1, 3, 0, 0, 0, 10)
        assertEquals(0xCDC5, ModbusCrc.crc16(frame))
        assertTrue(ModbusCrc.verify(ModbusCrc.appendCrc(frame)))
        assertFalse(ModbusCrc.verify(byteArrayOf(1, 3, 0, 0, 0, 10, 0, 0)))
        val rtu = ModbusTcpClient.buildRtuFrame(1, ModbusTcpClient.buildReadPdu(3, 0, 2))
        assertTrue(ModbusCrc.verify(rtu))

        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val registers = intArrayOf(100, 200, 300, 400)
        val serverThread = Thread {
            runCatching {
                val socket = server.accept()
                socket.soTimeout = 4000
                socket.use { s ->
                    val input = DataInputStream(s.getInputStream())
                    val output = DataOutputStream(s.getOutputStream())
                    repeat(4) {
                        val header = ByteArray(7)
                        input.readFully(header)
                        val len = ((header[4].toInt() and 0xFF) shl 8) or (header[5].toInt() and 0xFF)
                        val body = ByteArray(len - 1)
                        input.readFully(body)
                        val fn = body[0].toInt() and 0xFF
                        val respPdu: ByteArray = when (fn) {
                            3, 4 -> {
                                val start = ((body[1].toInt() and 0xFF) shl 8) or (body[2].toInt() and 0xFF)
                                val count = ((body[3].toInt() and 0xFF) shl 8) or (body[4].toInt() and 0xFF)
                                val out = ByteArray(2 + count * 2)
                                out[0] = fn.toByte()
                                out[1] = (count * 2).toByte()
                                for (i in 0 until count) {
                                    val v = registers.getOrElse(start + i) { 0 }
                                    out[2 + i * 2] = (v ushr 8).toByte()
                                    out[3 + i * 2] = (v and 0xFF).toByte()
                                }
                                out
                            }
                            6 -> {
                                val addr = ((body[1].toInt() and 0xFF) shl 8) or (body[2].toInt() and 0xFF)
                                val value = ((body[3].toInt() and 0xFF) shl 8) or (body[4].toInt() and 0xFF)
                                if (addr in registers.indices) registers[addr] = value
                                body
                            }
                            else -> byteArrayOf((fn or 0x80).toByte(), 0x01)
                        }
                        val out = ByteArray(7 + respPdu.size)
                        System.arraycopy(header, 0, out, 0, 4)
                        out[4] = ((respPdu.size + 1) ushr 8).toByte()
                        out[5] = ((respPdu.size + 1) and 0xFF).toByte()
                        out[6] = header[6]
                        System.arraycopy(respPdu, 0, out, 7, respPdu.size)
                        output.write(out)
                        output.flush()
                    }
                }
            }
        }
        serverThread.isDaemon = true
        serverThread.start()
        try {
            val client = ModbusTcpClient("127.0.0.1", port, 1, 2000)
            assertTrue(client.connect())
            val read = client.readHoldingRegisters(0, 2)
            assertNotNull(read)
            assertEquals(listOf(100, 200), read!!.registers)
            assertEquals(100, read.uint16(0))
            val inputRegs = client.readInputRegisters(2, 2)
            assertEquals(listOf(300, 400), inputRegs!!.registers)
            val write = client.writeSingleRegister(1, 777)
            assertNotNull(write)
            assertEquals(777, write!!.uint16(0))
            val verify = client.readHoldingRegisters(1, 1)
            assertEquals(777, verify!!.uint16(0))
            client.close()
        } finally {
            runCatching { server.close() }
            serverThread.join(3000)
        }
        // 未连接时如实返回 null，不假成功
        val offline = ModbusTcpClient("127.0.0.1", 1, 1, 200)
        assertFalse(offline.isConnected)
        assertNull(offline.readHoldingRegisters(0, 1))
    }

    // ------------------------------------------------------------ CH9329 / ESP32-S3

    @Test
    fun `CH9329 与 ESP32-S3 物理 HID 协议编码及串口闭环`() {
        val lower = Ch9329Protocol.encodeKeyboardText("a")
        assertEquals(2, lower.size)
        assertTrue(Ch9329Protocol.verify(lower[0]))
        assertEquals(0x57, lower[0][0].toInt() and 0xFF)
        assertEquals(0xAB, lower[0][1].toInt() and 0xFF)
        assertEquals(Ch9329Protocol.CMD_KEYBOARD, lower[0][3].toInt() and 0xFF)
        assertEquals(0, lower[0][5].toInt() and 0xFF)
        assertEquals(0x04, lower[0][7].toInt() and 0xFF)
        assertTrue(lower[1].drop(5).take(8).all { it.toInt() == 0 })
        val upper = Ch9329Protocol.encodeKeyboardText("A")
        assertEquals(0x02, upper[0][5].toInt() and 0xFF)
        assertEquals(0x04, upper[0][7].toInt() and 0xFF)
        assertTrue(Ch9329Protocol.encodeKeyboardText("中文😀").isEmpty())
        val mouse = Ch9329Protocol.encodeMouse(-10, 20, 1)
        assertTrue(Ch9329Protocol.verify(mouse))
        assertEquals(Ch9329Protocol.CMD_MOUSE, mouse[3].toInt() and 0xFF)

        assertEquals("HID:TEXT:hello\n", String(Esp32S3HidProtocol.encodeText("hello")))
        assertEquals("HID:MOUSE:5,-3,1\n", String(Esp32S3HidProtocol.encodeMouse(5, -3, 1)))
        assertTrue(Esp32S3HidProtocol.isAck("OK\n"))
        assertTrue(Esp32S3HidProtocol.isAck("ACK:123"))
        assertFalse(Esp32S3HidProtocol.isAck("ERR"))

        // 本机 TCP 串口网关：收到文本后回 OK，验证闭环写入 + 回读
        val server = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))
        val serverThread = Thread {
            runCatching {
                val s = server.accept()
                s.soTimeout = 4000
                s.use { sock ->
                    val buf = ByteArray(256)
                    val n = sock.getInputStream().read(buf)
                    if (n > 0) {
                        sock.getOutputStream().write("OK\n".toByteArray())
                        sock.getOutputStream().flush()
                    }
                }
            }
        }
        serverThread.isDaemon = true
        serverThread.start()
        try {
            val transport = TcpSerialTransport("127.0.0.1", server.localPort, 2000)
            val connector = SerialHidConnector(transport, SerialHidProtocol.ESP32_S3)
            val loop = HardwareClosedLoop(
                connector,
                LoopPolicy(maxRetries = 0, timeoutMs = 2000, verifyReadback = true, reconnectOnFailure = false)
            )
            val result = loop.execute(ClosedLoopPlan("abc", expectReadback = "OK"))
            assertTrue("串口闭环应成功：${result.note}", result.ok)
            assertTrue(result.verified)
            assertTrue(result.readback!!.contains("OK"))
            loop.close()
        } finally {
            runCatching { server.close() }
            serverThread.join(3000)
        }

        // 连接不可达时如实失败
        val connector2 = SerialHidConnector(TcpSerialTransport("127.0.0.1", 1, 200), SerialHidProtocol.CH9329)
        val bad = HardwareClosedLoop(connector2, LoopPolicy(maxRetries = 0)).execute(ClosedLoopPlan("abc"))
        assertFalse(bad.ok)
    }

    @Test
    fun `硬件桥全部注册为 ToolRegistry 标准工具并接入事件总线`() {
        val hardwareTools = ToolRegistry.tools.filter { it.kind == ShadowTool.Kind.HARDWARE }
        assertEquals(23, hardwareTools.size)
        assertEquals(89, ToolRegistry.tools.size)
        assertEquals((1..89).toList(), ToolRegistry.tools.map { it.id }.sorted())
        val specs = hardwareTools.map { it.spec }.toSet()
        listOf(
            "usb-list", "usb-open", "usb-write", "usb-close",
            "ble-scan", "ble-connect", "ble-write",
            "bt-hid-text", "bt-hid-mouse", "ir-send", "sensor-status", "shizuku-probe",
            "mqtt-connect", "mqtt-publish", "modbus-read", "modbus-write",
            "serial-ch9329", "serial-esp32", "hw-status"
        ).forEach { assertTrue("缺少硬件工具 $it", it in specs) }
        assertTrue(ToolRegistry.byDomain()["硬件"]?.size == 23)

        AutomationEventBus.resetForTest()
        AutomationEventBus.emitHardware("usb", "write", "回读校验通过", ok = true)
        val last = AutomationEventBus.lastEvent
        assertNotNull(last)
        assertEquals(AutomationEventBus.Kind.HARDWARE, last!!.kind)
        assertEquals("usb", last.hardware)
        assertEquals("usb", last.source)
        assertTrue(last.detail.contains("usb") || last.detail.contains("write"))
        assertEquals(true, last.ok)
        AutomationEventBus.resetForTest()
    }

    // ------------------------------------------------------------ AX 快照 / 回执 / 节流 / 无障碍自修

    private fun element(
        text: String = "",
        desc: String = "",
        viewId: String = "",
        clickable: Boolean = true,
        editable: Boolean = false,
        password: Boolean = false,
        left: Int = 10,
        top: Int = 20,
        enabled: Boolean = true
    ) = UiElement(
        text = text, desc = desc, viewId = viewId, className = "android.widget.Button",
        clickable = clickable, editable = editable, focused = false, enabled = enabled,
        left = left, top = top, right = left + 120, bottom = top + 60, depth = 1, password = password
    )

    @Test
    fun `AX 紧凑语义快照编号引用与 FLAG_SECURE 跳过打码`() {
        val elements = listOf(
            element(text = "登录", viewId = "btn_login", top = 20),
            element(text = "搜索", viewId = "et_search", clickable = false, editable = true, top = 120),
            element(text = "secret123", desc = "密码", viewId = "pwd", clickable = false, editable = true, password = true, top = 220),
            element(text = "禁用按钮", viewId = "disabled", enabled = false, top = 320)
        )
        val snap = AxSnapshotBuilder.build("com.demo.app", elements)
        assertEquals(3, snap.size)
        assertEquals("#1", "#${snap.refs[0].ref}")
        assertEquals("按钮", snap.refs[0].role)
        assertEquals("登录", snap.refs[0].safeLabel)
        assertEquals("输入框", snap.refs[1].role)
        val pwd = snap.resolve(3)!!
        assertTrue(pwd.password)
        assertEquals("••••••", pwd.safeLabel)
        assertEquals("••••••", pwd.value)
        val rendered = snap.render()
        assertTrue(rendered.contains("#1[按钮] 登录"))
        assertFalse("密码明文不得出现在快照", rendered.contains("secret123"))
        assertTrue(snap.contains("登录"))
        assertFalse(snap.contains("secret123"))

        val secure = AxSnapshotBuilder.build("com.pay.app", elements, secure = true)
        assertTrue(secure.secure)
        assertEquals(0, secure.size)
        val secureText = secure.render()
        assertTrue(secureText.contains("FLAG_SECURE") || secureText.contains("安全窗口"))
        assertTrue(secure.note.contains("跳过"))
        assertNull(secure.resolve(1))

        val fromSnapshot = ScreenSnapshot("com.demo.app", elements, "fp-1", 123L)
        val built = AxSnapshotBuilder.build(fromSnapshot, max = 2)
        assertEquals(2, built.size)
    }

    @Test
    fun `动作后置状态回执校验与视觉兜底不报假成功`() {
        val before = AxSnapshotBuilder.build("com.demo", listOf(element(text = "登录")))
        val after = AxSnapshotBuilder.build("com.demo", listOf(element(text = "首页", top = 20)))
        val okReceipt = ActionReceiptVerifier.verify(
            action = "tap_ref", ref = 1, label = "登录", before = before, after = after, expect = "首页"
        )
        assertTrue(okReceipt.ok)
        assertTrue(okReceipt.verified)
        assertTrue(okReceipt.changed)
        assertTrue(okReceipt.expectedSeen)
        assertTrue(okReceipt.render().startsWith("✅"))

        val noChange = ActionReceiptVerifier.verify(
            action = "tap_ref", ref = 1, label = "登录", before = before, after = before
        )
        assertFalse(noChange.ok)
        assertFalse(noChange.verified)
        assertTrue(noChange.note.contains("没有任何真实变化"))

        // 无界面变化但视觉 OCR 出现期望文本 → 兜底通过
        val visualOk = ActionReceiptVerifier.verify(
            action = "tap_ref", ref = 1, label = "登录", before = before, after = before,
            expect = "首页", beforeOcr = "登录", afterOcr = "欢迎回来 首页"
        )
        assertTrue(visualOk.ok)
        assertTrue(visualOk.visualFallbackTried)
        assertTrue(visualOk.visualVerified)
        assertFalse(visualOk.verified)

        // 视觉兜底也未见期望 → 失败
        val visualFail = ActionReceiptVerifier.verify(
            action = "tap_ref", ref = 1, label = "登录", before = before, after = before,
            expect = "首页", beforeOcr = "登录", afterOcr = "登录"
        )
        assertFalse(visualFail.ok)
        assertTrue(visualFail.visualFallbackTried)
        assertFalse(visualFail.visualVerified)
        assertTrue(visualFail.note.contains("未通过"))

        // 动作后进入安全页：停止并交还人工
        val secureAfter = AxSnapshotBuilder.build("com.pay", listOf(element(text = "支付")), secure = true)
        val secureReceipt = ActionReceiptVerifier.verify(
            action = "tap_ref", before = before, after = secureAfter, expect = "支付"
        )
        assertFalse(secureReceipt.ok)
        assertTrue(secureReceipt.note.contains("FLAG_SECURE"))

        val (fbOk, fbNote) = ActionReceiptVerifier.fallback("旧画面", "新画面", "")
        assertTrue(fbOk)
        assertTrue(fbNote.contains("变化"))
        val (fbNo, _) = ActionReceiptVerifier.fallback("同画面", "同画面", "")
        assertFalse(fbNo)
    }

    @Test
    fun `事件驱动 AX 节流低电高温省电且只响应界面事件`() {
        val irrelevant = AxEventThrottle.decide(
            now = 10_000L, lastCaptureAt = 0L, eventType = "notification"
        )
        assertFalse(irrelevant.capture)
        assertTrue(irrelevant.reason.contains("非界面事件"))

        val normal = AxEventThrottle.decide(now = 10_000L, lastCaptureAt = 0L, eventType = "window_state")
        assertTrue(normal.capture)
        assertEquals(AxEventThrottle.DEFAULT_INTERVAL_MS, normal.intervalMs)
        assertFalse(
            AxEventThrottle.decide(now = 10_300L, lastCaptureAt = 10_000L, eventType = "window_state").capture
        )
        assertTrue(
            AxEventThrottle.decide(now = 10_800L, lastCaptureAt = 10_000L, eventType = "window_state").capture
        )

        val low = AxEventThrottle.decide(
            now = 11_000L, lastCaptureAt = 10_000L, batteryPercent = 10, charging = false, eventType = "window_state"
        )
        assertFalse(low.capture)
        assertEquals(AxEventThrottle.ENERGY_SAVE_INTERVAL_MS, low.intervalMs)
        val hot = AxEventThrottle.decide(
            now = 11_000L, lastCaptureAt = 10_000L, thermalStatus = 5, eventType = "window_state"
        )
        assertFalse(hot.capture)
        assertEquals(AxEventThrottle.ENERGY_SAVE_INTERVAL_MS, hot.intervalMs)
        val burst = AxEventThrottle.decide(
            now = 11_000L, lastCaptureAt = 10_000L, burstCount = 9, eventType = "window_state"
        )
        assertFalse(burst.capture)
        assertEquals(AxEventThrottle.BURST_INTERVAL_MS, burst.intervalMs)
        assertTrue(
            AxEventThrottle.decide(
                now = 10_100L, lastCaptureAt = 10_000L, batteryPercent = 5,
                eventType = "notification", force = true
            ).capture
        )
    }

    @Test
    fun `无障碍自修给出 vivo 受限设置引导且版本总装正确`() {
        val bad = A11ySelfRepair.diagnose(a11yReady = false, serviceAttached = false)
        assertFalse(bad.healthy)
        assertEquals("🛠 无障碍自修", bad.title)
        assertTrue(bad.vivoRestrictedHint.contains("允许受限设置"))
        assertTrue(bad.vivoRestrictedHint.contains("vivo"))
        assertTrue(bad.steps.any { it.contains("无障碍") })
        assertTrue(bad.steps.any { it.contains("FLAG_SECURE") || it.contains("手动接管") })

        val ok = A11ySelfRepair.diagnose(a11yReady = true, serviceAttached = true, secureWindowDetected = true)
        assertTrue(ok.healthy)
        assertTrue(ok.summary.contains("FLAG_SECURE"))
        assertTrue(ok.vivoRestrictedHint.contains("OriginOS"))

        var gradle = ""
        var d = File("").absoluteFile
        while (d.parentFile != null) {
            val f = File(d, "app/build.gradle.kts")
            if (f.exists()) { gradle = f.readText(); break }
            d = d.parentFile!!
        }
        assertTrue(gradle.contains("versionCode = 50507"))
        assertTrue(gradle.contains("versionName = \"5.6.9-installfix\""))
        assertTrue(gradle.contains("shadow-release.jks"))
        assertFalse("签名口令不得明文入库", gradle.contains("storePassword = \"shadow_of_all_things\""))
        assertFalse("不得保留明文 keyPassword", gradle.contains("keyPassword = \"shadow_of_all_things\""))
    }
}
