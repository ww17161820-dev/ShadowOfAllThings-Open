package com.shadow.allthings.automation

/**
 * v5.2 P4：多指并发触控仲裁器。
 *
 * 大型 3D 游戏里「左手推摇杆、右手拉视角、同时开火放技能」必须真正并发，
 * 不是伪并发地轮流执行。这里给每个操控通道绑定固定 pointerId：
 *  · 通道之间永不抢同一个指位，因此不存在「一开火摇杆就断」的冲突；
 *  · 容量上限 10 指，超出直接拒绝并回传原因，绝不假装按下；
 *  · 每条占用都有 TTL，手势结束后自动回收，避免指位泄漏导致后续点按失效。
 */
enum class TouchChannel(
    val label: String,
    val pointerId: Int,
    val priority: Int,
    val continuous: Boolean
) {
    LEFT_STICK("左摇杆", 0, 3, true),
    RIGHT_LOOK("右视角", 1, 3, true),
    FIRE("开火", 2, 4, false),
    SKILL_A("技能 A", 3, 2, false),
    SKILL_B("技能 B", 4, 2, false),
    WORLD_PINCH("双指缩放", 5, 1, true);

    companion object {
        const val MAX_POINTERS = 10
    }
}

data class ChannelLease(
    val channel: TouchChannel,
    val pointerId: Int,
    val acquiredAtMs: Long,
    val ttlMs: Long
) {
    fun expired(now: Long): Boolean = ttlMs > 0L && now - acquiredAtMs > ttlMs
}

data class ArbiterSnapshot(
    val active: List<TouchChannel>,
    val freePointers: Int,
    val rejected: Long,
    val expired: Long
) {
    fun summary(): String =
        "触控仲裁：占用 ${active.size} 指（${active.joinToString("、") { it.label }}）｜空闲 $freePointers" +
            "｜拒绝 $rejected｜过期回收 $expired"
}

class MultiPointerArbiter(private val capacity: Int = TouchChannel.MAX_POINTERS) {

    private val lock = Any()
    private val leases = LinkedHashMap<TouchChannel, ChannelLease>()
    private var rejected = 0L
    private var expired = 0L

    /** 申请一个通道的指位；已持有则原样返回（幂等），容量满则返回 null。 */
    fun acquire(channel: TouchChannel, now: Long, ttlMs: Long = 30_000L): ChannelLease? {
        synchronized(lock) {
            reap(now)
            leases[channel]?.let { return it }
            if (leases.size >= capacity.coerceAtMost(TouchChannel.MAX_POINTERS)) {
                rejected++
                return null
            }
            val lease = ChannelLease(channel, channel.pointerId, now, ttlMs)
            leases[channel] = lease
            return lease
        }
    }

    fun release(channel: TouchChannel) {
        synchronized(lock) { leases.remove(channel) }
    }

    fun releaseAll() {
        synchronized(lock) { leases.clear() }
    }

    fun active(): List<TouchChannel> = synchronized(lock) { leases.keys.toList() }

    fun leaseOf(channel: TouchChannel): ChannelLease? = synchronized(lock) { leases[channel] }

    fun snapshot(now: Long = System.currentTimeMillis()): ArbiterSnapshot = synchronized(lock) {
        reap(now)
        ArbiterSnapshot(
            active = leases.keys.toList(),
            freePointers = (capacity.coerceAtMost(TouchChannel.MAX_POINTERS) - leases.size).coerceAtLeast(0),
            rejected = rejected,
            expired = expired
        )
    }

    /**
     * 请求一组通道同时生效：按优先级从高到低授予，超容量者被裁掉。
     * 返回实际授予的通道（顺序即下发顺序），调用方可据此如实汇报。
     */
    fun grant(requested: Collection<TouchChannel>, now: Long): List<TouchChannel> {
        val granted = ArrayList<TouchChannel>()
        requested.sortedByDescending { it.priority }.forEach { channel ->
            if (acquire(channel, now) != null) granted.add(channel)
        }
        return granted
    }

    private fun reap(now: Long) {
        val iterator = leases.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.value.expired(now) && !entry.value.channel.continuous) {
                iterator.remove()
                expired++
            }
        }
    }
}
