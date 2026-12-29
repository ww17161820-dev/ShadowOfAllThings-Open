package com.shadow.allthings.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class CrashEntry(
    val at: Long,
    val error: String,
    val detail: String,
    val thread: String
)

data class CrashSummary(
    val records: List<CrashEntry>,
    val windowCount: Int,
    val safeMode: Boolean
) {
    val total: Int get() = records.size
    val last: CrashEntry? get() = records.lastOrNull()

    fun summary(): String = buildString {
        append("崩溃护盾：累计 ").append(total).append(" 次")
        append("｜近 60 秒 ").append(windowCount).append(" 次")
        append("｜").append(if (safeMode) "安全模式（已跳过重型预热）" else "正常模式")
        last?.let { append("｜最近 ").append(it.error).append(" @").append(it.at) }
    }
}

/**
 * v5.2 全局异常安全罩：崩溃先落盘，重启后 60 秒内二次崩溃即进安全模式。
 *
 * 时间窗口按「当前时间」计算，因此进程被杀再拉起也能识别连环崩溃；
 * 只保留最近 8 条记录，绝不把崩溃栈写进永久记忆库。
 */
object CrashShield {

    private const val FILE_NAME = "last_crash.json"
    private const val WINDOW_MS = 60_000L
    private const val MAX_RECORDS = 8

    private val lock = Any()

    @Volatile
    private var filesDir: File? = null

    fun configure(filesDir: File) {
        synchronized(lock) { this.filesDir = filesDir }
    }

    /** 记录一次未捕获异常；返回写入后的汇总（含是否已进入安全模式）。 */
    fun record(
        thread: String,
        error: String,
        detail: String = "",
        now: Long = System.currentTimeMillis()
    ): CrashSummary = synchronized(lock) {
        val previous = read()
        val appended = previous.records + CrashEntry(
            at = now,
            error = error.take(120),
            detail = detail.take(300),
            thread = thread.take(64)
        )
        val records = appended.takeLast(MAX_RECORDS)
        val summary = summarize(records, now)
        write(summary)
        summary
    }

    fun summary(now: Long = System.currentTimeMillis()): CrashSummary = synchronized(lock) {
        summarize(read().records, now)
    }

    fun isSafeMode(now: Long = System.currentTimeMillis()): Boolean = summary(now).safeMode

    /** 用户在安全模式页点「继续正常启动」后清空记录。 */
    fun clear() {
        synchronized(lock) {
            val file = file()
            if (file != null && file.isFile) runCatching { file.delete() }
        }
    }

    private fun summarize(records: List<CrashEntry>, now: Long): CrashSummary {
        val window = records.count { now - it.at <= WINDOW_MS }
        // 安全模式判定只用时间窗，不写死持久开关：隔天再启动自然恢复正常。
        return CrashSummary(records, window, window >= 2)
    }

    private fun file(): File? = filesDir?.let { File(it, FILE_NAME) }

    private fun read(): CrashSummary {
        val target = file() ?: return CrashSummary(emptyList(), 0, false)
        if (!target.isFile) return CrashSummary(emptyList(), 0, false)
        return runCatching {
            val root = JSONObject(target.readText())
            val array = root.optJSONArray("records") ?: JSONArray()
            val records = ArrayList<CrashEntry>(array.length())
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                records.add(
                    CrashEntry(
                        at = item.optLong("at"),
                        error = item.optString("error"),
                        detail = item.optString("detail"),
                        thread = item.optString("thread")
                    )
                )
            }
            summarize(records, System.currentTimeMillis())
        }.getOrElse { CrashSummary(emptyList(), 0, false) }
    }

    private fun write(summary: CrashSummary) {
        val target = file() ?: return
        runCatching {
            target.parentFile?.mkdirs()
            val array = JSONArray()
            summary.records.forEach { entry ->
                array.put(
                    JSONObject()
                        .put("at", entry.at)
                        .put("error", entry.error)
                        .put("detail", entry.detail)
                        .put("thread", entry.thread)
                )
            }
            val root = JSONObject()
                .put("records", array)
                .put("window_count", summary.windowCount)
                .put("safe_mode", summary.safeMode)
            target.writeText(root.toString())
        }
    }
}
