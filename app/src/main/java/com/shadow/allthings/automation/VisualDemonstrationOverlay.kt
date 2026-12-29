package com.shadow.allthings.automation

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import kotlin.math.max

/**
 * 全屏透明示教录制浮层：
 * 捕获用户真实触摸轨迹 → 记录前后界面特征 → 暂时隐藏浮层并用无障碍把同一轨迹回放到下层 App。
 *
 * 真实边界：录制时每次操作会有约 100–300ms 的回放延迟；只记录单指轨迹，复杂多指手势仍建议用技能卡脚本。
 */
class VisualDemonstrationOverlay(
    private val service: AccessibilityService,
    private val recorder: VisualDemonstrationLearner.Recorder,
    private val snapshotProvider: () -> VisualDemonstrationLearner.Snapshot?,
    private val onChanged: (() -> Unit)? = null
) {
    private val wm: WindowManager? = service.getSystemService(WindowManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var root: View? = null
    private val samples = ArrayList<VisualDemonstrationLearner.TouchEvent>()
    private var before: VisualDemonstrationLearner.Snapshot? = null
    private var busy = false

    val isShowing: Boolean get() = root != null

    fun show(): Boolean {
        if (root != null) return true
        val manager = wm ?: return false
        val touchView = object : View(service) {
            override fun onTouchEvent(event: MotionEvent): Boolean {
                return handleTouch(event)
            }
        }
        touchView.setBackgroundColor(Color.TRANSPARENT)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START }
        val ok = runCatching { manager.addView(touchView, params) }.isSuccess
        if (ok) root = touchView
        return ok
    }

    fun hide() {
        val v = root ?: return
        root = null
        runCatching { wm?.removeView(v) }
        samples.clear()
        before = null
        busy = false
    }

    private fun handleTouch(event: MotionEvent): Boolean {
        if (busy) return true
        val action = event.actionMasked
        val now = event.eventTime
        val ev = VisualDemonstrationLearner.TouchEvent(action, event.rawX, event.rawY, now)
        if (action == MotionEvent.ACTION_DOWN) {
            samples.clear()
            before = snapshotProvider()
            before?.packageName?.let { recorder.updatePackage(it) }
        }
        samples.add(ev)
        recorder.onTouchEvent(action, ev.x, ev.y, now)
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            val pts = samples.toList()
            samples.clear()
            if (pts.size >= 1 && action == MotionEvent.ACTION_UP) {
                busy = true
                val stepId = recorder.finishGesture(before)
                replayAndAttach(stepId, pts)
            }
        }
        return true
    }

    private fun replayAndAttach(stepId: Int?, points: List<VisualDemonstrationLearner.TouchEvent>) {
        val view = root
        val first = points.first()
        val last = points.last()
        val path = Path().apply {
            moveTo(first.x, first.y)
            if (points.size == 1) lineTo(first.x + 0.5f, first.y + 0.5f)
            else for (i in 1 until points.size) lineTo(points[i].x, points[i].y)
        }
        val duration = (last.atMs - first.atMs).coerceIn(40L, 1500L)
        // 隐藏浮层，把相同轨迹回放给下层 App；回放完成后再恢复浮层并补录操作后界面
        view?.visibility = View.INVISIBLE
        val dispatched = runCatching {
            service.dispatchGesture(
                GestureDescription.Builder()
                    .addStroke(GestureDescription.StrokeDescription(path, 0L, duration))
                    .build(),
                object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        handler.postDelayed({
                            if (stepId != null) recorder.attachAfter(stepId, snapshotProvider())
                            view?.visibility = View.VISIBLE
                            busy = false
                            onChanged?.invoke()
                        }, 240L)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        view?.visibility = View.VISIBLE
                        busy = false
                        onChanged?.invoke()
                    }
                },
                handler
            )
        }.getOrDefault(false)
        if (!dispatched) {
            view?.visibility = View.VISIBLE
            busy = false
            onChanged?.invoke()
        }
    }
}
