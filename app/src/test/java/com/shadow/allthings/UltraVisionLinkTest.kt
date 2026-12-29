package com.shadow.allthings

import com.shadow.allthings.link.BluetoothHidController
import com.shadow.allthings.link.LanQuickShare
import com.shadow.allthings.link.ShareDevice
import com.shadow.allthings.link.SensorWhisper
import com.shadow.allthings.vision.BezierGesture
import com.shadow.allthings.vision.IconGeometryFingerprint
import com.shadow.allthings.vision.IconFingerprint
import com.shadow.allthings.vision.OpticalFlowTracker
import com.shadow.allthings.vision.Roi
import com.shadow.allthings.vision.RoiTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UltraVisionLinkTest {

    // ---------------- IconGeometryFingerprint 200 种 ----------------
    @Test fun `图标几何指纹库精确200种且id唯一`() {
        assertEquals(200, IconGeometryFingerprint.LIBRARY_SIZE)
        assertEquals(200, IconGeometryFingerprint.library.size)
        assertEquals(200, IconGeometryFingerprint.library.map { it.id }.toSet().size)
    }
    @Test fun `方形图标提取长宽比对称与中心填充`() {
        val grid = Array(16) { y -> IntArray(16) { x -> if (x in 3..12 && y in 3..12) 1 else 0 } }
        val fp = IconGeometryFingerprint.extract(grid)
        assertEquals(1f, fp.aspect, 0.2f)
        assertTrue(fp.symmetry >= 3)
        assertTrue(fp.centerFill > 50f)
        assertEquals(0, fp.holes)
    }
    @Test fun `空心环图标识别空洞`() {
        val grid = Array(9) { y -> IntArray(9) { x ->
            if (x == 0 || x == 8 || y == 0 || y == 8) 1 else 0
        } }
        val fp = IconGeometryFingerprint.extract(grid)
        assertEquals(1, fp.holes)
        assertTrue(fp.edgeDensity >= 0f)
    }
    @Test fun `空白网格返回空指纹不崩溃`() {
        val fp = IconGeometryFingerprint.extract(Array(8) { IntArray(8) { 0 } })
        assertEquals(0, fp.corners)
        assertEquals(0f, fp.edgeDensity, 0.0001f)
        val empty = IconGeometryFingerprint.extract(emptyArray())
        assertEquals("空白", empty.name)
    }
    @Test fun `图标匹配自身距离为0且返回topK`() {
        val fp = IconGeometryFingerprint.library[42]
        assertEquals(0f, IconGeometryFingerprint.distance(fp, fp), 0.0001f)
        val top = IconGeometryFingerprint.match(fp, 5)
        assertEquals(5, top.size)
        assertEquals(fp.id, top.first().first.id)
        assertEquals(0f, top.first().second, 0.0001f)
    }
    @Test fun `图标距离对称且非负`() {
        val a = IconGeometryFingerprint.library[1]
        val b = IconGeometryFingerprint.library[99]
        assertEquals(IconGeometryFingerprint.distance(a, b), IconGeometryFingerprint.distance(b, a), 0.0001f)
        assertTrue(IconGeometryFingerprint.distance(a, b) >= 0f)
    }

    // ---------------- OpticalFlowTracker ----------------
    @Test fun `跨帧光流估计位移矢量`() {
        val w = 24; val h = 24
        val prev = IntArray(w * h) { i -> if (i % w in 8..15 && i / w in 8..15) 255 else 0 }
        val curr = IntArray(w * h) { i ->
            val x = i % w - 2; val y = i / w - 1
            if (x in 8..15 && y in 8..15) 255 else 0
        }
        val mv = OpticalFlowTracker.estimate(prev, curr, w, h, 8, 4)
        assertEquals(2, mv.dx)
        assertEquals(1, mv.dy)
        assertTrue(mv.confidence > 0.5f)
    }
    @Test fun `静止画面运动矢量为0`() {
        val frame = IntArray(16 * 16) { i -> if (i % 16 in 4..10 && i / 16 in 4..10) 200 else 20 }
        val mv = OpticalFlowTracker.estimate(frame, frame.copyOf(), 16, 16, 8, 3)
        assertEquals(0, mv.dx)
        assertEquals(0, mv.dy)
        assertEquals(1f, mv.confidence, 0.01f)
    }
    @Test fun `运动预判按帧数外推`() {
        val mv = com.shadow.allthings.vision.MotionVector(3, -2, 0.9f)
        assertEquals(10 to 0, OpticalFlowTracker.predict(4, 4, mv, 2))
        assertEquals(4 to 4, OpticalFlowTracker.predict(4, 4, mv, 0))
    }
    @Test fun `非法帧尺寸返回零向量`() {
        val mv = OpticalFlowTracker.estimate(IntArray(0), IntArray(0), 0, 0)
        assertEquals(0, mv.dx)
        assertEquals(0f, mv.confidence, 0.0001f)
        val gray = OpticalFlowTracker.toGray(intArrayOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt(), 0xFF0000FF.toInt()))
        assertTrue(gray[0] > gray[2])
    }

    // ---------------- RoiTracker ----------------
    @Test fun `ROI追踪锁定红色目标中心`() {
        val w = 20; val h = 20
        val frame = IntArray(w * h) { i ->
            if (i % w in 10..13 && i / w in 10..13) 0xFFFF0000.toInt() else 0xFF000000.toInt()
        }
        val tracker = RoiTracker()
        val roi = Roi(5, 5, 12, 12, "target")
        val located = tracker.locate(frame, w, h, roi) { p -> (p shr 16 and 0xFF) > 200 }
        assertNotNull(located)
        assertTrue(located!!.centerX in 10..13)
        assertTrue(located.centerY in 10..13)
    }
    @Test fun `ROI未找到目标返回null且track保留原框`() {
        val w = 12; val h = 12
        val frame = IntArray(w * h) { 0xFF000000.toInt() }
        val tracker = RoiTracker()
        val roi = Roi(2, 2, 6, 6, "x")
        assertNull(tracker.locate(frame, w, h, roi) { p -> (p shr 16 and 0xFF) > 200 })
        assertEquals(roi, tracker.track(frame, w, h, roi) { p -> (p shr 16 and 0xFF) > 200 })
    }
    @Test fun `ROI裁剪越界区域`() {
        val r = Roi(-5, -5, 20, 20, "x").clip(10, 10)
        assertNotNull(r)
        assertEquals(0, r!!.x)
        assertEquals(0, r.y)
        assertTrue(r.right <= 10 && r.bottom <= 10)
        assertNull(Roi(100, 100, 5, 5).clip(10, 10))
    }
    @Test fun `ROI到屏幕中心距离计算`() {
        val tracker = RoiTracker()
        assertEquals(0.0, tracker.distanceToCenter(20, 20, Roi(5, 5, 10, 10)), 0.001)
        assertTrue(tracker.distanceToCenter(20, 20, Roi(0, 0, 2, 2)) > 5)
    }

    // ---------------- BezierGesture ----------------
    @Test fun `贝塞尔轨迹首尾重合且点数为步数加一`() {
        val pts = BezierGesture.swipe(100f, 200f, 800f, 1200f, 24, 7L)
        assertEquals(25, pts.size)
        assertEquals(0f, pts.first().t, 0.0001f)
        assertEquals(1f, pts.last().t, 0.0001f)
        assertTrue(pts.first().x in 90f..110f)
        assertTrue(pts.last().x in 790f..810f)
    }
    @Test fun `贝塞尔同一随机种子可复现`() {
        val a = BezierGesture.cubic(0f, 0f, 100f, 100f, 12, 2f, 99L)
        val b = BezierGesture.cubic(0f, 0f, 100f, 100f, 12, 2f, 99L)
        assertEquals(a, b)
        val c = BezierGesture.cubic(0f, 0f, 100f, 100f, 12, 2f, 100L)
        assertTrue(a != c)
    }
    @Test fun `贝塞尔时长序列非负且总和接近总时长`() {
        val pts = BezierGesture.swipe(0f, 0f, 300f, 400f, 20)
        val durations = BezierGesture.durations(pts, 600L)
        assertEquals(20, durations.size)
        assertTrue(durations.all { it >= 2L })
        val sum = durations.sum()
        assertTrue(sum in 400L..750L)
    }
    @Test fun `单点手势时长返回总时长`() {
        val pts = BezierGesture.cubic(0f, 0f, 0f, 0f, 4)
        assertEquals(5, pts.size)
        val one = listOf(pts.first())
        assertEquals(listOf(500L), BezierGesture.durations(one, 500L))
    }

    // ---------------- BluetoothHidController ----------------
    @Test fun `HID键盘ASCII映射正确`() {
        val c = BluetoothHidController(null)
        assertEquals(0x04.toByte(), BluetoothHidController.charToHid('a')!!.second)
        assertEquals(0x06.toByte(), BluetoothHidController.charToHid('c')!!.second)
        assertEquals(0x02.toByte(), BluetoothHidController.charToHid('A')!!.first)
        assertEquals(0x2C.toByte(), BluetoothHidController.charToHid(' ')!!.second)
        assertNull(BluetoothHidController.charToHid('中'))
    }
    @Test fun `HID键盘报告每字符按下再释放`() {
        val c = BluetoothHidController(null)
        val reports = c.keyboardReports("OK")
        assertEquals(4, reports.size)
        assertEquals(8, reports[0].size)
        assertTrue(reports[0].any { it.toInt() != 0 })
        assertTrue(reports[1].all { it.toInt() == 0 })
        assertTrue(c.keyboardReports("中文").isEmpty())
    }
    @Test fun `HID鼠标报告字节与范围钳制`() {
        val c = BluetoothHidController(null)
        val r = c.mouseReport(300, -300, 1)
        assertEquals(4, r.size)
        assertEquals(1, r[0].toInt())
        assertEquals(127, r[1].toInt())
        assertEquals(-127, r[2].toInt())
        assertEquals(0, r[3].toInt())
    }
    @Test fun `HID报告状态机注册`() {
        val c = BluetoothHidController(null)
        c.markConnected(true)
        assertEquals(com.shadow.allthings.link.HidState.CONNECTED, c.state)
        c.markConnected(false)
        assertEquals(com.shadow.allthings.link.HidState.DISCONNECTED, c.state)
        // 真实注册入口：无 Android 环境/无蓝牙时如实落到 UNSUPPORTED，绝不假标记为已注册
        c.registerProfile()
        assertTrue(c.state == com.shadow.allthings.link.HidState.REGISTERED ||
            c.state == com.shadow.allthings.link.HidState.UNSUPPORTED ||
            c.state == com.shadow.allthings.link.HidState.IDLE)
    }

    // ---------------- LanQuickShare ----------------
    @Test fun `局域网秒传分片计划正确`() {
        val share = LanQuickShare()
        val plan = share.createPlan("backup.zip", (3 * 1024 * 1024).toLong(), "sha-abc", 1024 * 1024)
        assertEquals(3, plan.chunkCount)
        assertEquals(0..1048575, share.chunkRange(plan, 0))
        assertEquals(2097152..3145727, share.chunkRange(plan, 2))
        assertNull(share.chunkRange(plan, 3))
    }
    @Test fun `局域网秒传令牌校验`() {
        val share = LanQuickShare()
        val plan = share.createPlan("a.bin", 100, "s", token = "token-1")
        assertTrue(share.verifyToken(plan, "token-1"))
        assertFalse(share.verifyToken(plan, "token-2"))
        assertEquals(0, share.createPlan("empty", 0, "s").chunkCount)
    }
    @Test fun `局域网设备发现JSON往返`() {
        val share = LanQuickShare()
        val devices = listOf(
            ShareDevice("手机", "192.168.1.5", 8765, "fp1"),
            ShareDevice("电脑", "100.64.0.8", 9000, "fp2")
        )
        val parsed = share.parseDiscovery(share.discoveryJson(devices))
        assertEquals(2, parsed.size)
        assertEquals("192.168.1.5", parsed[0].host)
        assertEquals(9000, parsed[1].port)
        assertTrue(share.parseDiscovery("not-json").isEmpty())
    }
    @Test fun `局域网发现忽略无host条目`() {
        val share = LanQuickShare()
        val parsed = share.parseDiscovery("""[{"name":"x"},{"name":"ok","host":"1.2.3.4"}]""")
        assertEquals(1, parsed.size)
        assertEquals("1.2.3.4", parsed[0].host)
    }

    // ---------------- SensorWhisper ----------------
    @Test fun `传感器暗语编码解码往返`() {
        val msg = "影子意识-2026"
        val events = SensorWhisper.encode(msg)
        assertEquals(3, events.first())
        assertEquals(0, events.last())
        assertEquals(msg, SensorWhisper.decode(events))
    }
    @Test fun `传感器暗语空消息与无起始符`() {
        assertEquals("", SensorWhisper.decode(emptyList()))
        assertEquals("", SensorWhisper.decode(listOf(1, 2, 1)))
        val empty = SensorWhisper.encode("")
        assertEquals("", SensorWhisper.decode(empty))
    }
    @Test fun `传感器暗语校验和稳定`() {
        val a = SensorWhisper.checksum("abc")
        assertEquals(a, SensorWhisper.checksum("abc"))
        assertTrue(a in 0..255)
        assertTrue(SensorWhisper.checksum("abd") != a)
    }
    @Test fun `加速度脉冲序列提取事件`() {
        val samples = listOf(0.1f, 3.0f, 3.1f, 3.2f, 0.2f, 2.5f, 0.0f)
        val events = SensorWhisper.eventsFromAccelerometer(samples, 2f)
        assertEquals(listOf(2, 1), events)
        assertTrue(SensorWhisper.eventsFromAccelerometer(listOf(0f, 0f), 2f).isEmpty())
    }
    @Test fun `传感器暗语截断位流解码为空`() {
        val events = listOf(3, 2, 2, 2, 0)
        assertEquals("", SensorWhisper.decode(events))
    }
}
