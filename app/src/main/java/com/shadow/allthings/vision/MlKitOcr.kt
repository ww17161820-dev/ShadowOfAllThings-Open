package com.shadow.allthings.vision

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * v5.2.4 第 1 节：真眼睛（对标 OmniParser + ML Kit）。
 *
 * ML Kit 中文文字识别走 Google Play Services **动态下发模型**，权重不进 APK，
 * 不违反「0 模型铁律」（assets 内不新增任何模型权重文件，见 LivingIronLaw.weightViolations）。
 * 无 GMS 或识别失败时返回 null，由 [OcrEngine] 回落纯像素模板，绝不编造。
 */
object MlKitOcr {

    data class Line(
        val text: String,
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
        val confidence: Float
    )

    private val recognizer by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }

    /** 识别失败返回 null；成功但无文字返回空列表（由调用方决定是否回落）。 */
    suspend fun recognize(bitmap: Bitmap): List<Line>? = suspendCancellableCoroutine { cont ->
        val image = runCatching { InputImage.fromBitmap(bitmap, 0) }.getOrNull()
        if (image == null) {
            if (cont.isActive) cont.resume(null)
            return@suspendCancellableCoroutine
        }
        runCatching {
            recognizer.process(image)
                .addOnSuccessListener { text ->
                    if (!cont.isActive) return@addOnSuccessListener
                    val out = ArrayList<Line>(16)
                    text.textBlocks.forEach { block ->
                        block.lines.forEach { line ->
                            val r = line.boundingBox
                            out.add(
                                Line(
                                    text = line.text,
                                    left = r?.left ?: 0,
                                    top = r?.top ?: 0,
                                    right = r?.right ?: 0,
                                    bottom = r?.bottom ?: 0,
                                    confidence = 1.0f
                                )
                            )
                        }
                    }
                    cont.resume(out)
                }
                .addOnFailureListener { if (cont.isActive) cont.resume(null) }
        }.onFailure { if (cont.isActive) cont.resume(null) }
    }
}
