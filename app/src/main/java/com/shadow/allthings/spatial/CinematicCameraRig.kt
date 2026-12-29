package com.shadow.allthings.spatial

import com.shadow.allthings.core.FrameBudgetMonitor
import com.shadow.allthings.core.RenderMode
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin

/**
 * v5.2 P3：正统五页全景运镜 + 三档渲染节流。
 *
 * 五页各执一种镜头语言，切换页面时相机不是硬切而是带阻尼地滑过去：
 *  · 影子意识（SUBJECT）→ 环绕巡航，慢慢绕着机甲转，像在看实物；
 *  · 浏览器（BROWSER）  → 战术扫描，微微俯视横扫，强调「正在替你看世界」；
 *  · 连接（LINK）       → 全景广角，站远一点看清所有连线；
 *  · 知识库（KNOWLEDGE）→ 推近特写，镜头压近，让细节占据视野；
 *  · 军火库（ARSENAL）  → 锁定俯视，稳定构图便于挑选武器。
 *
 * 渲染三档：IDLE 30fps、ACTIVE 60fps、REFLEX 直接休眠把 GPU 全让给游戏。
 */

enum class PanoramaPage(val label: String) {
    SUBJECT("影子意识"),
    BROWSER("浏览器"),
    LINK("万物连接"),
    KNOWLEDGE("七大知识库"),
    ARSENAL("军火库");

    companion object {
        /** 页码字符串（界面枚举名）→ 全景页；未知一律回落到影子意识。 */
        fun of(name: String?): PanoramaPage =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: SUBJECT
    }
}

enum class PanoramaShot(val label: String, val rotY: Float, val rotX: Float, val zoom: Float) {
    ORBIT("环绕巡航", 0.60f, 0.14f, 1.00f),
    TACTICAL("战术扫描", 0.22f, 0.34f, 0.88f),
    PANORAMA("全景广角", 0.30f, 0.10f, 0.72f),
    PUSH_IN("推近特写", 0.52f, 0.18f, 1.34f),
    LOCK("锁定俯视", 0.40f, 0.46f, 1.05f);

    companion object {
        fun of(page: PanoramaPage, interacting: Boolean): PanoramaShot = when (page) {
            PanoramaPage.SUBJECT -> if (interacting) PUSH_IN else ORBIT
            PanoramaPage.BROWSER -> TACTICAL
            PanoramaPage.LINK -> PANORAMA
            PanoramaPage.KNOWLEDGE -> PUSH_IN
            PanoramaPage.ARSENAL -> LOCK
        }
    }
}

/** 相机姿态：偏航 / 俯仰 / 缩放。 */
data class RigPose(
    val rotY: Float,
    val rotX: Float,
    val zoom: Float
) {
    fun summary(): String =
        "运镜 yaw=${String.format("%.3f", rotY)} pitch=${String.format("%.3f", rotX)} zoom=${String.format("%.2f", zoom)}"
}

/** 运镜一帧：姿态 + 速度 + 由速度换算的轻微景深虚化强度（0~0.8）。 */
data class CinematicFrame(
    val pose: RigPose,
    val velocity: Float,
    val softFocus: Float
)

/**
 * 运镜核心：目标姿态 + 指数阻尼逼近 + 极慢呼吸漂移。
 * 纯数学，主机单测可逐帧验证「不硬切、不抖动、不发散」。
 */
class CinematicCameraRig {

    /** 目标姿态：镜头语言 + 呼吸级漂移（幅度极小，肉眼只感到「活」）。 */
    fun target(shot: PanoramaShot, tMs: Long): RigPose {
        val breath = sin(tMs * 0.00035f)
        val sway = sin(tMs * 0.00021f + 1.7f)
        return RigPose(
            rotY = shot.rotY + breath * 0.030f,
            rotX = shot.rotX + sway * 0.012f,
            zoom = shot.zoom + breath * 0.010f
        )
    }

    /**
     * 指数阻尼逼近：dt 越大追得越多，但永不越过目标（无过冲）。
     * [responsiveness] 越小越「重」，像电影机云台。
     */
    fun approach(current: RigPose, target: RigPose, dtMs: Long, responsiveness: Float = 320f): RigPose {
        if (dtMs <= 0L) return current
        val k = 1f - exp(-dtMs.toFloat() / responsiveness.coerceAtLeast(1f))
        return RigPose(
            rotY = current.rotY + (target.rotY - current.rotY) * k,
            rotX = current.rotX + (target.rotX - current.rotX) * k,
            zoom = current.zoom + (target.zoom - current.zoom) * k
        )
    }

    /**
     * 过场级运镜一帧：先阻尼逼近，再按位移速度给出惯性景深。
     * 切页瞬间速度大 → 轻微虚化；稳定后速度归零 → 画面恢复锐利。
     */
    fun cinematic(current: RigPose, target: RigPose, dtMs: Long): CinematicFrame {
        val next = approach(current, target, dtMs)
        val delta = hypot(
            hypot((next.rotY - current.rotY).toDouble(), (next.rotX - current.rotX).toDouble()),
            (next.zoom - current.zoom).toDouble()
        ).toFloat()
        val seconds = (dtMs.coerceAtLeast(1L) / 1000f)
        val velocity = (delta / seconds).coerceIn(0f, 8f)
        return CinematicFrame(
            pose = next,
            velocity = velocity,
            softFocus = (velocity / 5.0f).coerceIn(0f, 0.8f)
        )
    }

    /** 是否已基本到位（用于停止无意义的几何重建）。 */
    fun settled(current: RigPose, target: RigPose): Boolean =
        abs(current.rotY - target.rotY) < 0.002f &&
            abs(current.rotX - target.rotX) < 0.002f &&
            abs(current.zoom - target.zoom) < 0.002f

    /** 三档渲染预算：待机 30fps、交互 60fps、反射休眠。 */
    fun frameIntervalMs(mode: RenderMode): Long = when (mode) {
        RenderMode.REFLEX -> 0L
        RenderMode.ACTIVE -> 16L
        RenderMode.IDLE -> 33L
    }
}

/**
 * 全局渲染调度：页面、交互、反思三路输入 → 一个明确的渲染档位。
 * 3D 视图每帧读它，不做任何自己的计时，避免五页各跑一套帧率。
 */
object RenderGovernor {

    private val rig = CinematicCameraRig()

    @Volatile
    var page: PanoramaPage = PanoramaPage.SUBJECT
        private set

    @Volatile
    private var busy: Boolean = false

    @Volatile
    private var reflex: Boolean = false

    @Volatile
    private var lastInteractionMs: Long = 0L

    @Volatile
    var mode: RenderMode = RenderMode.IDLE
        private set

    fun onPage(next: PanoramaPage) {
        page = next
    }

    fun onBusy(next: Boolean, now: Long = System.currentTimeMillis()) {
        busy = next
        if (next) lastInteractionMs = now
        refresh(now)
    }

    /** 反射态：3D 直接休眠，把 GPU 与线程全让给游戏渲染。 */
    fun onReflex(next: Boolean, now: Long = System.currentTimeMillis()) {
        reflex = next
        refresh(now)
    }

    fun onInteraction(now: Long = System.currentTimeMillis()) {
        lastInteractionMs = now
        refresh(now)
    }

    fun shot(interacting: Boolean = busy): PanoramaShot = PanoramaShot.of(page, interacting)

    fun isBusy(): Boolean = busy

    fun isReflex(): Boolean = reflex

    /** 每帧调用：刷新档位并返回。 */
    fun tick(now: Long = System.currentTimeMillis()): RenderMode {
        refresh(now)
        return mode
    }

    fun poseAt(current: RigPose, dtMs: Long, now: Long = System.currentTimeMillis()): RigPose =
        rig.approach(current, rig.target(shot(), now), dtMs)

    fun targetPose(now: Long = System.currentTimeMillis()): RigPose = rig.target(shot(), now)

    fun frameIntervalMs(): Long = rig.frameIntervalMs(mode)

    /** 帧节流：返回是否该画这一帧（反射态永不画）。 */
    fun shouldRender(elapsedSinceLastFrameMs: Long): Boolean {
        if (mode == RenderMode.REFLEX) return false
        return elapsedSinceLastFrameMs >= frameIntervalMs() - 1L
    }

    private fun refresh(now: Long) {
        val next = when {
            reflex -> RenderMode.REFLEX
            busy || now - lastInteractionMs <= INTERACTION_WINDOW_MS -> RenderMode.ACTIVE
            else -> RenderMode.IDLE
        }
        if (next != mode) {
            mode = next
            runCatching { FrameBudgetMonitorBridge.set(next) }
        }
    }

    private const val INTERACTION_WINDOW_MS = 2_500L

    fun resetForTest(now: Long = 0L) {
        page = PanoramaPage.SUBJECT
        busy = false
        reflex = false
        // 让交互窗口立即过期，复位后第一帧就是纯待机 30fps
        lastInteractionMs = now - INTERACTION_WINDOW_MS - 1L
        mode = RenderMode.IDLE
    }
}

/** 把渲染档位同步给全局帧预算监视器（RuntimeCore.frames）。 */
internal object FrameBudgetMonitorBridge {
    private var monitor: FrameBudgetMonitor? = null

    fun attach(target: FrameBudgetMonitor) {
        monitor = target
    }

    fun set(mode: RenderMode) {
        monitor?.setMode(mode)
    }
}
