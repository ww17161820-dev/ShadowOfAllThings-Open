package com.shadow.allthings.sensing

import com.shadow.allthings.core.CapabilityGuard
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 第 32 卡：全维环境感知与无人机/工业总线扩展（鼻子 + 翅膀 + 血液）。
 *
 * 鼻子：手机环境传感器 + MQTT/Home Assistant 空气/气体传感联动告警；
 * 翅膀：MAVLink v1 真实帧编解码/UDP 下发 + ROS2 rosbridge Twist 适配；
 * 血液：依据电池温度/热等级/可用内存动态计算算力策略，并按时间与充电状态给出习惯建议。
 */
enum class EnvRisk { NORMAL, WARN, DANGER }

data class EnvReading(
    val temperatureC: Double? = null,
    val humidity: Double? = null,
    val gasPpm: Double? = null,
    val pressureHpa: Double? = null,
    val lightLux: Double? = null,
    val batteryTempC: Double? = null
)

data class EnvAssessment(val risk: EnvRisk, val reasons: List<String>, val alert: String) {
    fun label(): String = when (risk) {
        EnvRisk.NORMAL -> "正常"
        EnvRisk.WARN -> "预警"
        EnvRisk.DANGER -> "危险"
    }
}

object EnvRiskEvaluator {

    fun evaluate(r: EnvReading): EnvAssessment {
        val danger = ArrayList<String>()
        val warn = ArrayList<String>()
        r.gasPpm?.let {
            if (it >= 1_000.0) danger.add("可燃/有害气体浓度 ${fmt(it)}ppm 超危险阈值")
            else if (it >= 300.0) warn.add("气体浓度 ${fmt(it)}ppm 偏高")
        }
        r.temperatureC?.let {
            if (it >= 45.0) danger.add("环境温度 ${fmt(it)}°C 过高")
            else if (it >= 38.0 || it <= 0.0) warn.add("环境温度 ${fmt(it)}°C 异常")
        }
        r.humidity?.let {
            if (it >= 92.0 || it <= 8.0) warn.add("湿度 ${fmt(it)}% 极端")
        }
        r.pressureHpa?.let {
            if (it < 900.0) warn.add("气压 ${fmt(it)}hPa 偏低")
        }
        r.batteryTempC?.let {
            if (it >= 42.0) danger.add("电池温度 ${fmt(it)}°C 过高")
            else if (it >= 39.0) warn.add("电池温度 ${fmt(it)}°C 偏高")
        }
        val risk = when {
            danger.isNotEmpty() -> EnvRisk.DANGER
            warn.isNotEmpty() -> EnvRisk.WARN
            else -> EnvRisk.NORMAL
        }
        val reasons = danger + warn
        val alert = when (risk) {
            EnvRisk.NORMAL -> "环境指标正常"
            EnvRisk.WARN -> "环境预警：" + reasons.joinToString("；")
            EnvRisk.DANGER -> "环境危险告警：" + reasons.joinToString("；") + "，请立即处置"
        }
        return EnvAssessment(risk, reasons, alert)
    }

    private fun fmt(v: Double): String = "%.1f".format(v)
}

data class MavFrame(
    val seq: Int,
    val sysId: Int,
    val compId: Int,
    val msgId: Int,
    val payload: ByteArray,
    val crcOk: Boolean
)

/** MAVLink v1 帧编解码：真帧头、真 X.25 CRC 与真 crc_extra。 */
object MavlinkCodec {
    const val STX = 0xFE
    const val MSG_HEARTBEAT = 0
    const val MSG_COMMAND_LONG = 76

    fun crc16X25(bytes: ByteArray, extra: Int = 0): Int {
        var crc = 0xFFFF
        for (b in bytes) {
            var tmp = (b.toInt() and 0xFF) xor (crc and 0xFF)
            tmp = (tmp xor (tmp shl 4)) and 0xFF
            crc = ((crc shr 8) xor (tmp shl 8) xor (tmp shl 3) xor (tmp shr 4)) and 0xFFFF
        }
        var tmp = (extra and 0xFF) xor (crc and 0xFF)
        tmp = (tmp xor (tmp shl 4)) and 0xFF
        crc = ((crc shr 8) xor (tmp shl 8) xor (tmp shl 3) xor (tmp shr 4)) and 0xFFFF
        return crc and 0xFFFF
    }

    fun crcExtra(msgId: Int): Int = when (msgId) {
        MSG_HEARTBEAT -> 50
        MSG_COMMAND_LONG -> 152
        else -> 0
    }

    private fun frame(msgId: Int, payload: ByteArray, seq: Int, sysId: Int, compId: Int): ByteArray {
        val len = payload.size.coerceAtMost(255)
        val out = ByteArray(len + 8)
        out[0] = STX.toByte()
        out[1] = len.toByte()
        out[2] = (seq and 0xFF).toByte()
        out[3] = (sysId and 0xFF).toByte()
        out[4] = (compId and 0xFF).toByte()
        out[5] = (msgId and 0xFF).toByte()
        System.arraycopy(payload, 0, out, 6, len)
        val crcInput = out.copyOfRange(1, 6 + len)
        val crc = crc16X25(crcInput, crcExtra(msgId))
        out[6 + len] = (crc and 0xFF).toByte()
        out[7 + len] = ((crc shr 8) and 0xFF).toByte()
        return out
    }

    fun heartbeat(
        seq: Int = 0,
        sysId: Int = 1,
        compId: Int = 1,
        customMode: Int = 0,
        type: Int = 2,
        autopilot: Int = 8,
        baseMode: Int = 0,
        systemStatus: Int = 4,
        mavlinkVersion: Int = 3
    ): ByteArray {
        val bb = ByteBuffer.allocate(9).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(customMode)
        bb.put(type.toByte())
        bb.put(autopilot.toByte())
        bb.put(baseMode.toByte())
        bb.put(systemStatus.toByte())
        bb.put(mavlinkVersion.toByte())
        return frame(MSG_HEARTBEAT, bb.array(), seq, sysId, compId)
    }

    fun commandLong(
        command: Int,
        targetSystem: Int = 1,
        targetComponent: Int = 1,
        confirmation: Int = 0,
        param1: Float = 0f,
        param2: Float = 0f,
        param3: Float = 0f,
        param4: Float = 0f,
        param5: Float = 0f,
        param6: Float = 0f,
        param7: Float = 0f,
        seq: Int = 0,
        sysId: Int = 1,
        compId: Int = 1
    ): ByteArray {
        val bb = ByteBuffer.allocate(33).order(ByteOrder.LITTLE_ENDIAN)
        bb.putFloat(param1); bb.putFloat(param2); bb.putFloat(param3); bb.putFloat(param4)
        bb.putFloat(param5); bb.putFloat(param6); bb.putFloat(param7)
        bb.putShort((command and 0xFFFF).toShort())
        bb.put(targetSystem.toByte()); bb.put(targetComponent.toByte()); bb.put(confirmation.toByte())
        return frame(MSG_COMMAND_LONG, bb.array(), seq, sysId, compId)
    }

    fun parse(bytes: ByteArray): MavFrame? {
        if (bytes.size < 8) return null
        if ((bytes[0].toInt() and 0xFF) != STX) return null
        val len = bytes[1].toInt() and 0xFF
        if (bytes.size < len + 8) return null
        val seq = bytes[2].toInt() and 0xFF
        val sysId = bytes[3].toInt() and 0xFF
        val compId = bytes[4].toInt() and 0xFF
        val msgId = bytes[5].toInt() and 0xFF
        val payload = bytes.copyOfRange(6, 6 + len)
        val received = (bytes[6 + len].toInt() and 0xFF) or ((bytes[7 + len].toInt() and 0xFF) shl 8)
        val computed = crc16X25(bytes.copyOfRange(1, 6 + len), crcExtra(msgId))
        return MavFrame(seq, sysId, compId, msgId, payload, received == computed)
    }
}

object MavlinkBridge {
    fun sendUdp(host: String, port: Int, frame: ByteArray): Pair<Boolean, String> {
        if (!CapabilityGuard.isOn("env_omni")) return false to "全维环境感知能力卡已关闭"
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("EnvOmni") {
            DatagramSocket().use { socket ->
                val packet = DatagramPacket(frame, frame.size, InetAddress.getByName(host), port)
                socket.send(packet)
            }
            true to "MAVLink 帧已发送 $host:$port（${frame.size} 字节）"
        }.getOrElse { false to "MAVLink 发送失败：${it.message ?: it.javaClass.simpleName}" }
    }

    /** ROS2 rosbridge publish 的 Twist JSON 载荷（纯字符串便于 JVM 单测）。 */
    fun twistMessage(linearX: Double, angularZ: Double): String =
        """{"linear":{"x":${"%.3f".format(linearX)},"y":0.0,"z":0.0},"angular":{"x":0.0,"y":0.0,"z":${"%.3f".format(angularZ)}}}"""
}

data class BloodPolicy(val concurrency: Int, val frameIntervalMs: Long, val allowModel: Boolean, val note: String)

object BloodScheduler {
    fun policy(
        batteryPercent: Int,
        batteryTempC: Double?,
        thermalStatus: Int,
        availMemMb: Long,
        charging: Boolean
    ): BloodPolicy {
        val hot = (batteryTempC ?: 0.0) >= 40.0 || thermalStatus >= 3
        val warm = (batteryTempC ?: 0.0) >= 36.5 || thermalStatus >= 2
        val lowMem = availMemMb < 650
        val lowPower = !charging && batteryPercent <= 20
        return when {
            hot || lowMem || lowPower || thermalStatus >= 4 -> BloodPolicy(
                concurrency = 1, frameIntervalMs = 500L, allowModel = false,
                note = "血液调度：高温/低电/低内存，降为单路、抽帧 500ms、暂停端侧大模型"
            )
            warm || availMemMb < 1200 || (!charging && batteryPercent <= 35) -> BloodPolicy(
                concurrency = 2, frameIntervalMs = 180L, allowModel = true,
                note = "血液调度：温控/资源偏紧，并发降为 2、抽帧 180ms"
            )
            else -> BloodPolicy(
                concurrency = 3, frameIntervalMs = 80L, allowModel = true,
                note = "血液调度：温度与内存充足，并发 3、抽帧 80ms、端侧模型可用"
            )
        }.let { p ->
            if (batteryTempC != null) p else p
        }
    }
}

data class HabitInsight(val scene: String, val suggestion: String)

object HabitAdaptor {
    fun advise(hourOfDay: Int, charging: Boolean, batteryPercent: Int): HabitInsight {
        val h = hourOfDay.coerceIn(0, 23)
        val scene = when {
            h in 0..5 -> "深夜"
            h in 6..8 -> "早晨"
            h in 9..11 -> "上午工作"
            h in 12..13 -> "午间"
            h in 14..17 -> "下午工作"
            h in 18..21 -> "晚间"
            else -> "夜间"
        }
        val suggestion = when {
            h in 0..5 -> "深夜建议开启低打扰、亮度调低并减少自动联网"
            !charging && batteryPercent <= 20 -> "当前低电未充电，建议只保留核心提醒、关闭重负载自动化"
            charging && h in 0..5 -> "正在夜间充电，可安排备份与知识库整理"
            h in 6..8 -> "早晨适合查看日程、天气与通勤提醒"
            h in 9..17 -> "工作时段建议优先保持通知与跨端互联在线"
            else -> "晚间可切到夜间复盘与低蓝光模式"
        }
        return HabitInsight(scene, suggestion)
    }
}
