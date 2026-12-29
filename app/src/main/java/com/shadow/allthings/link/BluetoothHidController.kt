package com.shadow.allthings.link

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors

enum class HidState { IDLE, REGISTERED, CONNECTED, DISCONNECTED, UNSUPPORTED }

data class HidDeviceInfo(
    val name: String,
    val address: String,
    val state: HidState = HidState.IDLE
)

/**
 * 蓝牙 HID 物理外设直控通道：把手机注册为蓝牙键鼠，向电脑/平板/车机直接注入按键与鼠标。
 * 真实使用 Android 原生 BluetoothHidDevice Profile（API 28+）：registerApp → connect → sendReport。
 */
class BluetoothHidController(context: Context? = null) {

    private val contextRef = context?.applicationContext
    @Volatile var state: HidState = HidState.IDLE
        private set
    @Volatile var connectedDevice: BluetoothDevice? = null
        private set
    @Volatile var lastMessage: String = ""
        private set

    private var adapter: BluetoothAdapter? = null
    private var hidDevice: BluetoothHidDevice? = null
    private var callback: BluetoothHidDevice.Callback? = null
    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var listener: ((HidState, String) -> Unit)? = null

    fun isSupported(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        val ctx = contextRef ?: return true
        val pm = ctx.packageManager
        if (!pm.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH)) return false
        val bt = ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? android.bluetooth.BluetoothManager
        return bt?.adapter != null
    }

    private fun hasConnectPermission(): Boolean {
        val ctx = contextRef ?: return true
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * 真实注册 HID Device Profile：getProfileProxy → registerApp。
     * 回调返回是否成功向系统注册（不是本地假标记）。
     */
    fun registerProfile(onEvent: ((HidState, String) -> Unit)? = null): Boolean {
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("bluetooth_hid")) {
            state = HidState.IDLE
            lastMessage = "蓝牙 HID 能力卡已关闭（CapabilityGuard: bluetooth_hid）"
            onEvent?.invoke(state, lastMessage)
            return false
        }
        if (!isSupported()) {
            state = HidState.UNSUPPORTED
            lastMessage = "设备不支持蓝牙 HID（需 Android 9+ 且带蓝牙）"
            onEvent?.invoke(state, lastMessage)
            return false
        }
        val ctx = contextRef ?: run {
            state = HidState.UNSUPPORTED
            lastMessage = "缺少 Android Context，无法注册 HID"
            onEvent?.invoke(state, lastMessage)
            return false
        }
        if (!hasConnectPermission()) {
            state = HidState.IDLE
            lastMessage = "缺少 BLUETOOTH_CONNECT 权限"
            onEvent?.invoke(state, lastMessage)
            return false
        }
        listener = onEvent
        val adapter = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? android.bluetooth.BluetoothManager)?.adapter
        if (adapter == null) {
            state = HidState.UNSUPPORTED
            lastMessage = "蓝牙适配器不可用"
            onEvent?.invoke(state, lastMessage)
            return false
        }
        this.adapter = adapter
        val ok = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("BluetoothHidController") {
            adapter.getProfileProxy(ctx, object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profile: Int, proxy: BluetoothProfile?) {
                    if (profile != BluetoothProfile.HID_DEVICE || proxy == null) return
                    val hid = proxy as BluetoothHidDevice
                    val sdp = android.bluetooth.BluetoothHidDeviceAppSdpSettings(
                        "影子意识 HID",
                        "Shadow HID Keyboard/Mouse",
                        "ShadowOfAllThings",
                        0x80.toByte(),
                        HID_REPORT_DESCRIPTOR
                    )
                    val cb = object : BluetoothHidDevice.Callback() {
                        override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
                            state = if (registered) HidState.REGISTERED else HidState.IDLE
                            lastMessage = if (registered) "HID Profile 已注册" else "HID Profile 注册被拒绝"
                            listener?.invoke(state, lastMessage)
                        }

                        override fun onConnectionStateChanged(device: BluetoothDevice?, newState: Int) {
                            when (newState) {
                                BluetoothProfile.STATE_CONNECTED -> {
                                    connectedDevice = device
                                    state = HidState.CONNECTED
                                    lastMessage = "已连接 ${device?.name ?: device?.address ?: "HID 主机"}"
                                }
                                BluetoothProfile.STATE_DISCONNECTED -> {
                                    if (connectedDevice == device) connectedDevice = null
                                    state = HidState.DISCONNECTED
                                    lastMessage = "HID 连接已断开"
                                }
                            }
                            listener?.invoke(state, lastMessage)
                        }
                    }
                    callback = cb
                    val accepted = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("BluetoothHidController") {
                        hid.registerApp(sdp, null, null, executor, cb)
                    }.getOrDefault(false)
                    if (accepted) {
                        hidDevice = hid
                        state = HidState.REGISTERED
                        lastMessage = "已向系统申请注册 HID Profile"
                    } else {
                        state = HidState.IDLE
                        lastMessage = "registerApp 被系统拒绝"
                    }
                    listener?.invoke(state, lastMessage)
                    mainHandler.post { /* 保持主线程回调可用 */ }
                }

                override fun onServiceDisconnected(profile: Int) {
                    if (profile == BluetoothProfile.HID_DEVICE) {
                        hidDevice = null
                        if (state == HidState.REGISTERED || state == HidState.CONNECTED) state = HidState.IDLE
                        lastMessage = "HID Profile 服务断开"
                    }
                }
            }, BluetoothProfile.HID_DEVICE)
        }.getOrDefault(false)
        if (!ok) {
            state = HidState.IDLE
            lastMessage = "无法获取 HID_DEVICE Profile Proxy"
            onEvent?.invoke(state, lastMessage)
        } else {
            lastMessage = "正在注册 HID Profile…"
        }
        return ok
    }

    /** 向已配对并连接的 HID 主机发送键盘文本；返回真实 sendReport 成功帧数。 */
    fun sendKeyboardText(text: String): Int {
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("bluetooth_hid")) return 0
        val hid = hidDevice ?: return 0
        val device = connectedDevice ?: return 0
        if (!hasConnectPermission() || state != HidState.CONNECTED) return 0
        var sent = 0
        for (report in keyboardReports(text)) {
            val ok = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("BluetoothHidController") { hid.sendReport(device, REPORT_ID_KEYBOARD, report) }.getOrDefault(false)
            if (ok) sent++
        }
        return sent
    }

    fun sendMouse(dx: Int, dy: Int, buttons: Int = 0): Boolean {
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("bluetooth_hid")) return false
        val hid = hidDevice ?: return false
        val device = connectedDevice ?: return false
        if (!hasConnectPermission() || state != HidState.CONNECTED) return false
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("BluetoothHidController") { hid.sendReport(device, REPORT_ID_MOUSE, mouseReport(dx, dy, buttons)) }
            .getOrDefault(false)
    }

    fun connectPaired(device: BluetoothDevice): Boolean {
        val hid = hidDevice ?: return false
        if (!hasConnectPermission()) return false
        val ok = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("BluetoothHidController") { hid.connect(device) }.getOrDefault(false)
        if (ok) lastMessage = "正在连接 ${device.name ?: device.address}"
        return ok
    }

    fun disconnect() {
        val hid = hidDevice
        val dev = connectedDevice
        if (hid != null && dev != null) com.shadow.allthings.diagnostics.ErrorCenter.runCatching("BluetoothHidController") { hid.disconnect(dev) }
    }

    fun close() {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("BluetoothHidController") { hidDevice?.unregisterApp() }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("BluetoothHidController") { adapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, hidDevice) }
        hidDevice = null
        connectedDevice = null
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("BluetoothHidController") { executor.shutdownNow() }
    }

    fun markConnected(connected: Boolean) {
        state = if (connected) HidState.CONNECTED else HidState.DISCONNECTED
    }

    /** 生成 ASCII 文本对应的 HID 键盘报告序列（每字符一帧按下 + 一帧释放）。 */
    fun keyboardReports(text: String): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        for (ch in text) {
            val (mod, key) = charToHid(ch) ?: continue
            out.add(byteArrayOf(mod, 0, key, 0, 0, 0, 0, 0))
            out.add(byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0))
        }
        return out
    }

    /** 鼠标相对移动报告：buttons bit0 左键 bit1 右键，dx/dy 为 -127..127。 */
    fun mouseReport(dx: Int, dy: Int, buttons: Int = 0): ByteArray = byteArrayOf(
        (buttons and 0x07).toByte(),
        dx.coerceIn(-127, 127).toByte(),
        dy.coerceIn(-127, 127).toByte(),
        0
    )

    companion object {
        const val REPORT_ID_KEYBOARD = 1
        const val REPORT_ID_MOUSE = 2

        /** 标准 HID Boot Keyboard + Boot Mouse 报告描述符。 */
        private val HID_REPORT_DESCRIPTOR: ByteArray = byteArrayOf(
            0x05, 0x01, 0x09, 0x06, 0xA1.toByte(), 0x01, 0x05, 0x07, 0x19, 0xE0.toByte(),
            0x29, 0xE7.toByte(), 0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95.toByte(), 0x08,
            0x81.toByte(), 0x02, 0x95.toByte(), 0x01, 0x75, 0x08, 0x81.toByte(), 0x01,
            0x95.toByte(), 0x05, 0x75, 0x08, 0x05, 0x07, 0x19, 0x00, 0x29, 0x65, 0x81.toByte(), 0x00,
            0x95.toByte(), 0x01, 0x75, 0x08, 0x81.toByte(), 0x01, 0xC0.toByte(),
            0x05, 0x01, 0x09, 0x02, 0xA1.toByte(), 0x01, 0x09, 0x01, 0xA1.toByte(), 0x00,
            0x05, 0x09, 0x19, 0x01, 0x29, 0x03, 0x15, 0x00, 0x25, 0x01, 0x95.toByte(), 0x03,
            0x75, 0x01, 0x81.toByte(), 0x02, 0x95.toByte(), 0x01, 0x75, 0x05, 0x81.toByte(), 0x01,
            0x05, 0x01, 0x09, 0x30, 0x09, 0x31, 0x15, 0x81.toByte(), 0x25, 0x7F,
            0x75, 0x08, 0x95.toByte(), 0x02, 0x81.toByte(), 0x06, 0xC0.toByte(), 0xC0.toByte()
        )

        private val asciiMap: Map<Char, Pair<Byte, Byte>> = buildMap {
            fun put(ch: Char, mod: Int, key: Int) { put(ch, mod.toByte() to key.toByte()) }
            for (c in 'a'..'z') put(c, 0, 0x04 + (c - 'a'))
            for (c in 'A'..'Z') put(c, 0x02, 0x04 + (c - 'A'))
            for (c in '1'..'9') put(c, 0, 0x1E + (c - '1'))
            put('0', 0, 0x27); put(' ', 0, 0x2C); put('\n', 0, 0x28)
            put('-', 0, 0x2D); put('=', 0, 0x2E); put('.', 0, 0x37); put(',', 0, 0x36)
            put('/', 0, 0x38); put(';', 0, 0x33); put('\'', 0, 0x34)
        }

        fun charToHid(ch: Char): Pair<Byte, Byte>? = asciiMap[ch]
    }
}
