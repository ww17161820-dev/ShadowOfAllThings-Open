package com.shadow.allthings.sensing

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.util.Log
import com.shadow.allthings.bus.NerveBus
import com.shadow.allthings.core.CapabilityGuard
import com.shadow.allthings.link.HaEntity
import com.shadow.allthings.link.RosbridgeClient
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicInteger

/**
 * 第 32 卡 Android 运行载体：
 * - 鼻子：注册 SensorManager 环境传感器 + 电池温度广播 + MQTT/HA 气体/空气传感联动告警；
 * - 翅膀：MAVLink UDP 心跳/指令与 ROS2 rosbridge Twist 下发；
 * - 血液：动态计算并暴露算力/抽帧策略，随电池温度与热等级实时变化。
 */
object EnvOmniHub {

    private const val TAG = "EnvOmniHub"

    @Volatile
    var running: Boolean = false
        private set

    @Volatile
    var lastReading: EnvReading = EnvReading()
        private set

    @Volatile
    var lastAssessment: EnvAssessment = EnvAssessment(EnvRisk.NORMAL, emptyList(), "尚未采样")
        private set

    @Volatile
    var lastBloodPolicy: BloodPolicy = BloodPolicy(3, 80L, true, "未初始化")
        private set

    @Volatile
    var lastAlert: String = ""
        private set

    @Volatile
    private var lastAlertAt: Long = 0L

    private var sensorManager: SensorManager? = null
    private var batteryReceiver: BroadcastReceiver? = null
    private val mavSeq = AtomicInteger(0)
    private val ros = RosbridgeClient()

    val registeredSensors: MutableList<String> = java.util.Collections.synchronizedList(ArrayList())

    private val listener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent?) {
            event ?: return
            val v = event.values?.firstOrNull()?.toDouble() ?: return
            val updated = when (event.sensor.type) {
                Sensor.TYPE_AMBIENT_TEMPERATURE -> lastReading.copy(temperatureC = v)
                Sensor.TYPE_RELATIVE_HUMIDITY -> lastReading.copy(humidity = v)
                Sensor.TYPE_PRESSURE -> lastReading.copy(pressureHpa = v)
                Sensor.TYPE_LIGHT -> lastReading.copy(lightLux = v)
                else -> lastReading
            }
            applyReading(updated)
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    fun start(context: Context) {
        if (!CapabilityGuard.isOn("env_omni")) return
        if (running) return
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("EnvOmniHub") {
            val app = context.applicationContext
            val sm = app.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
            sensorManager = sm
            registeredSensors.clear()
            if (sm != null) {
                val types = listOf(
                    Sensor.TYPE_AMBIENT_TEMPERATURE,
                    Sensor.TYPE_RELATIVE_HUMIDITY,
                    Sensor.TYPE_PRESSURE,
                    Sensor.TYPE_LIGHT
                )
                for (type in types) {
                    val sensor = sm.getDefaultSensor(type) ?: continue
                    if (sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL)) {
                        registeredSensors.add(sensor.name)
                    }
                }
            }
            val recv = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    val tempRaw = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
                    val temp = if (tempRaw == Int.MIN_VALUE) null else tempRaw / 10.0
                    val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
                    val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
                    updateBloodPolicy(app, level.takeIf { it in 0..100 }, temp, status, BatteryManager.BATTERY_STATUS_CHARGING)
                    if (temp != null) applyReading(lastReading.copy(batteryTempC = temp))
                }
            }
            app.registerReceiver(recv, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            batteryReceiver = recv
            running = true
            updateBloodPolicy(app)
        }.onFailure {
            Log.w(TAG, "EnvOmni 启动失败", it)
            running = false
        }
    }

    fun stop() {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("EnvOmniHub") { sensorManager?.unregisterListener(listener) }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("EnvOmniHub") {
            val app = com.shadow.allthings.core.AppGraph.appContextOrNull()
            val recv = batteryReceiver
            if (app != null && recv != null) app.unregisterReceiver(recv)
        }
        sensorManager = null
        batteryReceiver = null
        registeredSensors.clear()
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("EnvOmniHub") { ros.disconnect() }
        running = false
    }

    fun currentBloodPolicy(context: Context? = null): BloodPolicy {
        val ctx = context ?: com.shadow.allthings.core.AppGraph.appContextOrNull() ?: return lastBloodPolicy
        updateBloodPolicy(ctx.applicationContext)
        return lastBloodPolicy
    }

    private fun updateBloodPolicy(
        context: Context,
        overridePercent: Int? = null,
        batteryTempC: Double? = null,
        status: Int? = null,
        chargingState: Int = BatteryManager.BATTERY_STATUS_CHARGING
    ) {
        val battery = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val percent = overridePercent ?: battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: 100
        val sticky = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("EnvOmniHub") {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val temp = batteryTempC ?: sticky?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            ?.takeIf { it != Int.MIN_VALUE }?.div(10.0)
        val st = status ?: sticky?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = st == chargingState || st == BatteryManager.BATTERY_STATUS_FULL
        val thermal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.currentThermalStatus ?: 0
        } else 0
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val info = ActivityManager.MemoryInfo()
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("EnvOmniHub") { am?.getMemoryInfo(info) }
        val availMb = info.availMem / (1024 * 1024)
        lastBloodPolicy = BloodScheduler.policy(percent.coerceIn(0, 100), temp, thermal, availMb, charging)
        if (temp != null) lastReading = lastReading.copy(batteryTempC = temp)
    }

    private fun applyReading(reading: EnvReading) {
        lastReading = reading
        val assessment = EnvRiskEvaluator.evaluate(reading)
        lastAssessment = assessment
        if (assessment.risk != EnvRisk.NORMAL) {
            val now = System.currentTimeMillis()
            if (assessment.risk == EnvRisk.DANGER || now - lastAlertAt > 30_000L) {
                lastAlertAt = now
                lastAlert = assessment.alert
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("EnvOmniHub") {
                    NerveBus.emit(
                        NerveBus.Kind.SYSTEM,
                        "全维环境感知",
                        assessment.alert
                    )
                }
            }
        }
    }

    fun observeHa(entities: List<HaEntity>) {
        if (!CapabilityGuard.isOn("env_omni")) return
        var r = lastReading
        for (e in entities) {
            val key = (e.entityId + " " + e.name).lowercase()
            val v = e.state.toDoubleOrNull() ?: continue
            when {
                key.contains("gas") || key.contains("smoke") || key.contains("co2") ||
                    key.contains("燃气") || key.contains("烟雾") || key.contains("空气") ||
                    key.contains("甲醛") -> r = r.copy(gasPpm = v)
                key.contains("temp") || key.contains("温度") -> r = r.copy(temperatureC = normalizeTemp(v, e.unit))
                key.contains("humid") || key.contains("湿度") -> r = r.copy(humidity = v)
                key.contains("pressure") || key.contains("气压") -> r = r.copy(pressureHpa = v)
            }
        }
        if (r != lastReading) applyReading(r)
    }

    fun observeMqtt(topic: String, payload: String) {
        if (!CapabilityGuard.isOn("env_omni")) return
        val key = topic.lowercase()
        val raw = payload.trim()
        val value = raw.toDoubleOrNull() ?: com.shadow.allthings.diagnostics.ErrorCenter.runCatching("EnvOmniHub") {
            JSONObject(raw).optDouble("value", Double.NaN).takeIf { !it.isNaN() }
        }.getOrNull() ?: return
        val r = when {
            key.contains("gas") || key.contains("co2") || key.contains("smoke") ||
                key.contains("燃气") || key.contains("烟雾") || key.contains("air") -> lastReading.copy(gasPpm = value)
            key.contains("temp") || key.contains("温度") -> lastReading.copy(temperatureC = value)
            key.contains("humid") || key.contains("湿度") -> lastReading.copy(humidity = value)
            key.contains("pressure") || key.contains("气压") -> lastReading.copy(pressureHpa = value)
            else -> return
        }
        applyReading(r)
    }

    private fun normalizeTemp(v: Double, unit: String): Double {
        val u = unit.lowercase()
        return if (u.contains("f")) (v - 32.0) * 5.0 / 9.0 else if (v > 150.0) v / 10.0 else v
    }

    fun sendMavlinkHeartbeat(host: String, port: Int = 14550, sysId: Int = 1): Pair<Boolean, String> {
        if (!CapabilityGuard.isOn("env_omni")) return false to "全维环境感知能力卡已关闭"
        val frame = MavlinkCodec.heartbeat(seq = mavSeq.getAndIncrement() and 0xFF, sysId = sysId)
        val parsed = MavlinkCodec.parse(frame)
        if (parsed == null || !parsed.crcOk) return false to "MAVLink 帧自检失败"
        return MavlinkBridge.sendUdp(host, port, frame)
    }

    fun connectRos2(url: String): Result<String> = ros.connect(url)

    fun sendRos2Twist(topic: String, linearX: Double, angularZ: Double): Result<String> {
        if (!CapabilityGuard.isOn("env_omni")) {
            return Result.failure(IllegalStateException("全维环境感知能力卡已关闭"))
        }
        val msg = RosbridgeClient.parseMessage(MavlinkBridge.twistMessage(linearX, angularZ))
            ?: return Result.failure(IllegalStateException("Twist JSON 构造失败"))
        return ros.publish(topic, msg)
    }

    fun snapshotLine(): String =
        "环境感知${if (running) "运行中" else "未启动"}；传感器 ${registeredSensors.size} 个；" +
            "${lastAssessment.label()}；${lastBloodPolicy.note}"

    fun resetForTest() {
        lastReading = EnvReading()
        lastAssessment = EnvAssessment(EnvRisk.NORMAL, emptyList(), "已重置")
        lastAlert = ""
        lastAlertAt = 0L
    }
}
