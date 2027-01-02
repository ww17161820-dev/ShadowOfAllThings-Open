package com.shadow.allthings.automation

import com.shadow.allthings.data.ActionStep
import kotlin.math.abs

/**
 * 屏幕相对滑动解析（对标 BetterGI / MAA 的屏幕比例手势与 Open-AutoGLM 的无坐标动作语义）。
 *
 * 设计铁律：
 * - 种子技能、工具注册表、通用跑腿链里**不出现任何写死的绝对像素坐标 `(x, y)`**；
 * - 只保存归一化方向（如 `0,-1` / `-1,0` / `1,0`），在执行瞬间按真机 `displayMetrics` 解析起点与终点；
 * - 因此同一条「上滑/左滑/右滑」在 1080×2400、1440×3200 或折叠屏上都能一次命中；
 * - 由视觉节点树 / 示教学习算出真实坐标的动作仍保留精确坐标，不受影响（[isRelative] 为 false）。
 */
object RelativeSwipe {

    data class Segment(val x1: Float, val y1: Float, val x2: Float, val y2: Float) {
        fun format(): String = "滑动(%.0f,%.0f→%.0f,%.0f)".format(x1, y1, x2, y2)
    }

    /** 起点/终点均为 0 时视为「相对手势」，由运行时屏幕尺寸换算。 */
    fun isRelative(step: ActionStep): Boolean = step.x == 0 && step.y == 0

    /**
     * 按屏幕比例解析方向手势。[dx]/[dy] 只需符号（归一化方向即可）。
     * 水平滑动落在屏幕中下部，垂直滑动按方向上/下分别取下半/上半起手，避开状态栏与导航栏。
     */
    fun resolve(dx: Int, dy: Int, width: Int, height: Int): Segment {
        val w = width.coerceAtLeast(1).toFloat()
        val h = height.coerceAtLeast(1).toFloat()
        val horizontal = abs(dx) >= abs(dy)
        val span = if (horizontal) w * 0.32f else h * 0.30f
        val sx = w * 0.5f
        val sy = if (horizontal) h * 0.58f else if (dy < 0) h * 0.72f else h * 0.30f
        val dirX = if (horizontal) (if (dx < 0) -1f else 1f) else 0f
        val dirY = if (!horizontal) (if (dy < 0) -1f else 1f) else 0f
        return Segment(sx, sy, sx + span * dirX, sy + span * dirY)
    }

    /** 把动作里的方向向量解析为 [Segment]；非法/零向量默认上滑。 */
    fun fromStep(step: ActionStep, width: Int, height: Int): Segment {
        val parts = step.value.split(',').mapNotNull { it.trim().toFloatOrNull() }
        val rawX = parts.getOrNull(0) ?: 0f
        val rawY = parts.getOrNull(1) ?: -1f
        return if (rawX == 0f && rawY == 0f) {
            resolve(0, -1, width, height)
        } else {
            // 兼容历史像素位移字符串：仅按方向比例解析，不再依赖具体像素长度
            resolve((rawX * 1000f).toInt(), (rawY * 1000f).toInt(), width, height)
        }
    }
}
