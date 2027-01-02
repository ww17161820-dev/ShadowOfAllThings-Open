package com.shadow.allthings.memory

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.shadow.allthings.core.runtimeFrom
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

/**
 * v5.2 P2：24h 新闻阅后即焚的无人值守清扫器。
 * 每日 03:00 跑一次；进程被杀错过的到期内容由启动补扫兜底。
 */
class MemoryNewsSweepWorker(
    context: Context,
    params: WorkerParameters
) : Worker(context, params) {

    override fun doWork(): Result {
        val runtime = runtimeFrom(applicationContext)
        val db = runCatching { runtime.db }.getOrNull() ?: return Result.success()
        val now = System.currentTimeMillis()
        val purged = runCatching {
            val dao = MemoryEvolutionDao(db)
            dao.ensureSchema()
            val count = dao.purgeExpiredNews(now)
            if (count > 0) {
                dao.appendAudit(now, "news-purge", "每日 03:00 清扫：物理删除 $count 条到期新闻")
                dao.trimAudit()
            }
            count
        }.getOrElse { 0 }
        MemoryEvolutionRuntime.center.sweep(now)
        if (purged > 0) db.incrementalVacuum()
        return Result.success()
    }
}

object MemoryNewsScheduler {

    const val WORK_NAME = "shadow_memory_news_sweep"

    /** 距离下一个 03:00 的毫秒数；已过 03:00 则顺延到明天。 */
    fun initialDelayMs(now: ZonedDateTime): Long = NewsSweepClock.nextRunDelayMs(now)

    fun sync(context: Context) {
        runCatching {
            val request = PeriodicWorkRequestBuilder<MemoryNewsSweepWorker>(1, TimeUnit.DAYS)
                .setInitialDelay(initialDelayMs(ZonedDateTime.now()), TimeUnit.MILLISECONDS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiresBatteryNotLow(true)
                        .build()
                )
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }
    }
}
