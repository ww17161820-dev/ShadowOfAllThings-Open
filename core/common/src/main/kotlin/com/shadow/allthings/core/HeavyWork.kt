package com.shadow.allthings.core

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/**
 * 重算力后台池：OCR/OpenCV、Chaquopy Python、llama.cpp 推理统一走这里。
 * 并发上限按 CPU 核数收窄，和 Compose 渲染线程物理隔离，
 * 后台满载挂机时前台依然能稳住高刷。
 */
object HeavyWork {

    val parallelism: Int =
        (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)

    /** 有界并发调度器，最多同时跑 [parallelism] 个重任务。 */
    val dispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(parallelism)
}
