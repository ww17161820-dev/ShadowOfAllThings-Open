package com.shadow.feature.link

import com.shadow.allthings.data.DeviceEntry
import com.shadow.allthings.link.HaEntity
import com.shadow.allthings.link.ProbeResult

/**
 * 批次 E / F4：Link（连接）单一不可变 UiState（随页面迁入 :feature:link）。
 *
 * 页面只读这里的状态，不再散读 ViewModel 里的零散 mutableStateOf；
 * 输入、扫描、探测、HA/ROS2/Tailscale 交互走 [LinkActions]（事件上行）。
 * 授权 / 任务 / 技能总数由 app 侧从全局唯一状态源派生成扁平字段传入，
 * feature 模块不反向依赖 app。
 */
data class LinkUiState(
    val devices: List<DeviceEntry> = emptyList(),
    val scanning: Boolean = false,
    val manualAddress: String = "",
    val linkProbes: Map<String, ProbeResult> = emptyMap(),
    val haUrl: String = "",
    val haToken: String = "",
    val haEntities: List<HaEntity> = emptyList(),
    val haStatus: String = "未连接",
    val haBusy: Boolean = false,
    val mdnsBusy: Boolean = false,
    val tailscaleAvailable: Boolean = false,
    val tailscaleNote: String = "",
    val ros2Url: String = "",
    val ros2Status: String = "未连接",
    // 批次 F4：跨页共享口径（由 app 侧从全局唯一状态源派生）
    val a11yGranted: Boolean = false,
    val taskBusy: Boolean = false,
    val skillTotal: Int = 0
) {
    /** 设备连接清单：只绑定真实设备/协议节点，绝不含写死的假节点。 */
    val twinTargets: List<Pair<String, String>> = buildList {
        devices.take(12).forEach { d ->
            val label = d.name.ifBlank { d.address }.take(22)
            if (label.isNotBlank()) add(label to d.address)
        }
        haUrl.takeIf { it.isNotBlank() }?.let {
            add("HA " + it.removePrefix("http://").removePrefix("https://").take(18) to it)
        }
        ros2Url.takeIf { it.isNotBlank() }?.let {
            add("ROS2 " + it.take(18) to it)
        }
    }

    /** 连接清单里展示的节点名。 */
    val twinNodes: List<String> = twinTargets.map { it.first }

    val hasDevices: Boolean get() = devices.isNotEmpty()
    val hasHaEntities: Boolean get() = haEntities.isNotEmpty()
    val tailscaleSummary: String get() = tailscaleNote.ifBlank { "点击下方探测 Tailscale 通道（100.64.0.0/10）" }
}
