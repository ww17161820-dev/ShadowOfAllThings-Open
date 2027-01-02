package com.shadow.allthings.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shadow.allthings.automation.AccessibilityBridge
import com.shadow.allthings.core.CapabilityRegistry
import com.shadow.allthings.spatial.Spatial3DMode
import com.shadow.allthings.ui.components.CrossPageStatusStrip
import com.shadow.allthings.ui.components.MinimalStructureCard
import com.shadow.allthings.ui.theme.ShadowMuted
import com.shadow.allthings.ui.theme.ShadowViolet
import com.shadow.feature.arsenal.ArsenalScreen

/**
 * 批次 F4：app 侧路由壳。
 * 把投影后的单一 UiState、动作实现（ViewModel 实现 ArsenalActions）与跨页唯一状态条 /
 * 第 35 卡能力轮盘 / 无障碍方位辅助面板接到 :feature:arsenal，
 * 页面模块本身不反向依赖 app（能力总线、无障碍桥与 3D 结构卡仍留在 app）。
 */
@Composable
fun ArsenalRoute(
    vm: ShadowViewModel,
    authenticate: (String, String, (Boolean) -> Unit) -> Unit = { _, _, _ -> }
) {
    ArsenalScreen(
        state = vm.arsenalUiState,
        actions = vm,
        authenticate = authenticate,
        statusStrip = { CrossPageStatusStrip(vm, "arsenal") },
        wheelSection = { tab, onSelectTab ->
            val wheelNodes = CapabilityRegistry.all.map { "${it.index}. ${it.title}" }
            // 列表密集页签默认收起 3D 轮盘：真机 360x640 上轮盘占 176dp，会把全网库/工具箱/职业卡列表挤成 0 高度
            // v5.2.4：技能卡/错题本两个列表页签也默认收起——3D 画布会盖住卡片并抢点击
            var wheelOpen by remember(tab) {
                mutableStateOf(tab !in setOf(0, 1, 6, 7, 8, 10, 11))
            }
            if (wheelOpen) {
                MinimalStructureCard(
                    mode = Spatial3DMode.TACTICAL_WHEEL,
                    title = "全能执行兵器 · 能力清单",
                    hint = "轮盘绑定 ${wheelNodes.size} 张真实能力卡，轻触槽位即跳转对应页签",
                    height = 176.dp,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                    altMode = Spatial3DMode.GAME_ASSIST,
                    altLabel = "辅助视角",
                    labels = wheelNodes,
                    onNodeTap = { index -> onSelectTab(index % 12) }
                )
            } else {
                Text(
                    "▸ 能力清单已收起 · 轮盘绑定 ${wheelNodes.size} 张真实能力卡 · 轻触展开",
                    color = ShadowViolet, fontSize = 10.5.sp,
                    modifier = Modifier
                        .padding(horizontal = 18.dp, vertical = 6.dp)
                        .clickable { wheelOpen = true }
                )
            }
        },
        assistRow = {
            // 2.1.1 P0-1：辅助视角真实调用 AccessibilityBridge 方位估算与平滑拉视角
            var assistMsg by remember { mutableStateOf("") }
            var assistTick by remember { mutableIntStateOf(0) }
            LaunchedEffect(assistTick) {
                if (assistTick > 0) {
                    val result = AccessibilityBridge.gameSmoothTurn(18f)
                    assistMsg = result.second
                }
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "方位估算",
                    color = ShadowViolet, fontSize = 10.sp,
                    modifier = Modifier.clickable {
                        assistMsg = AccessibilityBridge.gameBearing(640f, 900f)?.label
                            ?: "无障碍服务未就绪，无法估算方位"
                    }
                )
                Spacer(Modifier.weight(1f))
                Text(
                    "拟人化平滑拉视角",
                    color = ShadowViolet, fontSize = 10.sp,
                    modifier = Modifier.clickable { assistTick++ }
                )
            }
            if (assistMsg.isNotBlank()) {
                Text(
                    assistMsg, color = ShadowMuted, fontSize = 9.sp,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 2.dp)
                )
            }
        }
    )
}
