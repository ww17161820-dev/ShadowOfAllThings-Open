package com.shadow.allthings.game

import android.content.Context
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
 *  3. 最多同时 3 个实例，避免显存与解码器耗尽。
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
}
