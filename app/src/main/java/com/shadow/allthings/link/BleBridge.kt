package com.shadow.allthings.link

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

data class BleDevice(
    val address: String,
    val name: String,
    val rssi: Int,
    val connectable: Boolean
)

/**
 * BLE 桥：真扫、真连、真读写信道。
 *
 * 只讲 BLE（GATT），不碰经典蓝牙 SPP——SPP 需要反射隐藏 API，跨版本容易崩。
 * 权限：Android 12+ 要 BLUETOOTH_SCAN / BLUETOOTH_CONNECT；更低版本要定位权限才能扫描。
 */
class BleBridge(private val context: Context) {

    private var gatt: BluetoothGatt? = null
    private var servicesReady: CompletableDeferred<Boolean>? = null
    private val charOps = java.util.concurrent.ConcurrentHashMap<String, CompletableDeferred<ByteArray?>>()

    fun isSupported(): Boolean = adapter() != null

    fun hasPermission(): Boolean {
        val perms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        return perms.all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun adapter(): BluetoothAdapter? = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("BleBridge") {
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
    }.getOrNull()

    /** 扫描一段时间，按信号强度倒序返回。超时即停，不常驻耗电。 */
    suspend fun scan(timeoutMs: Long = 8000): List<BleDevice> = withContext(Dispatchers.IO) {
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("device_link")) return@withContext emptyList()
        if (!hasPermission()) return@withContext emptyList()
        val adapter = adapter() ?: return@withContext emptyList()
        if (!com.shadow.allthings.diagnostics.ErrorCenter.runCatching("BleBridge") { adapter.isEnabled }.getOrDefault(false)) return@withContext emptyList()
        val scanner = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("BleBridge") { adapter.bluetoothLeScanner }.getOrNull()
            ?: return@withContext emptyList()
        val found = java.util.Collections.synchronizedMap(LinkedHashMap<String, BleDevice>())
        val done = CompletableDeferred<Unit>()
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult?) {
                collect(found, result)
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>?) {
                results?.forEach { collect(found, it) }
            }

            override fun onScanFailed(errorCode: Int) {
                Log.w(TAG, "BLE 扫描失败 code=$errorCode")
                done.complete(Unit)
            }
        }
        val started = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("BleBridge") {
            scanner.startScan(
                null,
                ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),
                callback
            )
        }.isSuccess
        if (!started) return@withContext emptyList()
        withTimeoutOrNull(timeoutMs) { done.await() }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("BleBridge") { scanner.stopScan(callback) }
        found.values.sortedByDescending { it.rssi }
    }

    private fun collect(sink: MutableMap<String, BleDevice>, result: ScanResult?) {
        val device = result?.device ?: return
        // Android 12+ 读 name 需要 BLUETOOTH_CONNECT，可能抛 SecurityException
        val name = result.scanRecord?.deviceName
            ?: com.shadow.allthings.diagnostics.ErrorCenter.runCatching("BleBridge") { device.name }.getOrNull()
            ?: ""
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("BleBridge") {
            sink[device.address] = BleDevice(
                address = device.address,
                name = name.ifBlank { "未命名设备" },
                rssi = result.rssi,
                connectable = result.isConnectable
            )
        }
    }

    /** 连接并发现服务；返回服务与特征清单。 */
    suspend fun connect(address: String, timeoutMs: Long = 12_000): String = withContext(Dispatchers.IO) {
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("device_link")) {
            return@withContext "设备连接中枢能力卡已关闭（CapabilityGuard: device_link）"
        }
        if (!hasPermission()) return@withContext "缺少蓝牙权限：先在系统弹窗里允许扫描/连接"
        val adapter = adapter() ?: return@withContext "本机不支持蓝牙"
        val device = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("BleBridge") { adapter.getRemoteDevice(address) }.getOrNull()
            ?: return@withContext "地址不合法：$address"
        disconnect()
        val ready = CompletableDeferred<Boolean>()
        servicesReady = ready
        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("BleBridge") { g.discoverServices() }
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED && !ready.isCompleted) {
                    ready.complete(false)
                }
            }

            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                if (!ready.isCompleted) ready.complete(status == BluetoothGatt.GATT_SUCCESS)
            }

            override fun onCharacteristicRead(
                g: BluetoothGatt,
                c: BluetoothGattCharacteristic,
                value: ByteArray,
                status: Int
            ) {
                charOps[c.uuid.toString()]?.complete(
                    if (status == BluetoothGatt.GATT_SUCCESS) value else null
                )
            }

            override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
                charOps[c.uuid.toString()]?.complete(
                    if (status == BluetoothGatt.GATT_SUCCESS) ByteArray(0) else null
                )
            }
        }
        val g = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("BleBridge") {
            device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        }.getOrNull() ?: return@withContext "connectGatt 失败（系统可能拒绝直连）"
        gatt = g
        val ok = withTimeoutOrNull(timeoutMs) { ready.await() } ?: false
        if (!ok) {
            disconnect()
            return@withContext "连接 $address 超时：设备不在附近、已被占用，或需要先配对"
        }
        val services = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("BleBridge") { g.services }.getOrNull().orEmpty()
        if (services.isEmpty()) return@withContext "已连接但没读到服务（可能被系统缓存挡住，断开重试一次）"
        buildString {
            append("已连接 $address，共 ${services.size} 个服务：\n")
            services.take(10).forEach { s ->
                append("· ${short(s.uuid)}（${s.characteristics.size} 特征）\n")
                s.characteristics.take(6).forEach { c ->
                    append("   - ${short(c.uuid)} 可读=${c.properties and 0x02 != 0} 可写=${c.properties and 0x08 != 0}\n")
                }
            }
        }
    }

    suspend fun read(serviceUuid: String, charUuid: String, timeoutMs: Long = 8000): String =
        withContext(Dispatchers.IO) {
            val g = gatt ?: return@withContext "还没连接：先「蓝牙连接 MAC」"
            val c = find(g, serviceUuid, charUuid) ?: return@withContext "找不到特征 $charUuid"
            val deferred = CompletableDeferred<ByteArray?>()
            charOps[c.uuid.toString()] = deferred
            val sent = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("BleBridge") { g.readCharacteristic(c) }.getOrDefault(false)
            if (!sent) {
                charOps.remove(c.uuid.toString())
                return@withContext "读请求发不出去（特征只写？）"
            }
            val value = withTimeoutOrNull(timeoutMs) { deferred.await() }
            charOps.remove(c.uuid.toString())
            when {
                value == null -> "读取超时或被设备拒绝"
                else -> "读取 ${value.size}B：${hex(value)}\n文本：${textOf(value)}"
            }
        }

    suspend fun write(serviceUuid: String, charUuid: String, payload: String, timeoutMs: Long = 8000): String =
        withContext(Dispatchers.IO) {
            val g = gatt ?: return@withContext "还没连接：先「蓝牙连接 MAC」"
            val c = find(g, serviceUuid, charUuid) ?: return@withContext "找不到特征 $charUuid"
            val bytes = payload.toByteArray(Charsets.UTF_8)
            val deferred = CompletableDeferred<ByteArray?>()
            charOps[c.uuid.toString()] = deferred
            @Suppress("DEPRECATION")
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("BleBridge") {
                c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                c.value = bytes
                g.writeCharacteristic(c)
            }.onFailure {
                charOps.remove(c.uuid.toString())
                return@withContext "写请求发送失败：${it.message}"
            }
            val ack = withTimeoutOrNull(timeoutMs) { deferred.await() }
            charOps.remove(c.uuid.toString())
            when {
                ack == null -> "写入超时：设备没回确认（可能特征不支持写）"
                else -> "已写入 ${bytes.size}B"
            }
        }

    fun disconnect() {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("BleBridge") { gatt?.disconnect() }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("BleBridge") { gatt?.close() }
        gatt = null
        servicesReady = null
        charOps.values.forEach { it.complete(null) }
        charOps.clear()
    }

    private fun find(g: BluetoothGatt, service: String, characteristic: String): BluetoothGattCharacteristic? {
        val s = uuidOf(service)
        val c = uuidOf(characteristic)
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("BleBridge") { g.getService(s)?.let { svc -> svc.characteristics.firstOrNull { it.uuid == c } } }
            .getOrNull()
    }

    companion object {
        private const val TAG = "BleBridge"

        /** 允许写 4 位短 UUID（如 2a37），自动补全蓝牙基础 UUID。 */
        fun uuidOf(raw: String): UUID {
            val t = raw.trim().lowercase()
            return if (t.length == 4) UUID.fromString("0000$t-0000-1000-8000-00805f9b34fb")
            else UUID.fromString(t)
        }

        fun short(uuid: UUID): String {
            val s = uuid.toString()
            return if (s.startsWith("0000") && s.endsWith("-0000-1000-8000-00805f9b34fb")) {
                s.substring(4, 8)
            } else s
        }

        fun hex(bytes: ByteArray, limit: Int = 64): String =
            bytes.take(limit).joinToString(" ") { "%02X".format(it) } +
                if (bytes.size > limit) " …" else ""

        fun textOf(bytes: ByteArray): String {
            val plain = bytes.map { b ->
                val v = b.toInt() and 0xFF
                if (v in 32..126) v.toChar() else '·'
            }.joinToString("")
            return plain.take(120)
        }
    }
}
