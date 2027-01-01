package com.shadow.allthings.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shadow.allthings.ui.ShadowViewModel
import com.shadow.allthings.ui.theme.ShadowHairline
import com.shadow.allthings.ui.theme.ShadowMuted
import com.shadow.allthings.ui.theme.ShadowText
import com.shadow.allthings.vision.ScreenCaptureService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/**
 * 操作小窗：顶部 30% 本体图纸右下角的一块很小窗口，就是这台手机屏幕的实时镜像。
 *
 * 和 scrcpy / droidVNC-NG 同一套原理（全在端侧，零云端、零 Root）：
 *  1. 画面：ScreenCaptureService 的投屏连续帧（ScreenCaptureService.currentFrame），
 *     整屏等比缩放显示在小窗里，约 120ms 刷一帧；用户授权一次即可，不落盘、不上传；
 *  2. 点击：小窗内点 (x, y) → ScreenMirrorMapping 反算成全屏像素 → 无障碍 dispatchGesture
 *     真正点下去（vm.tapMirrorWindow），手机随之同步响应，像人拿着手机点一样；
 *  3. 未授权镜像时：如实提示「点此授权镜像」，点击小窗即拉起一次性投屏授权；
 *     它自己在做事（听/想/做/说/挂机）时仍可回退无障碍缩略帧看个大概；
 *  4. 待机且无镜像时不取景；平面近黑，无动画/渐变/三维视口，小窗固定 92×68dp。
 */
@Composable
fun OperationMiniWindow(vm: ShadowViewModel, modifier: Modifier = Modifier) {
    val active = vm.operationWindowActive
    var frame by remember { mutableStateOf<Bitmap?>(null) }
    var mirrorLive by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var wPx by remember { mutableStateOf(0f) }
    var hPx by remember { mutableStateOf(0f) }

    // 实时镜像帧：镜像会话存活时按 120ms 读连续帧缓存；未授权时退回活动期缩略帧。
    LaunchedEffect(active) {
        while (isActive) {
            val mirroring = ScreenCaptureService.isMirroring()
            mirrorLive = mirroring
            if (mirroring) {
                val live = ScreenCaptureService.currentFrame()
                if (live != null) {
                    frame = live
                    failed = false
                }
                delay(120L)
            } else if (active) {
                val shot = withContext(Dispatchers.IO) {
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("OperationMiniWindow") {
                        com.shadow.allthings.vision.VisionHub.captureOperationThumb(360)
                    }.getOrNull()
                }
                if (shot != null) {
                    frame = shot
                    failed = false
                } else if (frame == null) {
                    failed = true
                }
                delay(900L)
            } else {
                frame = null
                failed = false
                delay(400L)
            }
        }
    }

    // 同步反馈只停留 1.6 秒，随后让回给真实动作条。
    LaunchedEffect(vm.mirrorHint) {
        if (vm.mirrorHint.isNotBlank()) {
            delay(1600L)
            vm.clearMirrorHint()
        }
    }

    Box(
        modifier
            .clip(RoundedCornerShape(0.dp))
            .background(Color(0xFF000000))
            .border(1.dp, ShadowHairline, RoundedCornerShape(0.dp))
            .onSizeChanged {
                wPx = it.width.toFloat()
                hPx = it.height.toFloat()
            }
            .pointerInput(wPx, hPx) {
                detectTapGestures { offset ->
                    // 小窗里点哪里，真机就点哪里：坐标反算后由无障碍手势真正注入。
                    vm.tapMirrorWindow(offset.x, offset.y, wPx, hPx)
                }
            }
            .semantics { contentDescription = "手机屏幕镜像小窗，点哪里真机就点哪里" }
    ) {
        val bitmap = frame
        val image = remember(bitmap) {
            bitmap?.takeIf { !it.isRecycled }?.asImageBitmap()
        }
        if (image != null) {
            Image(
                bitmap = image,
                contentDescription = "手机屏幕镜像",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )
        } else if (!mirrorLive) {
            Text(
                if (failed) "无法取景" else "点此授权镜像",
                color = ShadowMuted,
                fontSize = 8.sp,
                modifier = Modifier.align(Alignment.Center)
            )
        }
        Text(
            text = when {
                vm.mirrorHint.isNotBlank() -> vm.mirrorHint
                !mirrorLive -> "未授权 · 点我开镜像"
                else -> vm.operationWindowAction.ifBlank { vm.digitalPhase.label }
            },
            color = ShadowText,
            fontSize = 7.5.sp,
            maxLines = 1,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Color(0xE6000000))
                .padding(horizontal = 4.dp, vertical = 1.dp)
        )
    }
}
