package com.shadow.allthings.ui

import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import com.shadow.allthings.spatial.Spatial3DMode
import com.shadow.allthings.ui.components.AnatomyCheckCard
import com.shadow.allthings.ui.components.CrossPageStatusStrip
import com.shadow.allthings.ui.components.MinimalStructureCard
import com.shadow.feature.link.LinkScreen

/**
 * 批次 F4：app 侧路由壳。
 * 把注入的单一 UiState、动作实现（ViewModel 实现 LinkActions）与跨页唯一状态条 /
 * 解剖体检卡 / 第 35 卡设备连接清单接到 :feature:link，页面模块本身不反向依赖 app。
 */
@Composable
fun LinkRoute(
    vm: ShadowViewModel,
    requireAuth: (String, String, (Boolean) -> Unit) -> Unit
) {
    val state = vm.linkUiState
    LinkScreen(
        state = state,
        actions = vm,
        requireAuth = requireAuth,
        statusStrip = { CrossPageStatusStrip(vm, "link") },
        anatomyCard = { AnatomyCheckCard(vm) },
        twinCard = {
            // 第 35 卡：设备连接清单（只绑定真实设备/协议节点；没有设备时显示空态提示，绝不塞写死的假节点）
            val twinTargets = state.twinTargets
            val twinNodes = state.twinNodes
            MinimalStructureCard(
                mode = Spatial3DMode.TWIN_SPACE,
                title = "全设备神经 · 设备连接清单",
                hint = if (twinNodes.isEmpty()) {
                    "当前没有真实设备节点：点下方「扫描局域网」开始发现"
                } else {
                    "轻触节点即对 ${twinNodes.size} 个真实设备节点发起探活/控制"
                },
                height = 200.dp,
                labels = twinNodes,
                onNodeTap = { index ->
                    val host = twinTargets.getOrNull(index)?.second
                        ?.substringAfter("://", "")?.substringBefore("/")?.trim().orEmpty()
                    if (host.contains('.')) vm.probe(host)
                }
            )
        }
    )
}
