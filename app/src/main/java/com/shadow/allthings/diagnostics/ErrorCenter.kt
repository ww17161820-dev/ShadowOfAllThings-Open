package com.shadow.allthings.diagnostics

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * 统一错误收敛中心：所有被 `runCatching` 吞掉的异常都汇总到这里，
 * 不再只留在本地 Log 里；诊断包与实时执行日志可直接读取最近错误。
 *
 * 设计约束：
 * - 纯 JVM 可测，不依赖 Android；
 * - 环形缓冲上限 300 条，不占内存；
 * - record 自身绝不抛异常，避免二次崩溃。
 */
data class ErrorRecord(
    val id: Long,
    val category: String,
    val action: String,
    val message: String,
    val detail: String,
    val at: Long
)

object ErrorCenter {

    private const val MAX_RECORDS = 300
    private val seq = AtomicLong(0L)
    private val lock = Any()
    private val buffer = ArrayDeque<ErrorRecord>()
    private val _errors = MutableStateFlow<List<ErrorRecord>>(emptyList())
    val errors: StateFlow<List<ErrorRecord>> = _errors

    @Volatile
    var totalCount: Long = 0L
        private set

    /**
     * 与 Kotlin 标准 `runCatching` 行为完全一致（含非局部 return 语义），
     * 额外把失败异常收敛到 ErrorCenter。
     */
    inline fun <T> runCatching(category: String, block: () -> T): Result<T> =
        kotlin.runCatching(block).onFailure { record(category, "runCatching", it) }

    fun record(category: String, action: String, throwable: Throwable?) {
        val message = throwable?.let { "${it.javaClass.simpleName}: ${it.message ?: ""}" } ?: "Unknown error"
        val detail = throwable?.stackTraceToString()?.take(6000) ?: ""
        recordInternal(category, action, message, detail)
    }

    fun recordMessage(category: String, action: String, message: String, detail: String = "") {
        recordInternal(category, action, message, detail.take(6000))
    }

    private fun recordInternal(category: String, action: String, message: String, detail: String) {
        try {
            val entry = ErrorRecord(
                id = seq.incrementAndGet(),
                category = category.take(64),
                action = action.take(120),
                message = message.take(500),
                detail = detail,
                at = System.currentTimeMillis()
            )
            val snapshot: List<ErrorRecord>
            synchronized(lock) {
                totalCount += 1
                buffer.addLast(entry)
                while (buffer.size > MAX_RECORDS) buffer.removeFirst()
                snapshot = buffer.toList()
            }
            _errors.value = snapshot
        } catch (_: Throwable) {
            // 错误中心自身绝不能反向击穿业务
        }
    }

    fun latest(limit: Int = 50): List<ErrorRecord> =
        synchronized(lock) { buffer.toList().takeLast(limit.coerceAtLeast(0)) }

    fun summary(limit: Int = 40): String {
        val rows = latest(limit)
        if (rows.isEmpty()) return "（暂无收敛错误）"
        val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)
        return buildString {
            appendLine("累计收敛错误：$totalCount（最近 ${rows.size} 条）")
            rows.forEach { r ->
                appendLine("[${fmt.format(Date(r.at))}] ${r.category} · ${r.action} · ${r.message}")
                val firstFrame = r.detail.lineSequence()
                    .firstOrNull { it.contains("com.shadow.allthings") }
                if (!firstFrame.isNullOrBlank()) appendLine("    $firstFrame")
            }
        }.trim()
    }

    /** 仅测试用：清空环形缓冲，不影响生产逻辑。 */
    fun clearForTest() {
        synchronized(lock) {
            buffer.clear()
            totalCount = 0L
            _errors.value = emptyList()
        }
    }
}
