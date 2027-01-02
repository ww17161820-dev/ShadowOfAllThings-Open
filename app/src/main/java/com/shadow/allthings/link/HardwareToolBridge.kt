package com.shadow.allthings.link

import com.shadow.allthings.bus.AutomationEventBus
import com.shadow.allthings.core.ShadowRuntime
import com.shadow.allthings.embodiment.BrandIrDatabase
import com.shadow.allthings.embodiment.NativeSensorAndHardwareHub
import com.shadow.allthings.privilege.ShizukuBridge
import kotlinx.coroutines.runBlocking

/**
 * 4.0.0 全链路硬件桥工具门面：
 * USB/BLE/蓝牙 HID/红外/传感器/Shizuku/MQTT/Modbus TCP/CH9329/ESP32-S3
 * 统一作为 ToolRegistry 标准工具，并作为 AutomationEventBus 事件源；
 * 写操作走 HardwareClosedLoop 的「写后回读 + 超时重试 + 断连重连」状态机。
 */
object HardwareToolBridge {

    @Volatile private var lastUsbId: Int = -1
    @Volatile private var modbus: ModbusTcpClient? = null
    @Volatile private var irHub: NativeSensorAndHardwareHub? = null

    /** 装配层启动时注入（与 CapabilityGuard.attach 同口径），工具调用不再直读静态单例。 */
    @Volatile private var runtime: ShadowRuntime? = null

    fun attach(runtime: ShadowRuntime) {
        this.runtime = runtime
    }

    private fun ctx() = runtime?.appContextOrNull()

    private fun usb(): UsbBridge? = ctx()?.let { c ->
        runtime?.usb ?: runCatching { UsbBridge(c) }.getOrNull()?.also { runtime?.setUsbBridge(it) }
    }

    private fun ble(): BleBridge? = ctx()?.let { c ->
        runtime?.ble ?: runCatching { BleBridge(c) }.getOrNull()?.also { runtime?.setBleBridge(it) }
    }

    private fun mqtt(): MqttBridge = runtime?.mqtt ?: MqttBridge().also { runtime?.setMqttBridge(it) }

    private fun hub(): NativeSensorAndHardwareHub =
        irHub ?: NativeSensorAndHardwareHub(ctx()).also { irHub = it }

    private fun emit(kind: String, action: String, detail: String, ok: Boolean) {
        runCatching { AutomationEventBus.emitHardware(kind, action, detail, ok) }
    }

    // ------------------------------------------------------------ USB

    fun usbList(): String {
        val b = usb() ?: return "本机没有 USB 服务或 Context 未就绪".also { emit("usb", "list", it, false) }
        val list = b.list()
        val text = if (list.isEmpty()) "未发现 USB 设备"
        else list.joinToString("\n") { "id=${it.id} ${it.name} VID=${it.vendorId} PID=${it.productId} 授权=${it.granted} 接口=${it.interfaces}" }
        emit("usb", "list", "${list.size} 个设备", true)
        return text
    }

    suspend fun usbOpen(arg: String): String {
        val id = arg.trim().toIntOrNull() ?: return "参数需为 USB 设备 id（先运行「USB 设备列表」）"
        val b = usb() ?: return "本机没有 USB 服务"
        val r = b.open(id)
        if (r.startsWith("已接入")) lastUsbId = id
        emit("usb", "open", r, r.startsWith("已接入"))
        return r
    }

    suspend fun usbWrite(arg: String): String {
        val b = usb() ?: return "本机没有 USB 服务"
        val id = lastUsbId
        if (id < 0) return "尚未接入 USB 设备：先执行「USB 接入 <id>」"
        val parts = arg.split('|', limit = 2)
        val payload = parts.getOrNull(0).orEmpty()
        if (payload.isBlank()) return "参数不能为空：payload|期望回读"
        val expect = parts.getOrNull(1)?.takeIf { it.isNotBlank() }
        val port = object : HardwareIoPort {
            override val id = "usb:$id"
            override val kind = "usb"
            override fun connect(now: Long): Boolean = runBlocking { b.open(id) }.startsWith("已接入")
            override fun write(payload: String, timeoutMs: Long, now: Long): Boolean =
                runBlocking { b.write(payload) }.startsWith("已发送")
            override fun read(timeoutMs: Long, now: Long): String? = runBlocking { b.read(timeoutMs.toInt()) }
                .takeIf { it.startsWith("读取") && !it.contains("读取 0") }
            override fun reconnect(now: Long): Boolean {
                b.close()
                return runBlocking { b.open(id) }.startsWith("已接入")
            }
            override fun disconnect(now: Long) = b.close()
        }
        val loop = HardwareClosedLoop(
            port = port,
            policy = LoopPolicy(maxRetries = 1, timeoutMs = 1500L, verifyReadback = expect != null, reconnectOnFailure = true),
            onEvent = { ev -> emit("usb", "loop:${ev.state.name}", ev.note, ev.state == LoopState.READY) }
        )
        val result = loop.execute(ClosedLoopPlan(payload, expectReadback = expect))
        emit("usb", "write", result.note, result.ok)
        return (if (result.ok) "✅ " else "❌ ") + result.note
    }

    suspend fun usbRead(timeoutMs: Int = 2000): String {
        val b = usb() ?: return "本机没有 USB 服务"
        val r = b.read(timeoutMs)
        emit("usb", "read", r, r.startsWith("读取"))
        return r
    }

    fun usbClose(): String {
        usb()?.close()
        lastUsbId = -1
        emit("usb", "close", "已关闭 USB 连接", true)
        return "已断开 USB 设备并释放接口"
    }

    // ------------------------------------------------------------ BLE

    suspend fun bleScan(): String {
        val b = ble() ?: return "本机不支持蓝牙 BLE".also { emit("ble", "scan", it, false) }
        if (!b.hasPermission()) return "缺少蓝牙扫描权限：请先在系统弹窗允许"
        val list = b.scan(6000)
        val text = if (list.isEmpty()) "未扫描到 BLE 设备（或未授权/蓝牙未开）"
        else list.take(12).joinToString("\n") { "${it.address} ${it.name} RSSI=${it.rssi} 可连接=${it.connectable}" }
        emit("ble", "scan", "${list.size} 个设备", list.isNotEmpty())
        return text
    }

    suspend fun bleConnect(address: String): String {
        val b = ble() ?: return "本机不支持蓝牙 BLE"
        val r = b.connect(address.trim())
        emit("ble", "connect", r.take(120), r.startsWith("已连接"))
        return r
    }

    suspend fun bleRead(arg: String): String {
        val b = ble() ?: return "本机不支持蓝牙 BLE"
        val p = arg.split(',', '|').map { it.trim() }.filter { it.isNotBlank() }
        if (p.size < 2) return "参数需为 serviceUuid,charUuid"
        val r = b.read(p[0], p[1])
        emit("ble", "read", r.take(120), r.startsWith("读取"))
        return r
    }

    suspend fun bleWrite(arg: String): String {
        val b = ble() ?: return "本机不支持蓝牙 BLE"
        val parts = arg.split('|', limit = 2)
        val head = parts[0].split(',', ' ').map { it.trim() }.filter { it.isNotBlank() }
        if (head.size < 3) return "参数需为 serviceUuid,charUuid,payload|期望回读"
        val service = head[0]
        val char = head[1]
        val payload = head.drop(2).joinToString(",").ifBlank { parts.getOrNull(1).orEmpty() }
        val expect = parts.getOrNull(1)?.takeIf { parts.size > 1 && it.isNotBlank() && head.size == 3 }
        val port = object : HardwareIoPort {
            override val id = "ble:$service/$char"
            override val kind = "ble"
            override fun connect(now: Long): Boolean = runBlocking { b.connect(service.substringBefore(':')) }
                .startsWith("已连接") || b.hasPermission()
            override fun write(payload: String, timeoutMs: Long, now: Long): Boolean =
                runBlocking { b.write(service, char, payload) }.startsWith("已写入")
            override fun read(timeoutMs: Long, now: Long): String? =
                runBlocking { b.read(service, char, timeoutMs) }.takeIf { it.startsWith("读取") }
            override fun reconnect(now: Long): Boolean {
                b.disconnect()
                return b.hasPermission()
            }
            override fun disconnect(now: Long) = b.disconnect()
        }
        val loop = HardwareClosedLoop(
            port = port,
            policy = LoopPolicy(maxRetries = 1, timeoutMs = 2500L, verifyReadback = expect != null, reconnectOnFailure = true),
            onEvent = { ev -> emit("ble", "loop:${ev.state.name}", ev.note, ev.state == LoopState.READY) }
        )
        val result = loop.execute(ClosedLoopPlan(payload, expectReadback = expect))
        emit("ble", "write", result.note, result.ok)
        return (if (result.ok) "✅ " else "❌ ") + result.note
    }

    // ------------------------------------------------------------ 蓝牙 HID

    fun btHidText(text: String): String {
        val ctx = ctx() ?: return "Context 未就绪"
        val hid = runtime?.btHid ?: BluetoothHidController(ctx).also { runtime?.setBtHid(it) }
        if (text.isBlank()) return "参数不能为空：要键入的文本"
        val n = hid.sendKeyboardText(text)
        val msg = if (n > 0) "已发送 $n 帧 HID 键盘报告（${text.length} 字符）"
        else "蓝牙 HID 未就绪：需 Android 9+、HID Profile 已注册且主机已连接（状态=${hid.state}，${hid.lastMessage}）"
        emit("bt_hid", "text", msg, n > 0)
        return msg
    }

    fun btHidMouse(arg: String): String {
        val ctx = ctx() ?: return "Context 未就绪"
        val hid = runtime?.btHid ?: BluetoothHidController(ctx).also { runtime?.setBtHid(it) }
        val p = arg.split(',', ' ', '|').mapNotNull { it.trim().toIntOrNull() }
        val dx = p.getOrNull(0) ?: 20
        val dy = p.getOrNull(1) ?: 0
        val buttons = p.getOrNull(2) ?: 0
        val ok = hid.sendMouse(dx, dy, buttons)
        val msg = if (ok) "已发送鼠标报告 dx=$dx dy=$dy buttons=$buttons"
        else "蓝牙 HID 鼠标未就绪（状态=${hid.state}，${hid.lastMessage}）"
        emit("bt_hid", "mouse", msg, ok)
        return msg
    }

    // ------------------------------------------------------------ 红外 / 传感器 / Shizuku

    fun irSend(arg: String): String {
        val p = arg.split(',', '|', ' ').map { it.trim().uppercase() }.filter { it.isNotBlank() }
        val brand = p.getOrNull(0)?.let { key -> com.shadow.allthings.embodiment.ApplianceBrand.entries.firstOrNull { it.name == key || it.label == key } }
        val category = p.getOrNull(1)?.let { key -> com.shadow.allthings.embodiment.ApplianceCategory.entries.firstOrNull { it.name == key || it.label == key } }
        val preset = if (brand != null && category != null) BrandIrDatabase.find(brand, category) else BrandIrDatabase.all().firstOrNull()
        if (preset == null) return "红外预设不存在：参数格式 品牌,类别（如 SONY,TV）".also { emit("ir", "send", "预设不存在", false) }
        val (ok, msg) = hub().transmitPreset(preset)
        emit("ir", "send", msg, ok)
        return (if (ok) "✅ " else "❌ ") + msg
    }

    fun sensorStatus(): String {
        val h = hub()
        val statuses = h.sensorStatuses()
        val text = statuses.joinToString("\n") { "${it.kind.label}：${it.state.label} · ${it.detail}" }
        emit("sensor", "status", "${statuses.size} 类传感器", statuses.any { it.state.label != "设备不支持" })
        return text
    }

    fun shizukuProbe(): String {
        val state = ShizukuBridge.state(ctx())
        val extra = if (state == ShizukuBridge.State.READY) {
            val r = ShizukuBridge.exec("getprop ro.build.version.release")
            if (r.ok) " · 通道回读：Android ${r.output.take(40)}" else " · 命令通道：${r.output.take(80)}"
        } else ""
        val msg = "Shizuku：${state.label}$extra"
        emit("shizuku", "probe", msg, state == ShizukuBridge.State.READY)
        return msg
    }

    // ------------------------------------------------------------ MQTT

    suspend fun mqttConnect(arg: String): String {
        val p = arg.split('|').map { it.trim() }
        val url = p.getOrNull(0).orEmpty()
        if (url.isBlank()) return "参数格式：broker地址|用户名|密码"
        val r = mqtt().connect(url, p.getOrNull(1).orEmpty(), p.getOrNull(2).orEmpty())
        emit("mqtt", "connect", r, r.startsWith("已连接"))
        return r
    }

    fun mqttPublish(arg: String): String {
        val p = arg.split('|', limit = 2)
        val topic = p.getOrNull(0).orEmpty().trim()
        if (topic.isBlank()) return "参数格式：topic|payload"
        val r = mqtt().publish(topic, p.getOrNull(1).orEmpty())
        emit("mqtt", "publish", r, r.startsWith("已发布"))
        return r
    }

    fun mqttSubscribe(topic: String): String {
        if (topic.isBlank()) return "参数不能为空：topic"
        val r = mqtt().subscribe(topic)
        emit("mqtt", "subscribe", r, r.startsWith("已订阅"))
        return r
    }

    fun mqttStatus(): String {
        val m = mqtt()
        val text = "${m.state()}\n最近消息：\n" + m.messages(5).joinToString("\n").ifBlank { "（暂无）" }
        emit("mqtt", "status", m.state(), m.connected)
        return text
    }

    // ------------------------------------------------------------ Modbus TCP

    fun modbusRead(arg: String): String {
        val p = arg.split('|', ',', ' ').map { it.trim() }.filter { it.isNotBlank() }
        val hostPort = p.getOrNull(0)?.split(':') ?: return "参数格式：host:port|unitId|startAddr|count"
        if (hostPort.size < 2) return "参数格式：host:port|unitId|startAddr|count"
        val host = hostPort[0]
        val port = hostPort[1].toIntOrNull() ?: return "端口不合法"
        val unit = p.getOrNull(1)?.toIntOrNull() ?: 1
        val start = p.getOrNull(2)?.toIntOrNull() ?: return "起始地址不合法"
        val count = p.getOrNull(3)?.toIntOrNull() ?: 1
        val client = ModbusTcpClient(host, port, unit)
        if (!client.connect()) {
            emit("modbus", "read", "连接失败 $host:$port", false)
            return "❌ 连接 Modbus 设备失败：$host:$port"
        }
        val reply = client.readHoldingRegisters(start, count)
        client.close()
        val text = if (reply == null) "❌ Modbus 读取失败（超时/异常响应）"
        else "✅ Modbus 读取 ${reply.registers.size} 个寄存器：${reply.registers.joinToString(", ")}"
        emit("modbus", "read", text, reply != null)
        return text
    }

    fun modbusWrite(arg: String): String {
        val p = arg.split('|', ',', ' ').map { it.trim() }.filter { it.isNotBlank() }
        val hostPort = p.getOrNull(0)?.split(':') ?: return "参数格式：host:port|unitId|addr|value"
        if (hostPort.size < 2) return "参数格式：host:port|unitId|addr|value"
        val host = hostPort[0]
        val port = hostPort[1].toIntOrNull() ?: return "端口不合法"
        val unit = p.getOrNull(1)?.toIntOrNull() ?: 1
        val addr = p.getOrNull(2)?.toIntOrNull() ?: return "寄存器地址不合法"
        val value = p.getOrNull(3)?.toIntOrNull() ?: return "写入值不合法"
        val client = ModbusTcpClient(host, port, unit)
        if (!client.connect()) {
            emit("modbus", "write", "连接失败 $host:$port", false)
            return "❌ 连接 Modbus 设备失败：$host:$port"
        }
        val write = client.writeSingleRegister(addr, value)
        val readback = client.readHoldingRegisters(addr, 1)
        client.close()
        val verified = readback != null && readback.uint16(0) == (value and 0xFFFF)
        val text = when {
            write == null -> "❌ Modbus 写入失败（无响应）"
            verified -> "✅ Modbus 写入并回读校验通过：地址 $addr = ${value and 0xFFFF}"
            else -> "⚠️ 已写入但回读不一致：期望 ${value and 0xFFFF}，实际 ${readback?.uint16(0) ?: "无响应"}"
        }
        emit("modbus", "write", text, verified)
        return text
    }

    // ------------------------------------------------------------ CH9329 / ESP32-S3 物理 HID

    fun serialHid(arg: String, protocol: SerialHidProtocol): String {
        val p = arg.split('|', limit = 3).map { it.trim() }
        val hostPort = p.getOrNull(0)?.split(':') ?: return "参数格式：host:port|文本|期望回读（默认 OK）"
        if (hostPort.size < 2) return "参数格式：host:port|文本|期望回读（默认 OK）"
        val text = p.getOrNull(1).orEmpty()
        if (text.isBlank()) return "要键入的文本不能为空"
        val expect = p.getOrNull(2)?.takeIf { it.isNotBlank() } ?: "OK"
        val transport = TcpSerialTransport(hostPort[0], hostPort[1].toIntOrNull() ?: return "端口不合法")
        val connector = SerialHidConnector(transport, protocol)
        val loop = HardwareClosedLoop(
            port = connector,
            policy = LoopPolicy(maxRetries = 1, timeoutMs = 2000L, verifyReadback = true, reconnectOnFailure = true),
            onEvent = { ev -> emit("serial_hid", "loop:${ev.state.name}", ev.note, ev.state == LoopState.READY) }
        )
        val result = loop.execute(ClosedLoopPlan(text, expectReadback = expect))
        loop.close()
        emit("serial_hid", protocol.name.lowercase(), result.note, result.ok)
        return (if (result.ok) "✅ " else "❌ ") + "${protocol.label}：${result.note}"
    }

    fun busStatus(): String {
        val last = AutomationEventBus.lastEvent
        val lastHw = last?.takeIf { it.kind == AutomationEventBus.Kind.HARDWARE }
        return "硬件闭环工具已注册；事件总线累计 ${AutomationEventBus.deliveredCount} 条" +
            (lastHw?.let { "；最近硬件事件 ${it.hardware}:${it.detail.take(60)}" } ?: "；暂无硬件事件")
    }
}
