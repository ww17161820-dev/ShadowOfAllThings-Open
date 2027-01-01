package com.shadow.allthings.vision

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/**
 * 端侧推理 delegate 能力探测（对标 MobileClaw LiteRT-LM GPU/NPU delegate 探测）。
 *
 * 只做能力探测与契约声明，不替换 Gemma 4 原版权重、不替换 llama.cpp mtmd 内核，
 * 不引入任何云端模型 API。
 */
data class DelegateInfo(val id: String, val label: String, val available: Boolean, val note: String)

object LocalDelegateProbe {

    private var cached: List<DelegateInfo> = emptyList()

    fun probe(context: Context? = null): List<DelegateInfo> {
        val api = Build.VERSION.SDK_INT
        val vulkan = context?.runCatching {
            packageManager.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_COMPUTE)
        }?.getOrDefault(false) ?: false
        val nnapi = api >= 27
        val gpu = vulkan
        cached = listOf(
            DelegateInfo("cpu", "CPU 通用执行", true, "llama.cpp mtmd / ONNX CPU 始终可用，8G 内存流畅"),
            DelegateInfo(
                "nnapi", "NNAPI 神经 delegate", nnapi,
                if (nnapi) "Android ${api} 声明 NNAPI 能力，ONNX 专项算子可按需启用" else "系统版本不支持 NNAPI"
            ),
            DelegateInfo(
                "vulkan-gpu", "Vulkan GPU delegate", gpu,
                if (gpu) "检测到 Vulkan Compute，可直接承接视觉投影与检测算子" else "设备未声明 Vulkan Compute，回退 CPU"
            )
        )
        return cached
    }

    fun available(): List<DelegateInfo> = cached.ifEmpty { probe() }

    fun best(): String = available().firstOrNull { it.available }?.id ?: "cpu"

    fun summary(): String =
        "端侧 delegate：${available().filter { it.available }.joinToString(" / ") { it.label }}"
}
