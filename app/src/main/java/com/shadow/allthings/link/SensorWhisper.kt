package com.shadow.allthings.link

/**
 * 传感器暗语：把短消息编码为加速度/陀螺仪脉冲序列，反向解码。
 * 事件码：3=起始，1=比特 0，2=比特 1，0=结束/分隔。
 */
object SensorWhisper {

    private const val START = 3
    private const val ZERO = 1
    private const val ONE = 2
    private const val END = 0

    fun encode(message: String): List<Int> {
        val bytes = message.toByteArray(Charsets.UTF_8)
        val out = ArrayList<Int>(3 + bytes.size * 8)
        out.add(START)
        for (b in bytes) {
            var bit = 7
            while (bit >= 0) {
                out.add(if (((b.toInt() shr bit) and 1) == 1) ONE else ZERO)
                bit--
            }
        }
        out.add(END)
        return out
    }

    fun decode(events: List<Int>): String {
        val startIdx = events.indexOf(START)
        if (startIdx < 0) return ""
        val bits = ArrayList<Int>()
        for (i in startIdx + 1 until events.size) {
            when (events[i]) {
                ONE -> bits.add(1)
                ZERO -> bits.add(0)
                END -> break
            }
        }
        if (bits.size % 8 != 0) return ""
        val bytes = ByteArray(bits.size / 8)
        for (i in bytes.indices) {
            var v = 0
            for (j in 0 until 8) v = (v shl 1) or bits[i * 8 + j]
            bytes[i] = v.toByte()
        }
        return String(bytes, Charsets.UTF_8)
    }

    fun checksum(message: String): Int {
        var sum = 0
        for (b in message.toByteArray(Charsets.UTF_8)) sum = (sum + (b.toInt() and 0xFF)) and 0xFF
        return sum
    }

    /** 从加速度采样序列中提取脉冲事件（超过阈值为 1 脉冲，连续脉冲合并）。 */
    fun eventsFromAccelerometer(samples: List<Float>, threshold: Float = 2.0f): List<Int> {
        val events = ArrayList<Int>()
        var i = 0
        while (i < samples.size) {
            if (samples[i] > threshold) {
                var count = 0
                while (i < samples.size && samples[i] > threshold) { count++; i++ }
                events.add(if (count >= 3) ONE else ZERO)
            } else i++
        }
        return events
    }
}
