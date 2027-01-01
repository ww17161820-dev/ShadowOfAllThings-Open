package com.shadow.allthings.runtime

import android.app.ActivityManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.os.Handler
import android.os.HandlerThread
import android.util.Log

/**
 * 端侧推理内存调度（对标 llama.cpp / PocketPal AI 的按需唤醒与 KV Cache 复用）。
 *
 * 完全通用化：不写死任何游戏名称、包名白名单、固定按钮坐标。
 * 唯一依据是系统真实内存压力（ActivityManager.MemoryInfo / onTrimMemory）与前台沉浸状态：
 * 平时保持轻量常驻，让语言中枢随时在线「边玩边聊、边看屏边决策」；
 * 仅在系统真实内存告急时智能降载释放 KV Cache 与 mmap 页；
 * 对话或看屏识字请求到达时秒级以 fd mmap 零拷贝唤醒，不复制 2.84GB 权重。
 */
object ModelMemoryGovernor {

    /** Android ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL，写成常量便于 JVM 单测。 */
    const val TRIM_RUNNING_CRITICAL = 15

    enum class Action { Shed, KeepLight, Wake, Noop }

    data class MemoryState(
        val availMem: Long,
        val totalMem: Long,
        val threshold: Long,
        val lowMemory: Boolean,
        val trimLevel: Int,
        /** 任意外部 App（游戏或现实应用）处于前台沉浸态，由系统事件动态上报，不含任何白名单。 */
        val foregroundImmersive: Boolean,
    ) {
        /** 0..1 内存压力：可用内存越低越接近 1。 */
        val pressure: Double
            get() = if (totalMem <= 0L) 0.0
            else (1.0 - availMem.toDouble() / totalMem.toDouble()).coerceIn(0.0, 1.0)

        /** 真实内存告急：系统低内存标志、关键裁剪级别、低于系统阈值或压力逼近上限。 */
        val critical: Boolean
            get() = lowMemory || trimLevel >= TRIM_RUNNING_CRITICAL ||
                (threshold > 0L && availMem < threshold) || pressure >= 0.92
    }

    /**
     * 纯决策：请求优先（对话/识字瞬间秒级唤醒），告急才降载，其余一律轻量常驻。
     * [brainRequested] 由通用看屏闭环或对话入口在需要推理时置位。
     */
    fun decide(state: MemoryState, sessionActive: Boolean, brainRequested: Boolean): Action = when {
        brainRequested && !sessionActive -> Action.Wake
        state.critical && sessionActive -> Action.Shed
        state.critical -> Action.Noop
        sessionActive -> Action.KeepLight
        else -> Action.Noop
    }

    /** 轻量档推理预算：常驻 96 token，沉浸前台 64，告急唤醒 32，保证毫秒级响应。 */
    fun lightTokenBudget(state: MemoryState): Int = when {
        state.critical -> 32
        state.foregroundImmersive -> 64
        else -> 96
    }

    @Volatile private var attached = false
    @Volatile private var sessionActive = true
    @Volatile private var brainRequested = false
    @Volatile private var trimLevel = 0
    @Volatile private var immersive = false
    @Volatile private var lastState = MemoryState(0L, 0L, 0L, false, 0, false)

    /** 最近一次系统采样下的轻量档 token 预算，供看屏闭环实时决策使用。 */
    fun currentBudget(): Int = lightTokenBudget(lastState)

    /** 看屏理解、拟人聊天或用户对话入口请求大脑时调用：立即唤醒轻量常驻档。 */
    fun requestBrain() {
        brainRequested = true
    }

    /** 由无障碍/投屏服务按窗口状态动态上报沉浸态，不使用包名判定。 */
    fun reportImmersive(fullscreen: Boolean) {
        immersive = fullscreen
    }

    /** 低优先级线程每 10 秒采样一次系统内存状态；onTrimMemory 回调实时收紧裁剪级别。 */
    fun attach(context: Context) {
        if (attached) return
        synchronized(this) {
            if (attached) return
            attached = true
        }
        val app = context.applicationContext
        app.registerComponentCallbacks(object : ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) {
                trimLevel = level
                if (level >= TRIM_RUNNING_CRITICAL) {
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ModelMemoryGovernor") {
                        shedIfNeeded(level)
                    }
                }
            }
            override fun onConfigurationChanged(newConfig: Configuration) = Unit
            @Suppress("OVERRIDE_DEPRECATION")
            override fun onLowMemory() {
                trimLevel = TRIM_RUNNING_CRITICAL
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ModelMemoryGovernor") {
                    shedIfNeeded(TRIM_RUNNING_CRITICAL)
                }
            }
        })
        val thread = HandlerThread("shadow-model-governor", Thread.MIN_PRIORITY)
            .apply { isDaemon = true; start() }
        val handler = Handler(thread.looper)
        handler.post(object : Runnable {
            override fun run() {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ModelMemoryGovernor") {
                    val state = readMemoryState(app)
                    val requested = brainRequested
                    when (decide(state, sessionActive, requested)) {
                        Action.Shed -> shedIfNeeded(state.trimLevel)
                        Action.Wake -> {
                            // 语言中枢按需以 fd mmap 零拷贝重新打开权重，这里只恢复状态标记
                            sessionActive = true
                            brainRequested = false
                            Log.i("ModelMemoryGovernor", "对话/看屏请求到达，语言中枢秒级唤醒（${lightTokenBudget(state)} token 轻量档）")
                        }
                        Action.KeepLight -> brainRequested = false
                        Action.Noop -> Unit
                    }
                }
                handler.postDelayed(this, 10_000L)
            }
        })
    }

    private fun shedIfNeeded(level: Int) {
        val state = MemoryState(0L, 0L, 0L, true, level, immersive)
        if (decide(state, sessionActive, false) == Action.Shed &&
            com.shadow.allthings.dialog.NativeBrainKernel.releaseSession()) {
            sessionActive = false
            Log.i("ModelMemoryGovernor", "系统真实内存告急（trim=$level），已释放 KV Cache 与 mmap 权重")
        }
    }

    /** 只读系统状态：内存信息 + 最近前台事件（仅判断是否本应用，不做任何包名匹配）。 */
    private fun readMemoryState(context: Context): MemoryState {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val info = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(info)
        val otherForeground = foregroundPackage(context)?.let { it != context.packageName } ?: false
        return MemoryState(
            availMem = info.availMem,
            totalMem = info.totalMem,
            threshold = info.threshold,
            lowMemory = info.lowMemory,
            trimLevel = trimLevel,
            foregroundImmersive = immersive || otherForeground,
        ).also { lastState = it }
    }

    private fun foregroundPackage(context: Context): String? {
        val mgr = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return null
        val now = System.currentTimeMillis()
        val events = mgr.queryEvents(now - 60_000L, now)
        var last: String? = null
        val e = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            if (e.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND) last = e.packageName
        }
        return last
    }
}
