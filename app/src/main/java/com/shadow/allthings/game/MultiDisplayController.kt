package com.shadow.allthings.game

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.util.Log
import com.shadow.allthings.privilege.ShizukuBridge

/**
 * 隐形虚拟屏多开：VirtualDisplay + ImageReader 私有渲染/抓帧通道。
 *
 * 能力边界（如实标注，不夸大）：
 *  1. 普通应用可以创建「私有虚拟屏」并抓帧，但没有系统权限无法把第三方应用投放到该屏；
 *  2. 跨应用多开需要 Shizuku 通道执行 `am start --display <id>`，未授权时直接返回失败原因；
 *  3. 虚拟屏里的点击/滑动同样只能走 Shizuku `input -d <id>`，无障碍手势只作用于默认屏；
 *  4. 最多同时 3 个实例，避免显存与解码器耗尽。
 *
 * 「交付后台 App」的完整闭环：
 *   create 建屏（普通装机可建）→ launchOnDisplay 经 Shizuku 把 App 投进去 →
 *   grabTopFrame 从 ImageReader 取真实帧给顶部 30% 小窗回显 → tapOnDisplay/swipeOnDisplay 用
 *   `input -d <id>` 往虚拟屏注入触控。任一环缺 Shizuku 授权都会如实失败，不回退成假画面。
 */
object MultiDisplayController {

    private const val TAG = "ShadowMultiDisplay"
    private const val MAX_INSTANCES = 3

    data class Spec(val width: Int, val height: Int, val dpi: Int)

    data class Instance(
        val name: String,
        val displayId: Int,
        val width: Int,
        val height: Int,
        val dpi: Int
    )

    data class Result(val ok: Boolean, val detail: String, val instance: Instance? = null)

    private val displays = LinkedHashMap<String, VirtualDisplay>()
    private val readers = LinkedHashMap<String, ImageReader>()
    private val specs = LinkedHashMap<String, Spec>()

    /** 尺寸夹取：宽高 320~3840 且取偶数，DPI 120~640。 */
    fun sanitize(width: Int, height: Int, dpi: Int): Spec {
        val w = (width.coerceIn(320, 3840) / 2) * 2
        val h = (height.coerceIn(320, 3840) / 2) * 2
        return Spec(w, h, dpi.coerceIn(120, 640))
    }

    fun create(context: Context, name: String, width: Int, height: Int, dpi: Int): Result {
        if (displays.size >= MAX_INSTANCES) {
            return Result(false, "已达上限：最多同时 $MAX_INSTANCES 个隐形虚拟屏")
        }
        val label = name.trim().ifBlank { "shadow-multi-${displays.size + 1}" }
        if (displays.containsKey(label)) return Result(false, "实例「$label」已存在")
        val spec = sanitize(width, height, dpi)
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MultiDisplayController") {
            val manager = context.getSystemService(DisplayManager::class.java)
                ?: return Result(false, "系统未提供 DisplayManager")
            val reader = ImageReader.newInstance(
                spec.width, spec.height, PixelFormat.RGBA_8888, 2
            )
            val display = manager.createVirtualDisplay(
                label,
                spec.width,
                spec.height,
                spec.dpi,
                reader.surface,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY,
                null,
                null
            )
            if (display == null) {
                reader.close()
                return Result(false, "系统拒绝创建虚拟屏（该机型可能不支持）")
            }
            displays[label] = display
            readers[label] = reader
            specs[label] = spec
            val id = display.display.displayId
            Result(
                true,
                "虚拟屏「$label」已创建：display=$id，${spec.width}x${spec.height} @${spec.dpi}dpi",
                Instance(label, id, spec.width, spec.height, spec.dpi)
            )
        }.getOrElse {
            Log.w(TAG, "创建虚拟屏失败", it)
            Result(false, "创建失败：${it.message ?: it.javaClass.simpleName}")
        }
    }

    fun list(): List<Instance> = displays.mapNotNull { (name, display) ->
        val spec = specs[name] ?: return@mapNotNull null
        Instance(name, display.display.displayId, spec.width, spec.height, spec.dpi)
    }

    fun release(name: String): Boolean {
        val display = displays.remove(name) ?: return false
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MultiDisplayController") { display.release() }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MultiDisplayController") { readers.remove(name)?.close() }
        specs.remove(name)
        return true
    }

    fun releaseAll() {
        displays.keys.toList().forEach { release(it) }
    }

    /**
     * 把目标应用投放到指定虚拟屏：需要 Shizuku 授权。
     * 成功与否都以系统返回为准，不伪造成功。
     */
    fun launchOnDisplay(name: String, packageName: String): Result {
        val display = displays[name] ?: return Result(false, "没有实例「$name」")
        val pkg = packageName.trim()
        if (pkg.isEmpty() || !pkg.contains('.')) return Result(false, "包名不合法：$packageName")
        val id = display.display.displayId
        val exec = ShizukuBridge.exec(
            "am start --display $id -a android.intent.action.MAIN " +
                "-c android.intent.category.LAUNCHER -p $pkg"
        )
        return if (exec.ok) {
            Result(true, "已请求在 display=$id 拉起 $pkg")
        } else {
            Result(
                false,
                "投放失败：${exec.output.ifBlank { "Shizuku 未授权或系统拒绝跨屏启动" }}"
            )
        }
    }

    /**
     * 从虚拟屏的 ImageReader 取一张真实帧并缩略，供顶部 30% 小窗回显「它在后台玩什么」。
     * 没有实例、没有新帧或系统回收时如实返回 null，绝不拼接假画面。
     */
    fun grabFrame(name: String, maxWidth: Int = 360): Bitmap? {
        val reader = readers[name] ?: return null
        val image = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MultiDisplayController") {
            reader.acquireLatestImage()
        }.getOrNull() ?: return null
        return try {
            val plane = image.planes[0]
            val buffer = plane.buffer.rewind()
            val pixelStride = plane.pixelStride.coerceAtLeast(1)
            val rowStride = plane.rowStride
            val w = image.width
            val h = image.height
            val rowPadding = (rowStride - pixelStride * w).coerceAtLeast(0)
            val srcW = w + rowPadding / pixelStride
            val src = Bitmap.createBitmap(srcW, h, Bitmap.Config.ARGB_8888)
            src.copyPixelsFromBuffer(buffer)
            val cropped = if (srcW != w) Bitmap.createBitmap(src, 0, 0, w, h) else src
            if (cropped !== src) src.recycle()
            val targetW = maxWidth.coerceAtLeast(120)
            if (cropped.width > targetW) {
                val scaledH = (cropped.height * targetW / cropped.width.toFloat()).toInt().coerceAtLeast(1)
                val scaled = Bitmap.createScaledBitmap(cropped, targetW, scaledH, true)
                cropped.recycle()
                scaled
            } else {
                cropped
            }
        } catch (t: Throwable) {
            Log.w(TAG, "虚拟屏取帧失败", t)
            null
        } finally {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MultiDisplayController") { image.close() }
        }
    }

    /** 取任一新近实例（按创建顺序第一个）的真实帧，给 30% 小窗做优先画面源。 */
    fun grabTopFrame(maxWidth: Int = 360): Bitmap? = displays.keys.firstOrNull()?.let { grabFrame(it, maxWidth) }

    /** 往指定虚拟屏注入一次点击：无障碍手势打不到虚拟屏，必须走 Shizuku 的 `input -d <id>`。 */
    fun tapOnDisplay(name: String, x: Float, y: Float): Result {
        val display = displays[name] ?: return Result(false, "没有实例「$name」")
        val id = display.display.displayId
        val exec = ShizukuBridge.exec("input -d $id tap ${x.toInt()} ${y.toInt()}")
        return if (exec.ok) {
            Result(true, "已在 display=$id 点击 (${x.toInt()},${y.toInt()})")
        } else {
            Result(false, "虚拟屏点击失败：${exec.output.ifBlank { "Shizuku 未授权或系统不支持 input -d" }}")
        }
    }

    /** 往指定虚拟屏注入一次滑动（摇杆/视角/翻页），坐标是虚拟屏自身坐标系。 */
    fun swipeOnDisplay(name: String, x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 200L): Result {
        val display = displays[name] ?: return Result(false, "没有实例「$name」")
        val id = display.display.displayId
        val exec = ShizukuBridge.exec(
            "input -d $id swipe ${x1.toInt()} ${y1.toInt()} ${x2.toInt()} ${y2.toInt()} ${durationMs.coerceIn(40L, 3_000L)}"
        )
        return if (exec.ok) {
            Result(true, "已在 display=$id 滑动 (${x1.toInt()},${y1.toInt()}) → (${x2.toInt()},${y2.toInt()})")
        } else {
            Result(false, "虚拟屏滑动失败：${exec.output.ifBlank { "Shizuku 未授权或系统不支持 input -d" }}")
        }
    }
}
