package com.shadow.allthings.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shadow.allthings.ui.LocalShadowRuntime
import com.shadow.allthings.core.CapabilityGuard
import com.shadow.allthings.perception.PerceptionHub
import com.shadow.allthings.ui.theme.ShadowCyan
import com.shadow.allthings.ui.theme.ShadowGreen
import com.shadow.allthings.ui.theme.ShadowMuted
import com.shadow.allthings.ui.theme.ShadowRed
import com.shadow.allthings.ui.theme.ShadowSurfaceHigh
import com.shadow.allthings.ui.theme.ShadowViolet
import com.shadow.allthings.vision.ReflexRuntime
import com.shadow.allthings.vision.ScreenCaptureService
import com.shadow.allthings.vision.VisionHub
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 感官 · 毫秒级快通道控制台。
 *
 * 诚实口径（每一条都能被下面的按钮现场验证）：
 * · 屏幕流走 MediaProjection 虚拟屏逐帧推送，未授权时这里会直接说「未授权」，不会假装有帧；
 * · 反射快通道默认关闭，必须先在模板库有图标、再手动武装，才会在帧内开火；
 * · 感知四级优先级现场跑一遍，命中哪一级、用了多久、跳过了谁，全部如实打印；
 * · 模型权重（YOLO/OCR/ASR）一律外置按需下载，未下载就不显示为可用。
 */
@Composable
fun SensesConsole() {
    val rt = LocalShadowRuntime.current
    if (!rt.ready) {
        Text("感官控制台：启动尚未完成，稍后再打开。", color = ShadowMuted, fontSize = 9.5.sp, modifier = Modifier.padding(6.dp))
        return
    }
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf("") }
    var perception by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            .clip(RoundedCornerShape(0.dp))
            .background(ShadowSurfaceHigh.copy(alpha = 0.65f))
            .border(1.dp, ShadowCyan.copy(alpha = 0.25f), RoundedCornerShape(0.dp))
            .padding(10.dp)
    ) {
        Text("感官 · 毫秒级快通道", color = ShadowCyan, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(4.dp))
        val captureReady = runCatching { VisionHub.isCaptureReady() }.getOrDefault(false) ||
            runCatching { ScreenCaptureService.instance?.isActive() == true }.getOrDefault(false)
        Text(
            "屏幕流（MediaProjection）：${if (captureReady) "已授权 · 逐帧推送" else "未授权（点权限总控台开启屏幕捕捉）"}\n" +
                "反射快通道：${if (ReflexRuntime.armed) "已武装" else "未武装"} · 能力卡 " +
                "${if (CapabilityGuard.isOn("reflex_fast", false)) "开" else "关"} · 决策预算 30ms\n" +
                "识屏 OCR 能力卡：${if (CapabilityGuard.isOn("vision_ocr", false)) "开" else "关"}｜" +
                "感知顺序：无障碍 → 结构记忆 → OCR → 模板",
            color = ShadowMuted, fontSize = 9.5.sp, lineHeight = 14.sp
        )
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SenseBtn("武装反射（用模板库图标）", ShadowGreen) {
                status = runCatching {
                    ReflexRuntime.arm(rt.templates)
                }.getOrElse { "武装失败：${it.javaClass.simpleName} ${it.message.orEmpty()}" }
            }
            SenseBtn("关闭反射", ShadowMuted) {
                ReflexRuntime.disarm()
                status = "已关闭反射快通道：不再对任何帧开火"
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SenseBtn(if (busy) "感知中…" else "现场感知（四级优先级 + 版面）", ShadowCyan) {
                if (busy) return@SenseBtn
                busy = true
                scope.launch {
                    perception = withContext(Dispatchers.IO) {
                        runCatching { PerceptionHub.observe(deepVision = true, runtime = rt).report() }
                            .getOrElse { "感知失败：${it.javaClass.simpleName} ${it.message.orEmpty()}" }
                    }
                    busy = false
                }
            }
            SenseBtn("刷新通道状态", ShadowViolet) {
                status = ReflexRuntime.status()
            }
        }
        Spacer(Modifier.height(6.dp))
        if (status.isNotBlank()) {
            Text(status, color = if (status.startsWith("武装失败")) ShadowRed else ShadowGreen, fontSize = 9.5.sp, lineHeight = 14.sp)
            Spacer(Modifier.height(4.dp))
        }
        if (perception.isNotBlank()) {
            Text(perception, color = ShadowCyan, fontSize = 9.sp, lineHeight = 13.sp)
            Spacer(Modifier.height(4.dp))
        }
        Text(
            "说明：反射开火只认本帧真实匹配到的图标坐标；匹配不到就什么都不点。" +
                "多指并发由无障碍手势承担，Shizuku 仅作单点快路径；两者都不可用时动作会明确失败而不是假装成功。",
            color = ShadowMuted, fontSize = 9.sp, lineHeight = 13.sp
        )
    }
}

@Composable
private fun SenseBtn(label: String, color: androidx.compose.ui.graphics.Color, onClick: () -> Unit) {
    Text(
        label,
        color = color,
        fontSize = 9.5.sp,
        modifier = Modifier
            .clip(RoundedCornerShape(0.dp))
            .background(color.copy(alpha = 0.12f))
            .border(1.dp, color.copy(alpha = 0.45f), RoundedCornerShape(0.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp)
    )
}
