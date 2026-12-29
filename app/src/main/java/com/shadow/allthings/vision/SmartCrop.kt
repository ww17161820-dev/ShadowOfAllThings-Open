package com.shadow.allthings.vision

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint

/**
 * Smart-Crop：敏感区域涂黑 + 局部裁剪放大识图。
 *
 * 全部在本机内存里完成，不落盘、不上传；只对传入的位图副本动手，原图不被修改。
 */
object SmartCrop {

    /** 把敏感矩形涂成纯黑，返回新位图；没有敏感区时原样返回（零拷贝）。 */
    fun mask(source: Bitmap, boxes: List<CropBox>, color: Int = Color.BLACK): Bitmap {
        if (boxes.isEmpty()) return source
        val out = source.copy(Bitmap.Config.ARGB_8888, true) ?: return source
        val canvas = Canvas(out)
        val paint = Paint().apply {
            this.color = color
            style = Paint.Style.FILL
        }
        boxes.forEach { box ->
            if (!box.isEmpty) {
                canvas.drawRect(
                    box.left.toFloat(), box.top.toFloat(),
                    box.right.toFloat(), box.bottom.toFloat(),
                    paint
                )
            }
        }
        return out
    }

    /**
     * 裁剪 + 按需放大：小字放大到 2 倍提高 OCR 命中率，超长边按 [maxSide] 缩回。
     * 返回裁剪图与它在原图中的位置（用于把识别坐标还原回全屏）。
     */
    fun cropAndScale(
        source: Bitmap,
        box: CropBox,
        maxSide: Int = 1280
    ): Pair<Bitmap, CropBox> {
        val safe = SmartCropPolicy.clamp(box, source.width, source.height)
        if (safe.isEmpty) return source to CropBox(0, 0, source.width, source.height)
        val cropped = Bitmap.createBitmap(source, safe.left, safe.top, safe.width, safe.height)
        val scale = SmartCropPolicy.scaleFor(safe, maxSide)
        if (scale == 1f) return cropped to safe
        val scaled = Bitmap.createScaledBitmap(
            cropped,
            (safe.width * scale).toInt().coerceAtLeast(1),
            (safe.height * scale).toInt().coerceAtLeast(1),
            true
        )
        return scaled to safe
    }
}
