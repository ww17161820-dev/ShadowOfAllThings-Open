package com.shadow.allthings.ui.components

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.core.content.FileProvider
import com.shadow.allthings.ui.ShadowViewModel
import com.shadow.allthings.ui.theme.ShadowAmber
import com.shadow.allthings.ui.theme.ShadowCyan
import com.shadow.allthings.ui.theme.ShadowGreen
import com.shadow.allthings.ui.theme.ShadowMuted
import com.shadow.allthings.ui.theme.ShadowRed
import com.shadow.allthings.ui.theme.ShadowSurface
import com.shadow.allthings.ui.theme.ShadowSurfaceHigh
import com.shadow.allthings.ui.theme.ShadowViolet
import java.io.File

/**
 * FFmpeg 成片向导：选视频 → 裁剪 / 缩放 / 抽音 → 导出并分享。
 *
 * 所有执行都走 [com.shadow.allthings.media.FfmpegChannel] 真跑；
 * 未导入 ffmpeg 或参数非法时，结果区如实显示失败原因，不伪造成功。
 */
@Composable
fun FfmpegWizardDialog(vm: ShadowViewModel) {
    val context = LocalContext.current
    val videoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) vm.pickFfmpegInput(uri) }

    Dialog(onDismissRequest = { vm.closeFfmpegWizard() }) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.96f)
                .height(600.dp)
                .clip(RoundedCornerShape(0.dp))
                .background(ShadowSurface)
                .border(1.dp, ShadowAmber.copy(alpha = 0.4f), RoundedCornerShape(0.dp))
                .padding(18.dp)
        ) {
            Text("FFmpeg 成片向导", color = ShadowAmber, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(2.dp))
            Text("1 选视频 → 2 选操作 → 3 导出成片", color = ShadowMuted, fontSize = 10.5.sp)
            Spacer(Modifier.height(10.dp))

            Column(modifier = Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                Text("① 选择视频", color = ShadowCyan, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    WizardPill(
                        if (vm.ffmpegInputName.isBlank()) "从相册选视频" else "重新选择",
                        ShadowCyan
                    ) { videoPicker.launch(arrayOf("video/*")) }
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    if (vm.ffmpegInputName.isBlank()) "尚未选择视频（会先复制到应用私有目录再处理）"
                    else "已选：${vm.ffmpegInputName}",
                    color = ShadowMuted, fontSize = 10.sp, lineHeight = 15.sp
                )

                Spacer(Modifier.height(14.dp))
                Text("② 选择操作", color = ShadowCyan, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("trim" to "裁剪", "scale" to "缩放", "audio" to "抽音").forEach { (key, label) ->
                        WizardPill(
                            label,
                            if (vm.ffmpegMode == key) ShadowGreen else ShadowMuted
                        ) { vm.selectFfmpegMode(key) }
                    }
                }
                Spacer(Modifier.height(6.dp))
                when (vm.ffmpegMode) {
                    "trim" -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        NumberField(vm.ffmpegStartMs, { vm.ffmpegStartMs = it }, "起始（毫秒）", Modifier.weight(1f))
                        NumberField(vm.ffmpegDurationMs, { vm.ffmpegDurationMs = it }, "时长（毫秒）", Modifier.weight(1f))
                    }
                    "scale" -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        NumberField(vm.ffmpegWidth, { vm.ffmpegWidth = it }, "宽（px）", Modifier.weight(1f))
                        NumberField(vm.ffmpegHeight, { vm.ffmpegHeight = it }, "高（px）", Modifier.weight(1f))
                    }
                    else -> Text(
                        "抽取音轨为 .m4a（AAC 160k），视频轨丢弃。",
                        color = ShadowMuted, fontSize = 10.sp, lineHeight = 15.sp
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    when (vm.ffmpegMode) {
                        "trim" -> "无损裁剪走 -c copy，不重编码，速度快且画质零损失。"
                        "scale" -> "缩放走 libx264 veryfast crf23 + AAC 128k，宽高自动取偶数。"
                        else -> "抽音只保留音轨，适合提取背景音乐或做语音素材。"
                    },
                    color = ShadowMuted, fontSize = 10.sp, lineHeight = 15.sp
                )

                Spacer(Modifier.height(14.dp))
                Text("③ 导出与分享", color = ShadowCyan, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    WizardPill(
                        if (vm.ffmpegBusy) "执行中…" else "开始导出",
                        ShadowAmber
                    ) { vm.runFfmpegTask() }
                    WizardPill("分享成片", ShadowViolet) { shareOutput(context, vm.ffmpegOutputPath) }
                    WizardPill("重新检测 ffmpeg", ShadowMuted) { vm.refreshFfmpeg() }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    vm.ffmpegResult.ifBlank { "结果会显示在这里。" },
                    color = if (vm.ffmpegResult.startsWith("❌")) ShadowRed
                    else if (vm.ffmpegResult.startsWith("✅")) ShadowGreen else ShadowMuted,
                    fontSize = 10.5.sp, lineHeight = 16.sp
                )
                if (vm.ffmpegOutputPath.isNotBlank()) {
                    Spacer(Modifier.height(3.dp))
                    Text("输出：${vm.ffmpegOutputPath}", color = ShadowMuted, fontSize = 9.5.sp, lineHeight = 14.sp)
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "ffmpeg 二进制需自备（设置 → 导入 ffmpeg）；未导入时裁剪/缩放/抽音会明确报缺失，只保留 MediaMuxer 无损封装。",
                    color = ShadowMuted, fontSize = 9.5.sp, lineHeight = 14.sp
                )
            }

            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                WizardPill("关闭", ShadowMuted) { vm.closeFfmpegWizard() }
            }
        }
    }
}

private fun shareOutput(context: android.content.Context, path: String) {
    if (path.isBlank()) return
    val file = File(path)
    if (!file.isFile) return
    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FfmpegWizardDialog") {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
        val send = Intent(Intent.ACTION_SEND).apply {
            type = if (file.extension.lowercase() == "m4a") "audio/mp4" else "video/mp4"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "影子意识 · ${file.name}")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, "导出成片"))
    }.onFailure {
        android.widget.Toast.makeText(context, "分享失败：${it.message}", android.widget.Toast.LENGTH_LONG).show()
    }
}

@Composable
private fun NumberField(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = modifier,
        singleLine = true,
        label = { Text(label, fontSize = 10.sp) },
        textStyle = MaterialTheme.typography.bodyMedium,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
        shape = RoundedCornerShape(0.dp),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = ShadowSurfaceHigh,
            unfocusedContainerColor = ShadowSurfaceHigh,
            focusedIndicatorColor = ShadowCyan.copy(alpha = 0.4f),
            unfocusedIndicatorColor = Color.Transparent
        )
    )
}

@Composable
private fun WizardPill(text: String, color: Color, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(0.dp))
            .background(color.copy(alpha = 0.15f))
            .border(1.dp, color.copy(alpha = 0.45f), RoundedCornerShape(0.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp)
    ) {
        Text(text, color = color, fontSize = 12.sp)
    }
}
