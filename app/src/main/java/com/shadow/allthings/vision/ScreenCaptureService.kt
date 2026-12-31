package com.shadow.allthings.vision

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.shadow.allthings.ui.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * 真实截屏服务：MediaProjection + VirtualDisplay + ImageReader。
 * 需要用户一次性授权；授权后按需抓帧，不做常驻录屏（省电，也不存任何截图到磁盘）。
 */
class ScreenCaptureService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    @Volatile
    private var frameWidth = 0

    @Volatile
    private var frameHeight = 0

    @Volatile
    private var latestCachedFrame: Bitmap? = null

    private val frameThread by lazy {
        android.os.HandlerThread("shadow-vision-frames").apply { start() }
    }
    private val frameHandler by lazy { Handler(frameThread.looper) }

    @Volatile
    var lastError: String? = null
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, buildNotification())
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        val code = intent?.getIntExtra(EXTRA_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        val data: Intent? = intent?.let {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                it.getParcelableExtra(EXTRA_DATA, Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                it.getParcelableExtra(EXTRA_DATA)
            }
        }
        if (code == Activity.RESULT_OK && data != null) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ScreenCaptureService") { startProjection(code, data) }
                .onFailure {
                    lastError = "截屏授权失败：${it.message}"
                    Log.e(TAG, lastError.orEmpty(), it)
                }
        } else {
            lastError = "没有拿到截屏授权"
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        releaseProjection()
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun isActive(): Boolean = projection != null && imageReader != null

    /** 实时镜像流的最新一帧（MediaProjection 连续帧，不额外抓屏、不落盘）。 */
    fun latestFrame(): Bitmap? = latestCachedFrame?.takeIf { !it.isRecycled }

    /** 镜像帧尺寸 = 真机屏幕像素尺寸，用于小窗点击坐标同步映射。 */
    fun frameSize(): Pair<Int, Int> = frameWidth to frameHeight

    private fun startProjection(resultCode: Int, data: Intent) {
        releaseProjection()
        val manager = getSystemService(MediaProjectionManager::class.java)
        val mediaProjection = manager.getMediaProjection(resultCode, data)
            ?: throw IllegalStateException("系统未返回投屏会话")
        projection = mediaProjection
        mediaProjection.registerCallback(
            object : MediaProjection.Callback() {
                override fun onStop() {
                    releaseProjection()
                    stopSelf()
                }
            },
            handler
        )

        val metrics = resources.displayMetrics
        var width = metrics.widthPixels
        var height = metrics.heightPixels
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ScreenCaptureService") {
                val wm = getSystemService(WindowManager::class.java)
                val bounds = wm.currentWindowMetrics.bounds
                if (bounds.width() > 0 && bounds.height() > 0) {
                    width = bounds.width()
                    height = bounds.height()
                }
            }
        }
        if (width <= 0 || height <= 0) throw IllegalStateException("无法读取屏幕尺寸")
        frameWidth = width
        frameHeight = height

        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
        imageReader = reader
        // 连续帧监听：把每一帧送进 VisionRuntime，真实驱动光流运动追踪 + ROI 局部盯梢
        reader.setOnImageAvailableListener({ r ->
            val img = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ScreenCaptureService") { r.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ScreenCaptureService") {
                convert(img)?.let { bmp ->
                    latestCachedFrame = bmp
                    if (com.shadow.allthings.core.CapabilityGuard.isOn("optical_flow") ||
                        com.shadow.allthings.core.CapabilityGuard.isOn("roi_tracker")
                    ) {
                        VisionRuntime.onFrame(bmp)
                    }
                    // v2.3.5 高速纯原生屏幕特征：图标指纹 / 血条 / 冷却圈 / 小地图红点
                    if (com.shadow.allthings.core.CapabilityGuard.isOn("icon_fingerprint") ||
                        com.shadow.allthings.core.CapabilityGuard.isOn("hand_eye_loop") ||
                        com.shadow.allthings.core.CapabilityGuard.isOn("optical_flow")
                    ) {
                        FastScreenVisionEngine.analyzeBitmap(bmp)
                    }
                    // 5.1.1 毫秒级反射快通道：武装状态下帧内定位 → 决策 → 立即注入（默认关闭，需用户武装）
                    if (ReflexRuntime.armed &&
                        com.shadow.allthings.core.CapabilityGuard.isOn("reflex_fast", false)
                    ) {
                        ReflexRuntime.onFrame(bmp)
                    }
                }
            }
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ScreenCaptureService") { img.close() }
        }, frameHandler)
        virtualDisplay = mediaProjection.createVirtualDisplay(
            "shadow-vision",
            width,
            height,
            metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            handler
        )
        lastError = null
        Log.i(TAG, "截屏会话已建立 ${width}x$height")
    }

    /** 抓取当前屏幕；最多等 1.5 秒等首帧，失败返回 null。 */
    suspend fun grab(): Bitmap? = withContext(Dispatchers.IO) {
        val reader = imageReader ?: return@withContext null
        // 帧监听器已在持续缓存最新帧，优先直接返回，避免与 listener 抢 buffer
        latestCachedFrame?.let { return@withContext it }
        val deadline = SystemClock.uptimeMillis() + 1500
        var image: Image? = null
        while (SystemClock.uptimeMillis() < deadline) {
            image = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ScreenCaptureService") { reader.acquireLatestImage() }.getOrNull()
            if (image != null) break
            latestCachedFrame?.let { return@withContext it }
            delay(40)
        }
        val img = image
        if (img != null) {
            val bmp = convert(img)
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ScreenCaptureService") { img.close() }
            return@withContext bmp
        }
        latestCachedFrame
    }

    private fun convert(image: Image): Bitmap? {
        val plane = image.planes.firstOrNull() ?: return null
        val width = frameWidth
        val height = frameHeight
        if (width <= 0 || height <= 0) return null
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * width
        val paddedWidth = width + rowPadding / pixelStride
        val padded = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888)
        padded.copyPixelsFromBuffer(buffer)
        return if (paddedWidth == width) {
            padded
        } else {
            val cropped = Bitmap.createBitmap(padded, 0, 0, width, height)
            padded.recycle()
            cropped
        }
    }

    private fun releaseProjection() {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ScreenCaptureService") { imageReader?.setOnImageAvailableListener(null, null) }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ScreenCaptureService") { virtualDisplay?.release() }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ScreenCaptureService") { imageReader?.close() }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ScreenCaptureService") { VisionRuntime.reset() }
        latestCachedFrame = null
        virtualDisplay = null
        imageReader = null
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ScreenCaptureService") { projection?.stop() }
        projection = null
        frameWidth = 0
        frameHeight = 0
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "影子看屏", NotificationManager.IMPORTANCE_LOW).apply {
                description = "截图与本地 OCR 识别期间显示"
                setShowBadge(false)
            }
        )
    }

    private fun buildNotification() = NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(android.R.drawable.ic_menu_view)
        .setContentTitle("影子意识 · 看屏已授权")
        .setContentText("仅在你触发识别时抓取当前画面，截图不上传、不落盘")
        .setOngoing(true)
        .setPriority(NotificationCompat.PRIORITY_LOW)
        .setContentIntent(
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        )
        .addAction(0, "停止看屏", stopIntent())
        .build()

    private fun stopIntent(): PendingIntent = PendingIntent.getService(
        this,
        1,
        Intent(this, ScreenCaptureService::class.java).setAction(ACTION_STOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    companion object {
        private const val TAG = "ShadowVision"
        private const val CHANNEL_ID = "shadow_vision"
        private const val NOTIFICATION_ID = 4301

        const val ACTION_STOP = "com.shadow.allthings.vision.STOP"
        const val EXTRA_CODE = "screen_code"
        const val EXTRA_DATA = "screen_data"

        @Volatile
        var instance: ScreenCaptureService? = null
            private set

        fun stop(context: Context) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ScreenCaptureService") {
                context.startService(
                    Intent(context, ScreenCaptureService::class.java).setAction(ACTION_STOP)
                )
            }
        }

        /** 实时镜像是否已建立（用户已授权投屏且会话存活）。 */
        fun isMirroring(): Boolean = instance?.isActive() == true

        /** 小窗读取实时镜像帧：不是截屏，是 MediaProjection 连续帧缓存里的最新一帧。 */
        fun currentFrame(): Bitmap? = instance?.latestFrame()

        /** 实时镜像帧尺寸；未建立镜像时为 (0, 0)。 */
        fun currentFrameSize(): Pair<Int, Int> = instance?.frameSize() ?: (0 to 0)
    }
}
