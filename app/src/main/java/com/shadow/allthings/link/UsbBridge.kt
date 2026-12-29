package com.shadow.allthings.link

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class UsbDeviceInfo(
    val id: Int,
    val name: String,
    val vendorId: Int,
    val productId: Int,
    val granted: Boolean,
    val interfaces: Int
)

/**
 * USB OTG 桥：列设备、要权限、claim 接口、批量收发。
 *
 * 只做通用的 bulk 传输 + CDC-ACM 串口初始化（line coding / DTR），
 * 不走 HID / U 盘 / 私有协议——那些需要各自的驱动，硬塞进去只会"看着能用其实不通"。
 */
class UsbBridge(private val context: Context) {

    private var connection: UsbDeviceConnection? = null
    private var claimed: UsbInterface? = null
    private var outEndpoint: UsbEndpoint? = null
    private var inEndpoint: UsbEndpoint? = null
    private var attached: UsbDevice? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action == ACTION_USB_PERMISSION) {
                val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                Log.i(TAG, "USB 授权结果 granted=$granted")
            }
        }
    }

    init {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("UsbBridge") {
            ContextCompat.registerReceiver(
                context, receiver, IntentFilter(ACTION_USB_PERMISSION),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }.onFailure { Log.w(TAG, "USB 授权广播注册失败", it) }
    }

    private fun manager(): UsbManager? =
        context.getSystemService(Context.USB_SERVICE) as? UsbManager

    fun list(): List<UsbDeviceInfo> {
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("device_link")) return emptyList()
        val m = manager() ?: return emptyList()
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("UsbBridge") {
            m.deviceList.values.map { d ->
                UsbDeviceInfo(
                    id = d.deviceId,
                    name = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("UsbBridge") { d.productName }.getOrNull()
                        ?: com.shadow.allthings.diagnostics.ErrorCenter.runCatching("UsbBridge") { d.deviceName }.getOrNull() ?: "USB 设备",
                    vendorId = d.vendorId,
                    productId = d.productId,
                    granted = m.hasPermission(d),
                    interfaces = d.interfaceCount
                )
            }.sortedBy { it.id }
        }.getOrDefault(emptyList())
    }

    /** 弹系统授权框；没有权限时无法 openDevice。 */
    fun requestPermission(id: Int): String {
        val m = manager() ?: return "本机没有 USB 服务"
        val device = m.deviceList.values.firstOrNull { it.deviceId == id }
            ?: return "找不到 id=$id 的设备，先说「USB 设备」看看列表"
        if (m.hasPermission(device)) return "id=$id 已经有权限，直接「USB 接入 $id」"
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_MUTABLE
        } else 0
        val intent = Intent(ACTION_USB_PERMISSION).setPackage(context.packageName)
        val pi = PendingIntent.getBroadcast(context, 0, intent, flags)
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("UsbBridge") {
            m.requestPermission(device, pi)
            "已弹出系统授权框，点「允许」后回来说「USB 接入 $id」"
        }.getOrElse { "请求权限失败：${it.message}" }
    }

    suspend fun open(id: Int): String = withContext(Dispatchers.IO) {
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("device_link")) {
            return@withContext "设备连接中枢能力卡已关闭（CapabilityGuard: device_link）"
        }
        val m = manager() ?: return@withContext "本机没有 USB 服务"
        val device = m.deviceList.values.firstOrNull { it.deviceId == id }
            ?: return@withContext "找不到 id=$id 的设备（拔插过了？）"
        if (!m.hasPermission(device)) {
            return@withContext "还没有权限：先说「USB 授权 $id」并在系统弹窗点允许"
        }
        close()
        val conn = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("UsbBridge") { m.openDevice(device) }.getOrNull()
            ?: return@withContext "打开设备失败：可能被系统或其他 App 占用"
        for (i in 0 until device.interfaceCount) {
            val intf = device.getInterface(i)
            var out: UsbEndpoint? = null
            var inp: UsbEndpoint? = null
            for (e in 0 until intf.endpointCount) {
                val ep = intf.getEndpoint(e)
                if (ep.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
                if (ep.direction == UsbConstants.USB_DIR_OUT && out == null) out = ep
                if (ep.direction == UsbConstants.USB_DIR_IN && inp == null) inp = ep
            }
            if (out == null && inp == null) continue
            val ok = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("UsbBridge") { conn.claimInterface(intf, true) }.getOrDefault(false)
            if (!ok) continue
            // CDC-ACM：不设 line coding，多数串口模块会「连上了但收不到」
            if (intf.interfaceClass == UsbConstants.USB_CLASS_COMM) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("UsbBridge") {
                    val lineCoding = byteArrayOf(0x80.toByte(), 0x25, 0x00, 0x00, 0x00, 0x00, 0x08)
                    conn.controlTransfer(0x21, 0x20, 0, 0, lineCoding, lineCoding.size, 200)
                    conn.controlTransfer(0x21, 0x22, 0x03, 0, null, 0, 200)
                }.onFailure { Log.w(TAG, "CDC line coding 设置失败", it) }
            }
            connection = conn
            claimed = intf
            outEndpoint = out
            inEndpoint = inp
            attached = device
            val name = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("UsbBridge") { device.productName }.getOrNull() ?: "USB 设备"
            return@withContext "已接入 $name（id=$id，接口 $i，类 ${intf.interfaceClass}）：" +
                (if (out != null && inp != null) "双向批量可用" else if (out != null) "仅发送" else "仅接收")
        }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("UsbBridge") { conn.close() }
        "该设备没有可用的批量端点（HID / U 盘 / 私有协议需要专用驱动，这里不假装支持）"
    }

    suspend fun write(text: String): String = withContext(Dispatchers.IO) {
        val conn = connection ?: return@withContext "还没接入设备：先说「USB 接入 <id>」"
        val ep = outEndpoint ?: return@withContext "当前接口没有 OUT 端点"
        val bytes = text.toByteArray(Charsets.UTF_8)
        val sent = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("UsbBridge") { conn.bulkTransfer(ep, bytes, bytes.size, 3000) }.getOrDefault(-1)
        if (sent < 0) "发送失败：设备没响应或端点被占用" else "已发送 $sent/${bytes.size} 字节"
    }

    suspend fun read(timeoutMs: Int = 2000): String = withContext(Dispatchers.IO) {
        val conn = connection ?: return@withContext "还没接入设备：先说「USB 接入 <id>」"
        val ep = inEndpoint ?: return@withContext "当前接口没有 IN 端点"
        val buffer = ByteArray(4096)
        val got = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("UsbBridge") { conn.bulkTransfer(ep, buffer, buffer.size, timeoutMs) }.getOrDefault(-1)
        when {
            got < 0 -> "读取超时（${timeoutMs}ms 内没有数据）"
            got == 0 -> "读到 0 字节"
            else -> "读取 ${got}B：${BleBridge.textOf(buffer.copyOf(got))}"
        }
    }

    fun close() {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("UsbBridge") { claimed?.let { connection?.releaseInterface(it) } }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("UsbBridge") { connection?.close() }
        connection = null
        claimed = null
        outEndpoint = null
        inEndpoint = null
        attached = null
    }

    fun status(): String {
        val dev = attached ?: return "未接入 USB 设备"
        return "已接入 ${com.shadow.allthings.diagnostics.ErrorCenter.runCatching("UsbBridge") { dev.productName }.getOrNull() ?: "USB 设备"}：" +
            "OUT=${outEndpoint != null} IN=${inEndpoint != null}"
    }

    companion object {
        private const val TAG = "UsbBridge"
        const val ACTION_USB_PERMISSION = "com.shadow.allthings.USB_PERMISSION"
    }
}
