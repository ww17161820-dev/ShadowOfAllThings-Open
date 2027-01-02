package com.shadow.allthings.link

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import com.shadow.allthings.core.ShadowRuntime
import com.shadow.allthings.core.runtimeFrom
import com.shadow.allthings.core.CapabilityGuard
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * 传感器暗语真实监听器：
 * - 连续 3 次甩动（2.5 秒内）→ 触发「断网暗语」
 * - 屏幕扣下（Z 轴持续小于 -8 且稳定 1.2 秒）→ 触发「私有模式暗语」
 * 只停止本 App 的网络与进入私有模式，不碰系统全局网络开关。
 */
object SensorWhisperHub : SensorEventListener {

    @Volatile var running: Boolean = false
        private set
    @Volatile var lastDecoded: String = ""
        private set
    @Volatile var lastTrigger: String = ""
        private set

    /** 由 start(context) 绑定的注入运行时（传感器回调无 Context 可用）。 */
    @Volatile private var runtime: ShadowRuntime? = null
    private var manager: SensorManager? = null
    private var lastShakeAt = 0L
    private var shakeCount = 0
    private var faceDownSince = 0L
    private var lastZ = 0f

    fun start(context: Context) {
        if (running || !CapabilityGuard.isOn("sensor_whisper")) return
        runtime = runtimeFrom(context.applicationContext)
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return
        val accel = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SensorWhisperHub") {
            sm.registerListener(this, accel, SensorManager.SENSOR_DELAY_UI)
            manager = sm
            running = true
        }
    }

    fun stop() {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SensorWhisperHub") { manager?.unregisterListener(this) }
        manager = null
        running = false
        shakeCount = 0
        faceDownSince = 0L
    }

    override fun onSensorChanged(event: SensorEvent?) {
        val e = event ?: return
        if (e.sensor.type != Sensor.TYPE_ACCELEROMETER) return
        if (!CapabilityGuard.isOn("sensor_whisper")) return
        val x = e.values[0]; val y = e.values[1]; val z = e.values[2]
        lastZ = z
        val magnitude = sqrt(x * x + y * y + z * z)
        val now = SystemClock.elapsedRealtime()
        // 甩动：线性加速度幅值 > 13 m/s^2，600ms 去抖
        if (magnitude > 13f && now - lastShakeAt > 600) {
            lastShakeAt = now
            shakeCount++
            if (shakeCount >= 3) {
                shakeCount = 0
                lastDecoded = "断网"
                trigger("断网")
            }
        } else if (now - lastShakeAt > 2500) {
            shakeCount = 0
        }
        // 扣屏：Z 轴朝下小于 -8，持续 1.2s
        if (z < -8f && abs(x) < 3f && abs(y) < 3f) {
            if (faceDownSince == 0L) faceDownSince = now
            else if (now - faceDownSince > 1200) {
                faceDownSince = 0L
                lastDecoded = "私有"
                trigger("私有")
            }
        } else {
            faceDownSince = 0L
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    /** 供探针/设置页直接下发的暗语入口。 */
    fun trigger(kind: String) {
        if (!CapabilityGuard.isOn("sensor_whisper")) return
        val rt = runtime ?: return
        lastTrigger = kind
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SensorWhisperHub") {
            val settings = rt.settings
            settings.privateMode = true
            if (kind == "断网" || kind == "私有") {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SensorWhisperHub") { rt.a2a?.stop() }
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SensorWhisperHub") { rt.lanShare?.stop() }
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SensorWhisperHub") { com.shadow.allthings.mcp.McpServer.stop() }
            }
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SensorWhisperHub") {
                rt.memory.audit("传感器暗语", "触发 $kind：已进入私有模式并停止本 App 网络")
            }
        }
    }

    fun resetPrivate(context: Context, runtime: ShadowRuntime) {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("SensorWhisperHub") {
            runtime.settings.privateMode = false
            runtime.lanShare?.start(context)
            runtime.a2a?.start()
        }
        lastTrigger = ""
    }

    /** 立即测试用：编码/解码 + 确认监听器已真实注册。 */
    fun selfTest(): Pair<Boolean, String> {
        if (!CapabilityGuard.isOn("sensor_whisper")) return false to "传感器暗语能力卡已关闭"
        val msg = "shadow"
        val encoded = SensorWhisper.encode(msg)
        val decoded = SensorWhisper.decode(encoded)
        val ok = running && decoded == msg
        return ok to if (ok) "SensorManager 已监听加速度计；编解码「$msg」成功"
        else if (!running) "加速度计未注册（设备无传感器或未授权）"
        else "编解码失败"
    }
}
