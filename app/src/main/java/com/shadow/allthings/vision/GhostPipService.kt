package com.shadow.allthings.vision

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.Log
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 幽灵画中画：在其他应用之上悬浮一块半透明实时画面，
 * 复用 [ScreenCaptureService] 的真实截屏帧源（授权后才有帧，绝不伪造画面）。
 *
 * 交互：单指拖动移动位置，双指捏合缩放，右上角 × 关闭。
 * 只有「显示在其他应用上层」+「截屏授权」都就绪时才有画面；
 * 任何一项缺失都会在窗内如实写明当前状态。
 */
class GhostPipService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var frameJob: Job? = null

    private var windowManager: WindowManager? = null
    private var root: FrameLayout? = null
    private var preview: ImageView? = null
    private var status: TextView? = null
    private var params: WindowManager.LayoutParams? = null
    private var lastFrameAt = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("GhostPipService") { attach() }.onFailure {
            Log.w(TAG, "幽灵窗挂载失败", it)
            stopSelf()
        }
    }

    private fun attach() {
        if (!Settings.canDrawOverlays(this)) {
            Log.w(TAG, "缺少悬浮窗权限")
            stopSelf()
            return
        }
        val manager = getSystemService(WindowManager::class.java) ?: run { stopSelf(); return }
        windowManager = manager
        val density = resources.displayMetrics.density
        val screenW = resources.displayMetrics.widthPixels

        var width = (168 * density).toInt()
        var height = (width * 16 / 9)
        val lp = WindowManager.LayoutParams(
            width,
            height,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            },
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (screenW - width - (12 * density).toInt()).coerceAtLeast(0)
            y = (150 * density).toInt()
        }
        params = lp

        val container = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                cornerRadius = 14f * density
                setColor(0xCC05070D.toInt())
                setStroke((1.2f * density).toInt(), 0x66E6F4FF.toInt())
            }
            alpha = 0.86f
        }

        val image = ImageView(this).apply {
            layoutParams = FrameLayout.LayoutParams(-1, -1)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(2, 2, 2, 2)
        }
        preview = image
        container.addView(image)

        val hint = TextView(this).apply {
            text = "LIVE · 等待看屏授权"
            setTextColor(0xFFA8C8DA.toInt())
            textSize = 8.5f
            layoutParams = FrameLayout.LayoutParams(-2, -2).apply {
                gravity = Gravity.BOTTOM or Gravity.START
                setMargins((6 * density).toInt(), 0, 0, (5 * density).toInt())
            }
        }
        status = hint
        container.addView(hint)

        val close = TextView(this).apply {
            text = "✕"
            setTextColor(0xFFFF7B7B.toInt())
            textSize = 12f
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                (22 * density).toInt(),
                (22 * density).toInt()
            ).apply { gravity = Gravity.TOP or Gravity.END }
            setOnClickListener { stopSelf() }
        }
        container.addView(close)

        // 拖动 + 双指缩放
        val scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val p = params ?: return false
                val newWidth = (p.width * detector.scaleFactor).toInt()
                    .coerceIn((96 * density).toInt(), (screenW * 0.92f).toInt())
                if (newWidth == p.width) return true
                p.width = newWidth
                p.height = (newWidth * 16 / 9).coerceAtMost((resources.displayMetrics.heightPixels * 0.9f).toInt())
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("GhostPipService") { manager.updateViewLayout(container, p) }
                return true
            }
        })
        val tapDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                // 双击回中
                val p = params ?: return false
                p.x = ((screenW - p.width) / 2)
                p.y = (resources.displayMetrics.heightPixels * 0.18f).toInt()
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("GhostPipService") { manager.updateViewLayout(container, p) }
                return true
            }
        })

        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var dragging = false

        container.setOnTouchListener { view, event ->
            scaleDetector.onTouchEvent(event)
            tapDetector.onTouchEvent(event)
            val p = params
            if (p == null) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = p.x
                    startY = p.y
                    dragging = false
                    true
                }

                MotionEvent.ACTION_POINTER_DOWN -> {
                    dragging = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    if (scaleDetector.isInProgress || event.pointerCount > 1) return@setOnTouchListener true
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (!dragging && (kotlin.math.abs(dx) > 10f || kotlin.math.abs(dy) > 10f)) dragging = true
                    if (dragging) {
                        p.x = (startX + dx).toInt()
                        p.y = (startY + dy).toInt()
                        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("GhostPipService") { manager.updateViewLayout(container, p) }
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> true
                else -> false
            }
        }

        root = container
        manager.addView(container, lp)

        frameJob = scope.launch {
            while (isActive) {
                val bitmap: Bitmap? = ScreenCaptureService.instance
                    ?.takeIf { it.isActive() }
                    ?.grab()
                if (bitmap != null) {
                    preview?.setImageBitmap(bitmap)
                    lastFrameAt = System.currentTimeMillis()
                    status?.text = "LIVE · 幽灵窗"
                    status?.setTextColor(0xFF7FE6FF.toInt())
                } else {
                    status?.text = "等待看屏授权 · 无画面"
                    status?.setTextColor(0xFFFFC46B.toInt())
                }
                delay(1200)
            }
        }
    }

    override fun onDestroy() {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("GhostPipService") { frameJob?.cancel() }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("GhostPipService") { scope.cancel() }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("GhostPipService") {
            val view: View? = root
            if (view != null) windowManager?.removeView(view)
        }
        preview?.setImageDrawable(null)
        root = null
        preview = null
        status = null
        windowManager = null
        params = null
        if (instance === this) instance = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "GhostPip"

        @Volatile
        var instance: GhostPipService? = null
            private set

        val isRunning: Boolean get() = instance != null

        fun start(context: Context) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("GhostPipService") {
                context.startService(Intent(context, GhostPipService::class.java))
            }.onFailure { Log.w(TAG, "启动幽灵窗失败", it) }
        }

        fun stop(context: Context) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("GhostPipService") {
                context.stopService(Intent(context, GhostPipService::class.java))
            }.onFailure { Log.w(TAG, "停止幽灵窗失败", it) }
        }
    }
}
