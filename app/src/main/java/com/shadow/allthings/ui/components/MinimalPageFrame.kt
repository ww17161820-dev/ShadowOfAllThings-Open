package com.shadow.allthings.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shadow.allthings.R
import com.shadow.allthings.ui.Page
import com.shadow.allthings.ui.ShadowViewModel
import com.shadow.allthings.ui.theme.ShadowHairline
import com.shadow.allthings.ui.theme.ShadowMuted
import com.shadow.allthings.ui.theme.ShadowSurfaceHigh
import com.shadow.allthings.ui.theme.ShadowText

/**
 * 五页共用的通用极简页面模板（全世界开源通用的页面骨架，无任何品牌/游戏/坐标硬编码）。
 *
 * 名称一律沿用 Page.label：意识 / 浏览器 / 适配器 / 知识库 / 武器库。
 * 每页只保留「标题 + 一行语义说明 + 该页该有的模板条 + 发丝分隔线」，
 * 平面、无渐变、无动画，全部为真实语义内容。
 * 意识页在最上方固定展示用户提供的影子意识图纸，占可用高度 30%，图纸内容原样保留。
 */
@Composable
fun MinimalPageFrame(
    page: Page,
    vm: ShadowViewModel,
    content: @Composable () -> Unit
) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val bannerHeight = maxHeight * 0.3f
        Column(modifier = Modifier.fillMaxSize()) {
            if (page == Page.SUBJECT) {
                // 意识页顶部 30%：图纸原样保留，图纸下方同一块 30% 内是本体的真实回合状态。
                // 轻触整块即向它下语音指令，说话（VoiceStreamBridge）与动手（UniversalAgentRunner）
                // 都从 send() 这一条链出来，图纸不是静态贴图，平面近黑且不含动画与三维视口。
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(bannerHeight)
                        .background(Color(0xFF000000))
                        .clickable { vm.onConsciousnessTap() }
                ) {
                    Box(modifier = Modifier.fillMaxWidth().weight(0.74f)) {
                        Image(
                            painter = painterResource(R.drawable.shadow_consciousness),
                            contentDescription = "影子意识",
                            contentScale = ContentScale.Fit,
                            alignment = Alignment.Center,
                            modifier = Modifier.fillMaxSize()
                        )
                        // 操作小窗：它玩游戏/点这个点那个时，在图纸右下角实时回显它正在操作的画面。
                        // 有虚拟屏时优先取后台 App 的虚拟屏帧，没有时回退无障碍原生截屏；待机自动收起。
                        OperationMiniWindow(
                            vm = vm,
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(end = 8.dp, bottom = 6.dp)
                                .size(width = 92.dp, height = 68.dp)
                        )
                    }
                    ConsciousnessTurnStrip(vm, Modifier.fillMaxWidth().weight(0.26f))
                }
            }
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                Text(page.label, color = ShadowText, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Text(semanticHint(page), color = ShadowMuted, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp))
            }
            SemanticTemplateBar(page)
            BoxDivider()
            androidx.compose.foundation.layout.Box(modifier = Modifier.weight(1f)) {
                content()
            }
        }
    }
}

/**
 * 影子意识本体的回合状态条（仍在顶部 30% 之内，纯文字、平面、无动画）。
 * 四行分别来自唯一权威真源：生命相位 / 用户指令 / 真实发声原话 / 真实执行链末步。
 */
@Composable
private fun ConsciousnessTurnStrip(vm: ShadowViewModel, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.padding(horizontal = 12.dp, vertical = 3.dp),
        verticalArrangement = Arrangement.spacedBy(1.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "影子意识 · ${vm.digitalPhase.label}",
                color = ShadowText, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f), maxLines = 1
            )
            Text(if (vm.voiceListening) "正在听" else "轻触说话", color = ShadowMuted, fontSize = 9.5.sp)
        }
        Text(
            "你：${vm.consciousnessCommand.ifBlank { "直接说话或输入指令" }}",
            color = ShadowMuted, fontSize = 9.sp, maxLines = 1
        )
        Text(
            "它说：${vm.lastSpokenLine.ifBlank { "待命中" }}",
            color = com.shadow.allthings.ui.theme.ShadowCyan, fontSize = 9.sp, maxLines = 1
        )
        Text(
            "它做：${vm.consciousnessAction.ifBlank { "待命" }}",
            color = com.shadow.allthings.ui.theme.ShadowViolet, fontSize = 9.sp, maxLines = 1
        )
    }
}

/** 每页按自身语义给出一行说明，让浏览器像浏览器、图书馆像图书馆。 */
private fun semanticHint(page: Page): String = when (page) {
    Page.SUBJECT -> "意识 · 本地对话与记忆，端侧 Gemma 3 1B 实时推理"
    Page.BROWSER -> "浏览器 · 地址栏、网页渲染与本地检索"
    Page.LINK -> "适配器 · 链路、设备与连接状态"
    Page.KNOWLEDGE -> "知识库 · 图书馆式目录、书架与全文检索"
    Page.ARSENAL -> "武器库 · 工具分类、能力清单与调用记录"
}

/** 极简语义模板条：纯文字标签，无控件、无假交互。 */
@Composable
private fun SemanticTemplateBar(page: Page) {
    val fields = when (page) {
        Page.SUBJECT -> listOf("对话", "记忆", "推理")
        Page.BROWSER -> listOf("地址栏", "网页", "前进 / 后退", "刷新")
        Page.LINK -> listOf("链路", "设备", "状态")
        Page.KNOWLEDGE -> listOf("目录", "书架", "检索")
        Page.ARSENAL -> listOf("分类", "工具", "调用")
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        fields.forEach { label ->
            Text(
                text = label,
                color = ShadowMuted,
                fontSize = 10.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(5.dp))
                    .background(ShadowSurfaceHigh)
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            )
        }
    }
}

@Composable
private fun BoxDivider() {
    androidx.compose.foundation.layout.Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(ShadowHairline)
    )
}
