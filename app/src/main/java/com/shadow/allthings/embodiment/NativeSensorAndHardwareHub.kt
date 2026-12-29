package com.shadow.allthings.embodiment

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.ConsumerIrManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationManager
import android.nfc.NdefMessage
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.sqrt

enum class HardwareKind(val label: String) {
    ACCELEROMETER("加速度计"),
    GYROSCOPE("陀螺仪"),
    LIGHT("环境光"),
    PROXIMITY("距离传感器"),
    STEP_COUNTER("计步器"),
    INFRARED("红外发射"),
    NFC("NFC"),
    LOCATION("定位"),
    GEOFENCE("地理围栏"),
    BATTERY_THERMAL("电池/温度保护"),
    CALENDAR("系统日历"),
    ALARM("系统闹钟/计时"),
    BLUETOOTH_HID("蓝牙 HID 键鼠")
}

enum class HardwareState(val label: String) {
    READY("就绪"),
    NEEDS_PERMISSION("需要权限"),
    UNSUPPORTED("设备不支持"),
    DEGRADED("降级可用")
}

data class HardwareStatus(
    val kind: HardwareKind,
    val state: HardwareState,
    val detail: String
)

/** 摇一摇：阈值 + 去抖 + 时间窗计数；纯函数可单测。 */
class ShakeDetector(
    private val threshold: Float = 13f,
    private val debounceMs: Long = 600L,
    private val windowMs: Long = 2500L,
    private val requiredCount: Int = 3
) {
    private var lastShakeAt = Long.MIN_VALUE
    private val hits = ArrayDeque<Long>()

    fun reset() {
        hits.clear()
        lastShakeAt = Long.MIN_VALUE
    }

    fun feed(x: Float, y: Float, z: Float, nowMs: Long): Boolean {
        val magnitude = sqrt(x * x + y * y + z * z)
        while (hits.isNotEmpty() && nowMs - hits.first() > windowMs) hits.removeFirst()
        if (magnitude < threshold) return false
        if (lastShakeAt != Long.MIN_VALUE && nowMs - lastShakeAt < debounceMs) return false
        lastShakeAt = nowMs
        hits.addLast(nowMs)
        if (hits.size >= requiredCount) {
            hits.clear()
            return true
        }
        return false
    }
}

/** 陀螺仪姿态积分：输出俯仰/偏航，用于 3D 黑曜机神视角联动。 */
class GyroPose(private val maxAngle: Float = 35f) {
    var yawDeg: Float = 0f
        private set
    var pitchDeg: Float = 0f
        private set

    fun integrate(gyroX: Float, gyroY: Float, dtSec: Float): Pair<Float, Float> {
        val dt = dtSec.coerceIn(0f, 0.1f)
        yawDeg = (yawDeg + gyroY * dt * 57.2958f).coerceIn(-maxAngle, maxAngle)
        pitchDeg = (pitchDeg + gyroX * dt * 57.2958f).coerceIn(-maxAngle, maxAngle)
        return yawDeg to pitchDeg
    }

    fun reset() {
        yawDeg = 0f; pitchDeg = 0f
    }
}

/** 距离/环境光阈值与计步状态。 */
object SensorRules {
    fun isNear(proximityCm: Float, thresholdCm: Float = 5f): Boolean = proximityCm in 0f..thresholdCm

    fun lightLevel(lux: Float): String = when {
        lux < 5f -> "暗光"
        lux < 80f -> "室内"
        lux < 500f -> "明亮"
        else -> "强光"
    }

    fun stepDelta(last: Long, now: Long): Long = (now - last).coerceAtLeast(0L)
}

/** 电池与温度保护规则：热等级、低电、充电态。 */
object ThermalGuard {
    fun state(batteryPercent: Int, charging: Boolean, batteryTempC: Double, thermalStatus: Int, memAvailMb: Long): HardwareState {
        val tooHot = batteryTempC >= 45.0 || thermalStatus >= 4
        val low = batteryPercent <= 15 && !charging
        val lowMem = memAvailMb in 1..220
        return if (tooHot) HardwareState.DEGRADED else if (low || lowMem) HardwareState.DEGRADED else HardwareState.READY
    }

    fun note(batteryPercent: Int, charging: Boolean, batteryTempC: Double, thermalStatus: Int, memAvailMb: Long): String {
        val notes = ArrayList<String>()
        if (batteryTempC >= 45.0) notes.add("电池温度 ${"%.1f".format(batteryTempC)}℃ 偏高")
        if (thermalStatus >= 4) notes.add("系统热等级 $thermalStatus 过高")
        if (batteryPercent <= 15 && !charging) notes.add("电量低且未充电")
        if (memAvailMb in 1..220) notes.add("可用内存 ${memAvailMb}MB 偏低")
        return if (notes.isEmpty()) "电池/温度正常" else notes.joinToString("；")
    }
}

data class GeoPoint(val latitude: Double, val longitude: Double) {
    fun valid(): Boolean = latitude in -90.0..90.0 && longitude in -180.0..180.0
}

enum class GeofenceTransition { ENTER, EXIT, STAY_INSIDE, STAY_OUTSIDE, INVALID }

class GeofenceEvaluator(
    private val center: GeoPoint,
    private val radiusMeters: Double
) {
    private var inside: Boolean? = null

    init {
        require(radiusMeters in 50.0..50_000.0) { "围栏半径需在 50m-50km" }
    }

    fun distanceMeters(point: GeoPoint): Double {
        val r = 6_371_000.0
        val lat1 = Math.toRadians(center.latitude)
        val lat2 = Math.toRadians(point.latitude)
        val dLat = Math.toRadians(point.latitude - center.latitude)
        val dLon = Math.toRadians(point.longitude - center.longitude)
        val a = kotlin.math.sin(dLat / 2) * kotlin.math.sin(dLat / 2) +
            kotlin.math.cos(lat1) * kotlin.math.cos(lat2) * kotlin.math.sin(dLon / 2) * kotlin.math.sin(dLon / 2)
        return 2 * r * kotlin.math.atan2(kotlin.math.sqrt(a), kotlin.math.sqrt(1 - a))
    }

    fun evaluate(point: GeoPoint): GeofenceTransition {
        if (!center.valid() || !point.valid()) return GeofenceTransition.INVALID
        val nowInside = distanceMeters(point) <= radiusMeters
        val previous = inside
        inside = nowInside
        return when {
            previous == null -> if (nowInside) GeofenceTransition.STAY_INSIDE else GeofenceTransition.STAY_OUTSIDE
            !previous && nowInside -> GeofenceTransition.ENTER
            previous && !nowInside -> GeofenceTransition.EXIT
            nowInside -> GeofenceTransition.STAY_INSIDE
            else -> GeofenceTransition.STAY_OUTSIDE
        }
    }
}

data class NdefRecordData(val tnf: Short = 0, val type: String = "", val payloadHex: String = "")
data class NfcTagEvent(val uidHex: String = "", val records: List<NdefRecordData> = emptyList(), val text: String = "", val uri: String = "")

object NfcTagParser {
    fun parse(uidBytes: ByteArray?, records: List<NdefRecordData>): NfcTagEvent {
        val uid = uidBytes?.takeIf { it.isNotEmpty() }?.joinToString("") { "%02X".format(it) }.orEmpty()
        var text = ""
        var uri = ""
        for (r in records) {
            val type = r.type
            val payload = hexToBytes(r.payloadHex)
            if (type.equals("T", true) || type.equals("text/plain", true)) {
                // NDEF 文本记录：首字节状态 + 语言码长度 + 文本
                if (payload.isNotEmpty()) {
                    val status = payload[0].toInt() and 0xFF
                    val langLen = status and 0x3F
                    if (payload.size > 1 + langLen) {
                        text = String(payload, 1 + langLen, payload.size - 1 - langLen, Charsets.UTF_8)
                    }
                }
            } else if (type.equals("U", true)) {
                if (payload.isNotEmpty()) {
                    val prefixCode = (payload[0].toInt() and 0xFF).coerceAtMost(0x24)
                    val prefixes = arrayOf("", "http://www.", "https://www.", "http://", "https://", "tel:", "mailto:")
                    val prefix = prefixes.getOrElse(prefixCode) { "" }
                    uri = prefix + String(payload, 1, payload.size - 1, Charsets.UTF_8)
                }
            }
        }
        return NfcTagEvent(uid, records, text.trim(), uri.trim())
    }

    fun hexToBytes(hex: String): ByteArray {
        val clean = hex.trim().replace(" ", "").replace(":", "")
        if (clean.length % 2 != 0 || clean.any { it !in "0123456789abcdefABCDEF" }) return ByteArray(0)
        return ByteArray(clean.length / 2) { i ->
            clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }
}

/**
 * 原生五脏六腑适配器：统一注册 SensorManager、红外、NFC、定位、电池热管理。
 * 所有能力先检测权限/硬件，不支持时返回 UNSUPPORTED / NEEDS_PERMISSION，绝不假装成功。
 */
class NativeSensorAndHardwareHub(private val context: Context? = null) : SensorEventListener {

    @Volatile var lastShakeAt: Long = 0L
        private set
    val gyroPose = GyroPose()
    @Volatile var lastLightLux: Float = -1f
        private set
    @Volatile var near: Boolean = false
        private set
    @Volatile var stepCount: Long = -1L
        private set
    @Volatile var lastBatteryPercent: Int = -1
        private set
    @Volatile var lastBatteryTempC: Double = Double.NaN
        private set
    @Volatile var lastThermalStatus: Int = 0
        private set
    @Volatile var lastIrTransmitOk: Boolean? = null
        private set
    @Volatile var lastIrMessage: String = "尚未发射红外"
        private set

    private val shakeDetector = ShakeDetector()
    private var sensorManager: SensorManager? = null
    private var lastGyroAt = 0L
    private val registered = HashSet<Int>()
    private val shakedListeners = ArrayList<() -> Unit>()

    fun onShake(listener: () -> Unit) {
        shakedListeners.add(listener)
    }

    private fun hasPermission(permission: String): Boolean {
        val ctx = context ?: return false
        return ContextCompat.checkSelfPermission(ctx, permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun sensor(type: Int): Sensor? = sensorManager?.getDefaultSensor(type)

    fun startSensors() {
        val ctx = context ?: return
        val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return
        sensorManager = sm
        registered.clear()
        val types = listOf(
            Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_GYROSCOPE, Sensor.TYPE_LIGHT,
            Sensor.TYPE_PROXIMITY, Sensor.TYPE_STEP_COUNTER
        )
        for (type in types) {
            if (type == Sensor.TYPE_STEP_COUNTER && !hasPermission(Manifest.permission.ACTIVITY_RECOGNITION)) continue
            val s = sm.getDefaultSensor(type) ?: continue
            val delay = if (type == Sensor.TYPE_ACCELEROMETER || type == Sensor.TYPE_GYROSCOPE) SensorManager.SENSOR_DELAY_UI else SensorManager.SENSOR_DELAY_NORMAL
            if (sm.registerListener(this, s, delay)) registered.add(type)
        }
    }

    fun stopSensors() {
        sensorManager?.unregisterListener(this)
        registered.clear()
    }

    override fun onSensorChanged(event: SensorEvent?) {
        val e = event ?: return
        val v = e.values
        when (e.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> {
                if (v.size >= 3 && shakeDetector.feed(v[0], v[1], v[2], e.timestamp / 1_000_000L)) {
                    lastShakeAt = System.currentTimeMillis()
                    shakedListeners.forEach { kotlin.runCatching { it() } }
                }
            }
            Sensor.TYPE_GYROSCOPE -> {
                if (v.size >= 2) {
                    val now = e.timestamp / 1_000_000_000.0
                    val dt = if (lastGyroAt == 0L) 0f else (now - lastGyroAt / 1_000_000_000.0).toFloat()
                    lastGyroAt = e.timestamp
                    gyroPose.integrate(v[0], v[1], dt.coerceIn(0f, 0.1f))
                }
            }
            Sensor.TYPE_LIGHT -> if (v.isNotEmpty()) lastLightLux = v[0]
            Sensor.TYPE_PROXIMITY -> if (v.isNotEmpty()) near = SensorRules.isNear(v[0])
            Sensor.TYPE_STEP_COUNTER -> if (v.isNotEmpty()) stepCount = v[0].toLong()
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    fun sensorStatuses(): List<HardwareStatus> = listOf(
        sensorStatus(HardwareKind.ACCELEROMETER, Sensor.TYPE_ACCELEROMETER, false),
        sensorStatus(HardwareKind.GYROSCOPE, Sensor.TYPE_GYROSCOPE, false),
        sensorStatus(HardwareKind.LIGHT, Sensor.TYPE_LIGHT, false),
        sensorStatus(HardwareKind.PROXIMITY, Sensor.TYPE_PROXIMITY, false),
        sensorStatus(HardwareKind.STEP_COUNTER, Sensor.TYPE_STEP_COUNTER, true)
    )

    private fun sensorStatus(kind: HardwareKind, type: Int, needsActivity: Boolean): HardwareStatus {
        if (needsActivity && context != null && !hasPermission(Manifest.permission.ACTIVITY_RECOGNITION)) {
            return HardwareStatus(kind, HardwareState.NEEDS_PERMISSION, "需要 ACTIVITY_RECOGNITION 权限")
        }
        val s = sensor(type)
        return when {
            context == null -> HardwareStatus(kind, HardwareState.DEGRADED, "未绑定 Context，仅纯规则可用")
            s == null -> HardwareStatus(kind, HardwareState.UNSUPPORTED, "本机没有${kind.label}硬件")
            type in registered -> HardwareStatus(kind, HardwareState.READY, "已注册 ${s.name}")
            else -> HardwareStatus(kind, HardwareState.DEGRADED, "检测到硬件但尚未注册监听")
        }
    }

    fun irStatus(): HardwareStatus {
        val ctx = context ?: return HardwareStatus(HardwareKind.INFRARED, HardwareState.DEGRADED, "未绑定 Context")
        val ir = ctx.getSystemService(Context.CONSUMER_IR_SERVICE) as? ConsumerIrManager
            ?: return HardwareStatus(HardwareKind.INFRARED, HardwareState.UNSUPPORTED, "系统无 ConsumerIrManager")
        if (!ir.hasIrEmitter()) {
            return HardwareStatus(HardwareKind.INFRARED, HardwareState.UNSUPPORTED, "本机无红外发射头，已优雅降级")
        }
        val range = runCatching { ir.carrierFrequencies }.getOrNull()
        val desc = range?.joinToString("; ") { "${it.minFrequency}~${it.maxFrequency}Hz" }.orEmpty()
        return HardwareStatus(HardwareKind.INFRARED, HardwareState.READY, "红外发射头可用 $desc；支持 20k-60kHz 原始码与标准协议")
    }

    fun nfcStatus(): HardwareStatus {
        val ctx = context ?: return HardwareStatus(HardwareKind.NFC, HardwareState.DEGRADED, "未绑定 Context")
        val adapter = NfcAdapter.getDefaultAdapter(ctx)
            ?: return HardwareStatus(HardwareKind.NFC, HardwareState.UNSUPPORTED, "本机无 NFC 硬件")
        return HardwareStatus(
            HardwareKind.NFC,
            if (adapter.isEnabled) HardwareState.READY else HardwareState.DEGRADED,
            if (adapter.isEnabled) "NFC 已开启，等待贴卡触发自动化" else "NFC 硬件存在但系统 NFC 未开启"
        )
    }

    fun locationStatus(): HardwareStatus {
        val ctx = context ?: return HardwareStatus(HardwareKind.LOCATION, HardwareState.DEGRADED, "未绑定 Context")
        val fine = hasPermission(Manifest.permission.ACCESS_FINE_LOCATION) || hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
        if (!fine) return HardwareStatus(HardwareKind.LOCATION, HardwareState.NEEDS_PERMISSION, "需要定位权限")
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return HardwareStatus(HardwareKind.LOCATION, HardwareState.UNSUPPORTED, "系统无 LocationManager")
        val enabled = lm.isProviderEnabled(LocationManager.GPS_PROVIDER) || lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        return HardwareStatus(
            HardwareKind.LOCATION,
            if (enabled) HardwareState.READY else HardwareState.DEGRADED,
            if (enabled) "GPS/网络定位可用" else "系统定位服务未开启"
        )
    }

    fun lastLocation(): Location? {
        val ctx = context ?: return null
        if (!(hasPermission(Manifest.permission.ACCESS_FINE_LOCATION) || hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION))) return null
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        return runCatching { lm.getLastKnownLocation(LocationManager.GPS_PROVIDER) ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER) }.getOrNull()
    }

    fun batteryStatus(): HardwareStatus {
        val ctx = context ?: return HardwareStatus(HardwareKind.BATTERY_THERMAL, HardwareState.DEGRADED, "未绑定 Context")
        val sticky = runCatching { ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }.getOrNull()
        val level = sticky?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val tempRaw = sticky?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        val temp = if (tempRaw == Int.MIN_VALUE) Double.NaN else tempRaw / 10.0
        val status = sticky?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val thermal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            (ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.currentThermalStatus ?: 0
        } else 0
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
        val mi = android.app.ActivityManager.MemoryInfo()
        runCatching { am?.getMemoryInfo(mi) }
        val memMb = mi.availMem / (1024 * 1024)
        lastBatteryPercent = level
        lastBatteryTempC = temp
        lastThermalStatus = thermal
        val state = ThermalGuard.state(level.coerceAtLeast(0), charging, if (temp.isNaN()) 0.0 else temp, thermal, memMb)
        return HardwareStatus(HardwareKind.BATTERY_THERMAL, state, ThermalGuard.note(level.coerceAtLeast(0), charging, if (temp.isNaN()) 0.0 else temp, thermal, memMb))
    }

    /**
     * 真实发射红外：无发射头/权限/参数错误全部返回 false 与真实原因，绝不返回假成功。
     */
    fun transmitIr(frame: IrFrame): Pair<Boolean, String> {
        if (!frame.valid) {
            lastIrTransmitOk = false
            lastIrMessage = "红外参数无效（频率需 20k-60kHz、脉冲非空且非负）"
            return false to lastIrMessage
        }
        val ctx = context ?: run {
            lastIrTransmitOk = false
            lastIrMessage = "未绑定 Context，无法调用系统红外发射"
            return false to lastIrMessage
        }
        if (ctx.checkSelfPermission(Manifest.permission.TRANSMIT_IR) != PackageManager.PERMISSION_GRANTED) {
            lastIrTransmitOk = false
            lastIrMessage = "缺少 TRANSMIT_IR 权限"
            return false to lastIrMessage
        }
        val ir = ctx.getSystemService(Context.CONSUMER_IR_SERVICE) as? ConsumerIrManager
            ?: run {
                lastIrTransmitOk = false
                lastIrMessage = "设备不支持红外（无 ConsumerIrManager）"
                return false to lastIrMessage
            }
        if (!ir.hasIrEmitter()) {
            lastIrTransmitOk = false
            lastIrMessage = "设备无红外发射头，已降级为 UNSUPPORTED"
            return false to lastIrMessage
        }
        return try {
            ir.transmit(frame.frequencyHz, frame.pattern)
            lastIrTransmitOk = true
            lastIrMessage = "已发射 ${frame.protocol.label} ${frame.frequencyHz}Hz ${frame.pattern.size} 段"
            true to lastIrMessage
        } catch (e: SecurityException) {
            lastIrTransmitOk = false
            lastIrMessage = "红外发射权限被拒绝：${e.message}"
            false to lastIrMessage
        } catch (e: Exception) {
            lastIrTransmitOk = false
            lastIrMessage = "红外发射失败：${e.message}"
            false to lastIrMessage
        }
    }

    fun transmitPreset(preset: IrPreset): Pair<Boolean, String> {
        val frame = IrEncoder.encodePreset(preset).getOrElse {
            return false to "红外码编码失败：${it.message}"
        }
        return transmitIr(frame)
    }

    fun transmitRaw(frequencyHz: Int, pattern: IntArray): Pair<Boolean, String> {
        val frame = IrEncoder.raw(frequencyHz, pattern).getOrElse {
            return false to "原始红外码无效：${it.message}"
        }
        return transmitIr(frame)
    }

    fun readNfcTag(tag: Tag?): NfcTagEvent? {
        val t = tag ?: return null
        val uid = t.id
        val records = ArrayList<NdefRecordData>()
        val ndef = runCatching { android.nfc.tech.Ndef.get(t)?.ndefMessage?.records }.getOrNull().orEmpty()
        for (r in ndef) {
            records.add(NdefRecordData(r.tnf, String(r.type, Charsets.US_ASCII), r.payload.joinToString("") { "%02X".format(it) }))
        }
        return NfcTagParser.parse(uid, records)
    }

    fun allStatuses(): List<HardwareStatus> =
        sensorStatuses() + listOf(irStatus(), nfcStatus(), locationStatus(), batteryStatus())
}
