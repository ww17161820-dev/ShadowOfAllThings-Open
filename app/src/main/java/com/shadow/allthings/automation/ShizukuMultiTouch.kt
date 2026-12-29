package com.shadow.allthings.automation

import com.shadow.allthings.privilege.ShizukuBridge
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * v5.2 P4：Shizuku 多指并发触控注入。
 *
 * 无障碍连续笔画与 Shizuku 注入是两条真通道：
 *  · 无障碍通道擅长 10 指持续拖拽（摇杆长按不断线）；
 *  · Shizuku 通道擅长单指注入（`input`），这里把多指拆成多条命令并行下发，
 *    因此「左手摇杆 + 右手视角 + 开火」可以真正同时落屏，而不是排队执行。
 *
 * 铁律：Shizuku 未就绪就如实返回失败原因，绝不假装已经按下；调用方据此回退无障碍通道。
 */
object ShizukuMultiTouch {

    data class DispatchReport(
        val ok: Boolean,
        val fired: Int,
        val total: Int,
        val detail: String
    ) {
        fun summary(): String = if (ok) "Shizuku 注入 $fired/$total 指｜$detail" else "Shizuku 注入失败：$detail"
    }

    private val pool = Executors.newFixedThreadPool(8) { runnable ->
        Thread(runnable, "shadow-shizuku-touch").apply {
            isDaemon = true
            priority = Thread.MAX_PRIORITY
        }
    }

    fun available(): Boolean = ShizukuBridge.state(null) == ShizukuBridge.State.READY

    /**
     * 把一条拟人轨迹翻译成 shell 注入命令。
     * 按压类用 `input swipe x y x y 时长` 保留真实按压时长，而不是瞬时 tap；
     * 滑动类保留起止点与时长，让系统自己插值。
     */
    fun buildCommand(track: GestureTrack): String {
        val start = track.samples.first()
        val end = track.samples.last()
        val duration = track.durationMs.coerceIn(40L, 3_000L)
        return "input swipe ${start.x.toInt()} ${start.y.toInt()} ${end.x.toInt()} ${end.y.toInt()} $duration"
    }

    /** 并发下发一条手势的全部指位；任何一指失败都会在报告里点名。 */
    fun dispatch(gesture: HumanGesture, timeoutMs: Long = 1_500L): DispatchReport {
        if (!available()) {
            return DispatchReport(false, 0, 0, "Shizuku 未就绪，请先在 Shizuku 中授权；本次已回退无障碍通道")
        }
        if (gesture.tracks.isEmpty()) return DispatchReport(false, 0, 0, "没有可下发的触点")
        val commands = gesture.tracks.map { buildCommand(it) }
        val latch = CountDownLatch(commands.size)
        val fired = AtomicInteger(0)
        val failures = java.util.Collections.synchronizedList(ArrayList<String>())
        commands.forEachIndexed { index, command ->
            pool.execute {
                try {
                    val result = ShizukuBridge.exec(command)
                    if (result.ok) fired.incrementAndGet()
                    else failures.add("指$index：${result.output.take(80)}")
                } catch (t: Throwable) {
                    failures.add("指$index：${t.javaClass.simpleName}")
                } finally {
                    latch.countDown()
                }
            }
        }
        val finished = latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        val detail = when {
            !finished -> "等待注入超时 ${timeoutMs}ms，已下发 ${fired.get()}/${commands.size}"
            failures.isEmpty() -> "全部指位并发落屏"
            else -> failures.joinToString("；")
        }
        return DispatchReport(
            ok = finished && failures.isEmpty() && fired.get() == commands.size,
            fired = fired.get(),
            total = commands.size,
            detail = detail
        )
    }

    /** 反射态单发：只注入开火指位，链路最短。 */
    fun fireOnly(gesture: HumanGesture, timeoutMs: Long = 300L): DispatchReport {
        val track = gesture.tracks.firstOrNull() ?: return DispatchReport(false, 0, 0, "没有开火指位")
        if (!available()) return DispatchReport(false, 0, 1, "Shizuku 未就绪，已回退无障碍通道")
        val result = ShizukuBridge.exec(buildCommand(track))
        return DispatchReport(result.ok, if (result.ok) 1 else 0, 1, result.output.take(120))
    }
}
