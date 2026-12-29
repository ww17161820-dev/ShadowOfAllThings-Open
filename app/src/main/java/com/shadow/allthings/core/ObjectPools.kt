package com.shadow.allthings.core

import java.util.ArrayDeque
import java.util.LinkedHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

data class PoolSnapshot(
    val name: String,
    val hits: Long,
    val misses: Long,
    val retained: Int,
    val capacity: Int
) {
    fun summary(): String = "$name：复用 $hits｜新建 $misses｜在池 $retained/$capacity"
}

/**
 * v5.2 对象复用池：把高频创建的容器对象留在池里，减少 GC 抖动。
 * 只做「拿-还」，不做生命周期托管；池满后归还的对象直接丢弃交给 GC。
 */
class BufferPool<T : Any>(
    private val name: String,
    private val capacity: Int,
    private val factory: () -> T,
    private val reset: (T) -> Unit = {}
) {
    private val free = ConcurrentLinkedQueue<T>()
    private val retained = AtomicInteger(0)
    private val hits = AtomicLong(0)
    private val misses = AtomicLong(0)

    fun acquire(): T {
        val pooled = free.poll()
        if (pooled != null) {
            retained.decrementAndGet()
            hits.incrementAndGet()
            return pooled
        }
        misses.incrementAndGet()
        return factory()
    }

    fun release(item: T) {
        runCatching { reset(item) }
        if (retained.incrementAndGet() <= capacity) {
            free.offer(item)
        } else {
            retained.decrementAndGet()
        }
    }

    fun <R> use(block: (T) -> R): R {
        val item = acquire()
        try {
            return block(item)
        } finally {
            release(item)
        }
    }

    fun stats(): PoolSnapshot = PoolSnapshot(name, hits.get(), misses.get(), retained.get(), capacity)
}

/**
 * 按 2 的幂分桶的定长数组池：语音帧、视觉帧缓冲都在这里复用。
 * [maxPerBucket] 限制每个尺寸桶的滞留数量，防止大缓冲把运存吃满。
 */
class SizedPool<T : Any>(
    private val name: String,
    private val maxPerBucket: Int,
    private val minSize: Int,
    private val maxSize: Int,
    private val factory: (Int) -> T,
    private val sizeOf: (T) -> Int
) {
    private val lock = Any()
    private val buckets = HashMap<Int, ArrayDeque<T>>()
    private val hits = AtomicLong(0)
    private val misses = AtomicLong(0)
    private var retainedCount = 0

    fun acquire(minRequest: Int): T {
        val bucket = bucketFor(minRequest)
        synchronized(lock) {
            val queue = buckets[bucket]
            if (queue != null && queue.isNotEmpty()) {
                retainedCount--
                hits.incrementAndGet()
                return queue.pollFirst()
            }
        }
        misses.incrementAndGet()
        return factory(bucket)
    }

    fun release(item: T) {
        val size = sizeOf(item)
        if (size < minSize || size > maxSize) return
        synchronized(lock) {
            val queue = buckets.getOrPut(size) { ArrayDeque() }
            if (queue.size >= maxPerBucket) return
            queue.addLast(item)
            retainedCount++
        }
    }

    fun <R> use(minRequest: Int, block: (T) -> R): R {
        val item = acquire(minRequest)
        try {
            return block(item)
        } finally {
            release(item)
        }
    }

    fun stats(): PoolSnapshot = PoolSnapshot(name, hits.get(), misses.get(), retainedCount, maxPerBucket * buckets.size)

    private fun bucketFor(request: Int): Int {
        var size = minSize
        val target = request.coerceAtLeast(minSize)
        while (size < target && size < maxSize) size = size shl 1
        return size
    }
}

/** 职业卡 / 行业卡 / SOP 模板的 LRU 热缓存：命中直接省一次 SQLite 查询。 */
class TemplateCache(private val maxEntries: Int = 256, private val name: String = "模板热缓存") {

    private val lock = Any()
    private val map = LinkedHashMap<String, String>(maxEntries.coerceAtLeast(8), 0.75f, true)
    private val hits = AtomicLong(0)
    private val misses = AtomicLong(0)

    fun get(key: String): String? = synchronized(lock) {
        val value = map[key]
        if (value != null) hits.incrementAndGet() else misses.incrementAndGet()
        value
    }

    fun put(key: String, value: String) {
        synchronized(lock) {
            map[key] = value
            while (map.size > maxEntries) {
                val iterator = map.keys.iterator()
                if (!iterator.hasNext()) break
                iterator.next()
                iterator.remove()
            }
        }
    }

    fun getOrLoad(key: String, loader: () -> String?): String? {
        get(key)?.let { return it }
        val loaded = loader() ?: return null
        put(key, loaded)
        return loaded
    }

    fun clear() {
        synchronized(lock) { map.clear() }
    }

    fun size(): Int = synchronized(lock) { map.size }

    fun stats(): PoolSnapshot = PoolSnapshot(name, hits.get(), misses.get(), size(), maxEntries)
}

/** 全局对象池注册表：所有高频缓冲只在这里取，便于统一观测与清理。 */
object ObjectPools {

    /** 语音 / 视觉浮点帧缓冲：按 2 的幂分桶，每桶最多留 6 块。 */
    val floats = SizedPool(
        name = "浮点帧缓冲",
        maxPerBucket = 6,
        minSize = 256,
        maxSize = 1 shl 20,
        factory = { size -> FloatArray(size) },
        sizeOf = { it.size }
    )

    /** OCR 截图帧字节缓冲：同样分桶，避免每帧都申请几 MB。 */
    val bytes = SizedPool(
        name = "字节帧缓冲",
        maxPerBucket = 4,
        minSize = 1024,
        maxSize = 1 shl 23,
        factory = { size -> ByteArray(size) },
        sizeOf = { it.size }
    )

    /** 跨应用指令链缓冲：一次链式操作复用同一个列表。 */
    val commands = BufferPool(
        name = "指令链缓冲",
        capacity = 32,
        factory = { ArrayList<String>(16) },
        reset = { it.clear() }
    )

    /** 文本拼装缓冲：OCR 行、语音分句、网页正文提炼共用。 */
    val texts = BufferPool(
        name = "文本缓冲",
        capacity = 32,
        factory = { StringBuilder(512) },
        reset = { it.setLength(0) }
    )

    /** 模板热缓存：14,640 职业卡与 97 行业卡的高频 SOP。 */
    val templates = TemplateCache(256)

    fun summary(): String = listOf(
        floats.stats(), bytes.stats(), commands.stats(), texts.stats(), templates.stats()
    ).joinToString("；") { it.summary() }
}
