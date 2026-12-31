package com.shadow.allthings.core

/**
 * 屏幕镜像小窗的坐标同步映射（纯函数，零 Android 依赖，可单测）。
 *
 * 语义（对标 scrcpy 控制通道 / droidVNC-NG 的 input 映射）：
 *  1. 小窗按 ContentScale.Fit 显示整屏镜像帧（等比缩放 + 居中 + 上下/左右留黑）；
 *  2. 用户在小窗里点 (px, py)，先去掉留黑偏移再按缩放比反算，得到真机屏幕像素坐标；
 *  3. 点在留黑区（黑边）里 → 返回 null，不注入，避免“点空白手机乱跳”；
 *  4. 得到的就是屏幕绝对像素，直接交给无障碍 dispatchGesture 注入，真机同步响应。
 */
object ScreenMirrorMapping {

    /**
     * 把小窗内的点击坐标映射为真机屏幕像素坐标。
     *
     * @param windowW 小窗可视区域宽（px）
     * @param windowH 小窗可视区域高（px）
     * @param frameW 镜像帧宽（px，即真机屏幕宽）
     * @param frameH 镜像帧高（px，即真机屏幕高）
     * @param px 小窗内点击 x（px，相对小窗左上角）
     * @param py 小窗内点击 y（px）
     * @return 真机屏幕像素坐标 (x, y)，点在黑边或参数非法时返回 null
     */
    fun map(
        windowW: Float,
        windowH: Float,
        frameW: Int,
        frameH: Int,
        px: Float,
        py: Float
    ): Pair<Float, Float>? {
        if (windowW <= 0f || windowH <= 0f || frameW <= 0 || frameH <= 0) return null
        val scale = minOf(windowW / frameW, windowH / frameH)
        if (scale <= 0f) return null
        val drawnW = frameW * scale
        val drawnH = frameH * scale
        val offsetX = (windowW - drawnW) / 2f
        val offsetY = (windowH - drawnH) / 2f
        val fx = (px - offsetX) / scale
        val fy = (py - offsetY) / scale
        if (fx < 0f || fy < 0f || fx > frameW || fy > frameH) return null
        return fx.coerceIn(0f, (frameW - 1).toFloat()) to fy.coerceIn(0f, (frameH - 1).toFloat())
    }
}
