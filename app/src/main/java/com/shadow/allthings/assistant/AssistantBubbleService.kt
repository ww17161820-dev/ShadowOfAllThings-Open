package com.shadow.allthings.assistant

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.TextView
import com.shadow.allthings.ui.MainActivity

/**
 * 全局悬浮球：任意界面点一下即可唤起助手中枢。
 * 需要「显示在其他应用上层」权限，授权入口在设置面板里。
 */
class AssistantBubbleService : Service() {

    private var windowManager: WindowManager? = null
    private var bubble: TextView? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AssistantBubbleService") { attachBubble() }.onFailure { Log.w(TAG, "悬浮球挂载失败", it) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        instance = this
        updateVisibility()
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
    }

    /** 仅退后台时显示：主页/前台一律隐藏，避免与主页内容重叠。 */
    private fun updateVisibility() {
        val view = bubble ?: return
        view.visibility = if (appInForeground) android.view.View.GONE else android.view.View.VISIBLE
    }

    private fun attachBubble() {
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        val manager = getSystemService(WindowManager::class.java) ?: return
        windowManager = manager

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val dialogSize = (56 * resources.displayMetrics.density).toInt()
        val lp = WindowManager.LayoutParams(
            dialogSize,
            dialogSize,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (18 * resources.displayMetrics.density).toInt()
            y = (420 * resources.displayMetrics.density).toInt()
        }

        val view = TextView(this).apply {
            text = "影"
            setTextColor(0xFF0B0B10.toInt())
            textSize = 17f
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFFC8A24A.toInt())
                setStroke(2, 0xFF000000.toInt())
            }
            alpha = 0.88f
        }

        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var dragged = false

        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = lp.x
                    startY = lp.y
                    dragged = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragged && (kotlin.math.abs(dx) > 14f || kotlin.math.abs(dy) > 14f)) dragged = true
                    if (dragged) {
                        lp.x = startX + dx.toInt()
                        lp.y = startY + dy.toInt()
                        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AssistantBubbleService") { manager.updateViewLayout(view, lp) }
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (!dragged) {
                        // 长按 600ms 展开幽灵画中画，短按唤起助手中枢
                        if (event.eventTime - event.downTime > 600L) toggleGhostPip() else openAssistant()
                    }
                    view.performClick()
                    true
                }

                else -> false
            }
        }

        bubble = view
        manager.addView(view, lp)
        updateVisibility()
    }

    private fun openAssistant() {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AssistantBubbleService") {
            startActivity(Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(MainActivity.EXTRA_OPEN_ASSISTANT, true)
            })
        }.onFailure { Log.w(TAG, "唤起主界面失败", it) }
    }

    /** 长按悬浮球：展开/收起幽灵画中画（需要已授权截屏，否则如实提示）。 */
    private fun toggleGhostPip() {
        if (com.shadow.allthings.vision.GhostPipService.isRunning) {
            com.shadow.allthings.vision.GhostPipService.stop(this)
            return
        }
        if (!com.shadow.allthings.vision.VisionHub.isCaptureReady()) {
            android.widget.Toast.makeText(
                this, "先授权截屏，幽灵窗才有真实画面", android.widget.Toast.LENGTH_SHORT
            ).show()
            return
        }
        com.shadow.allthings.vision.GhostPipService.start(this)
    }

    override fun onDestroy() {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AssistantBubbleService") {
            val view = bubble
            if (view != null) windowManager?.removeView(view)
        }
        bubble = null
        windowManager = null
        if (instance === this) instance = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "AssistantBubble"

        @Volatile private var instance: AssistantBubbleService? = null

        @Volatile var appInForeground: Boolean = false
            private set

        val isRunning: Boolean get() = instance != null

        /** 主界面 onResume/onStop 调用：前台隐藏、退后台才显示。 */
        fun onAppForeground(foreground: Boolean) {
            appInForeground = foreground
            instance?.updateVisibility()
        }

        fun start(context: Context) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AssistantBubbleService") {
                context.startService(Intent(context, AssistantBubbleService::class.java))
            }.onFailure { Log.w(TAG, "启动悬浮球失败", it) }
        }

        fun stop(context: Context) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AssistantBubbleService") {
                context.stopService(Intent(context, AssistantBubbleService::class.java))
            }.onFailure { Log.w(TAG, "停止悬浮球失败", it) }
        }
    }
}
