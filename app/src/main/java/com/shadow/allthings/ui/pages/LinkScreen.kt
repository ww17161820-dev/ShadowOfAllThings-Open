package com.shadow.allthings.ui.pages

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shadow.allthings.ui.ShadowViewModel
import com.shadow.allthings.ui.components.EmptyState
import com.shadow.allthings.ui.components.GlassCard
import com.shadow.allthings.ui.components.Pill
import com.shadow.allthings.ui.theme.ShadowAmber
import com.shadow.allthings.ui.theme.ShadowCyan
import com.shadow.allthings.ui.theme.ShadowGreen
import com.shadow.allthings.ui.theme.ShadowMuted
import com.shadow.allthings.ui.theme.ShadowRed
import com.shadow.allthings.ui.theme.ShadowSurfaceHigh
import com.shadow.allthings.ui.theme.ShadowViolet
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun LinkScreen(
    vm: ShadowViewModel,
    requireAuth: (String, String, (Boolean) -> Unit) -> Unit
) {
    var haUrlInput by rememberSaveable(vm.haUrl) { mutableStateOf(vm.haUrl) }
    var haTokenInput by rememberSaveable(vm.haToken) { mutableStateOf(vm.haToken) }
    var ros2UrlInput by rememberSaveable(vm.ros2Url) { mutableStateOf(vm.ros2Url) }
    var ros2Topic by rememberSaveable { mutableStateOf("/cmd_vel") }
    var ros2Json by rememberSaveable { mutableStateOf("{\"data\":\"hi\"}") }
    val clipboard = LocalClipboardManager.current
    // 全息战术沙盘底纹（纯视觉层）：只画在内容之下，整层 alpha 锁在 0.10~0.18，绝不压过前景文字
    val sandbox = rememberInfiniteTransition(label = "sandbox")
    val scanA = sandbox.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(7200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "scanA"
    )
    val scanB = sandbox.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(11600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "scanB"
    )
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .drawBehind { drawTacticalSandbox(scanA.value, scanB.value) }
            .padding(horizontal = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item { com.shadow.allthings.ui.components.CrossPageStatusStrip(vm, "link") }
        // v5.2.1 第 3 页置顶：全维度解剖体检中心（九大系统 + 全部能力卡 + 24 学科 + 89 工具 + 沙箱 + 职业卡 + 知识库 + 大脑 + 三级记忆 + 五页）
        item { com.shadow.allthings.ui.components.AnatomyCheckCard(vm) }
        // 2.1.0 第 35 卡：3D 数字孪生智能空间（已连接设备映射为可交互三维节点）
        item {
            // 2.1.1 P0-1：只绑定真实设备/协议节点；没有设备时显示空态提示，绝不塞写死的假节点
            val twinTargets = buildList {
                vm.devices.take(12).forEach { d ->
                    val label = d.name.ifBlank { d.address }.take(22)
                    if (label.isNotBlank()) add(label to d.address)
                }
                vm.haUrl.takeIf { it.isNotBlank() }?.let {
                    add("HA " + it.removePrefix("http://").removePrefix("https://").take(18) to it)
                }
                vm.ros2Url.takeIf { it.isNotBlank() }?.let {
                    add("ROS2 " + it.take(18) to it)
                }
            }
            val twinNodes = twinTargets.map { it.first }
            com.shadow.allthings.ui.components.Spatial3DCard(
                mode = com.shadow.allthings.spatial.Spatial3DMode.TWIN_SPACE,
                title = "全设备神经 · 3D 数字孪生空间",
                hint = if (twinNodes.isEmpty()) {
                    "当前没有真实设备节点：点下方「扫描局域网」开始发现"
                } else {
                    "轻触三维节点即对 ${twinNodes.size} 个真实设备节点发起探活/控制"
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
        item {
            // 唯一权威源：适配器页也只看 GlobalUiStateHub，不再自行统计
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    if (vm.hub.a11yGranted) "看屏已授权" else "看屏未授权",
                    color = if (vm.hub.a11yGranted) ShadowGreen else ShadowAmber,
                    fontSize = 9.5.sp
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    if (vm.hub.task.busy) "任务运行中" else "影子待命",
                    color = ShadowMuted, fontSize = 9.5.sp
                )
                Spacer(Modifier.weight(1f))
                Text(
                    "设备 ${vm.devices.size} · 技能 ${vm.hub.skillTotal}",
                    color = ShadowMuted, fontSize = 9.5.sp
                )
            }
        }
        item {
            Spacer(Modifier.height(4.dp))
            GlassCard(accent = ShadowCyan) {
                Column {
                    Text(
                        "声呐拓扑雷达 · ${vm.devices.size} 个节点",
                        color = ShadowCyan, fontSize = 13.sp, fontWeight = FontWeight.Medium
                    )
                    Spacer(Modifier.height(6.dp))
                    SonarRadar(vm.devices)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (vm.devices.isEmpty()) "还没有节点：点「扫描局域网」把网段里的设备拉上来"
                        else "光点=已发现设备，半径越大距离越远（按地址哈希分布，非真实测距）",
                        color = ShadowMuted, fontSize = 10.sp, lineHeight = 15.sp
                    )
                }
            }
        }

        item {
            Spacer(Modifier.height(4.dp))
            GlassCard {
                Column {
                    Text("万能连接适配器", color = ShadowViolet, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "并行扫网关网段 → 端口指纹 → HTTP 真实回读。发现的每一台设备都记录状态码与响应头，" +
                            "连不上就如实告诉你，不做乐观假设。",
                        color = ShadowMuted, fontSize = 12.sp, lineHeight = 19.sp
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "扫描授权说明：仅在你点击「扫描局域网」后读取本机网段与已配对设备；" +
                            "扫描结果只落本地加密库，不上传、不外发，随时可在设备库删除。",
                        color = ShadowAmber, fontSize = 10.sp, lineHeight = 15.sp
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ActionPill(
                            if (vm.scanning) "扫描中…" else "扫描局域网",
                            ShadowCyan
                        ) { vm.scanLan() }
                        ActionPill("重读设备库", ShadowViolet) { vm.onResume() }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "真探活目标（填 IP 后逐协议发真实握手：SSH 版本串 / WinRM HTTP / ADB CNXN / Modbus 读寄存器 / Matter mDNS）",
                        color = ShadowCyan, fontSize = 11.sp, fontWeight = FontWeight.Medium
                    )
                    Spacer(Modifier.height(4.dp))
                    var probeHost by rememberSaveable { mutableStateOf("192.168.1.9") }
                    var probePort by rememberSaveable { mutableStateOf("") }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(
                            value = probeHost,
                            onValueChange = { probeHost = it },
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            placeholder = { Text("目标 IP", fontSize = 11.sp) },
                            textStyle = MaterialTheme.typography.bodySmall,
                            shape = RoundedCornerShape(12.dp),
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = ShadowSurfaceHigh,
                                unfocusedContainerColor = ShadowSurfaceHigh,
                                focusedIndicatorColor = ShadowCyan.copy(alpha = 0.4f),
                                unfocusedIndicatorColor = Color.Transparent
                            )
                        )
                        OutlinedTextField(
                            value = probePort,
                            onValueChange = { probePort = it },
                            modifier = Modifier.width(92.dp),
                            singleLine = true,
                            placeholder = { Text("端口", fontSize = 11.sp) },
                            textStyle = MaterialTheme.typography.bodySmall,
                            shape = RoundedCornerShape(12.dp),
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = ShadowSurfaceHigh,
                                unfocusedContainerColor = ShadowSurfaceHigh,
                                focusedIndicatorColor = ShadowCyan.copy(alpha = 0.4f),
                                unfocusedIndicatorColor = Color.Transparent
                            )
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "跨平台命令模板（真实下发，执行结果如实回显）",
                        color = ShadowCyan, fontSize = 11.sp, fontWeight = FontWeight.Medium
                    )
                    com.shadow.allthings.link.RemoteCommandTemplates.all.forEach { template ->
                        Spacer(Modifier.height(6.dp))
                        val probe = vm.linkProbes[template.id]
                        val lampColor = when {
                            probe == null -> ShadowMuted
                            probe.ok -> ShadowGreen
                            else -> ShadowRed
                        }
                        // 协议立体卡：连接灯只反映该协议的**真实探活结果**，没测过不亮绿灯
                        // 全息协议舱：切角装甲描边 + 深空玻璃底（内容与按钮原样不动）
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .armorFrame(accent = lampColor, chamfer = 8.dp)
                                .padding(10.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    Modifier
                                        .size(7.dp)
                                        .clip(RoundedCornerShape(50))
                                        .background(lampColor)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    "${template.name} · ${template.protocol}",
                                    color = ShadowViolet, fontSize = 11.sp,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    when {
                                        probe == null -> "未测"
                                        probe.ok -> "通 ${probe.latencyMs}ms"
                                        else -> "不通"
                                    },
                                    color = lampColor, fontSize = 9.sp
                                )
                            }
                            Spacer(Modifier.height(3.dp))
                            Text(
                                template.example,
                                color = ShadowMuted, fontSize = 9.5.sp, lineHeight = 14.sp
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(template.hint, color = ShadowMuted, fontSize = 9.sp, lineHeight = 13.sp)
                            if (probe != null) {
                                Spacer(Modifier.height(3.dp))
                                Text(
                                    if (probe.ok) "实测：${probe.detail}" else "失败原因：${probe.detail}",
                                    color = if (probe.ok) ShadowGreen else ShadowRed,
                                    fontSize = 9.sp, lineHeight = 13.sp
                                )
                            }
                            Spacer(Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                ActionPill("真探活", if (probe?.ok == true) ShadowGreen else ShadowCyan) {
                                    vm.probeProtocol(template.id, probeHost, probePort)
                                }
                                ActionPill("填入调试台", ShadowCyan) {
                                    vm.fillDebugInput(template.example)
                                }
                                ActionPill("复制", ShadowViolet) {
                                    clipboard.setText(AnnotatedString(template.example))
                                }
                            }
                        }
                    }
                }
            }
        }

        item {
            Spacer(Modifier.height(4.dp))
            GlassCard(accent = ShadowGreen) {
                Column {
                    Text(
                        "物理链路：BLE / USB / MQTT",
                        color = ShadowGreen, fontSize = 16.sp, fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(5.dp))
                    Text(
                        "真扫真连：BLE 走 GATT 读写特征，USB OTG 走批量传输并给 CDC 串口设 line coding，" +
                            "MQTT 用 QOS1 连 broker。缺权限、缺设备、发不出去都会如实告诉你。",
                        color = ShadowMuted, fontSize = 11.sp, lineHeight = 17.sp
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ActionPill("BLE 扫描", ShadowCyan) { vm.send("蓝牙扫描") }
                        ActionPill("USB 设备", ShadowViolet) { vm.send("USB 设备") }
                        ActionPill("MQTT 消息", ShadowGreen) { vm.send("MQTT 消息") }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "指令：蓝牙连接 AA:BB:CC:DD:EE:FF · 蓝牙读 2a37|2a38 · 蓝牙写 2a37|2a38|内容\n" +
                            "USB 授权 <id> · USB 接入 <id> · USB 发送 内容 · USB 读\n" +
                            "MQTT 连接 tcp://broker:1883|用户|密码 · MQTT 订阅 主题 · MQTT 发布 主题|内容",
                        color = ShadowMuted, fontSize = 10.5.sp, lineHeight = 16.sp
                    )
                }
            }
        }

        item {
            Spacer(Modifier.height(4.dp))
            GlassCard(accent = ShadowAmber) {
                Column {
                    Text(
                        "硬件直连：Tailscale / ROS2",
                        color = ShadowAmber, fontSize = 16.sp, fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(5.dp))
                    Text(
                        vm.tailscaleNote.ifBlank { "点击下方探测 Tailscale 通道（100.64.0.0/10）" },
                        color = if (vm.tailscaleAvailable) ShadowGreen else ShadowMuted,
                        fontSize = 10.5.sp, lineHeight = 16.sp
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ActionPill("探测 Tailscale", ShadowCyan) { vm.refreshTailscale() }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "ROS2 走 rosbridge WebSocket：真连接、真发布、真订阅，没连上就如实报错。",
                        color = ShadowMuted, fontSize = 10.5.sp, lineHeight = 16.sp
                    )
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = ros2UrlInput,
                        onValueChange = { ros2UrlInput = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        placeholder = { Text("rosbridge：ws://192.168.1.20:9090", fontSize = 11.sp) },
                        textStyle = MaterialTheme.typography.bodyMedium,
                        shape = RoundedCornerShape(14.dp),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = ShadowSurfaceHigh,
                            unfocusedContainerColor = ShadowSurfaceHigh,
                            focusedIndicatorColor = ShadowAmber.copy(alpha = 0.4f),
                            unfocusedIndicatorColor = Color.Transparent
                        )
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ActionPill("连接 rosbridge", ShadowGreen) { vm.connectRos2(ros2UrlInput) }
                        ActionPill("断开", ShadowMuted) { vm.disconnectRos2() }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(vm.ros2Status, color = ShadowMuted, fontSize = 10.5.sp)
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = ros2Topic,
                        onValueChange = { ros2Topic = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        placeholder = { Text("主题：/cmd_vel", fontSize = 11.sp) },
                        textStyle = MaterialTheme.typography.bodyMedium,
                        shape = RoundedCornerShape(14.dp),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = ShadowSurfaceHigh,
                            unfocusedContainerColor = ShadowSurfaceHigh,
                            focusedIndicatorColor = ShadowAmber.copy(alpha = 0.4f),
                            unfocusedIndicatorColor = Color.Transparent
                        )
                    )
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = ros2Json,
                        onValueChange = { ros2Json = it },
                        modifier = Modifier.fillMaxWidth(),
                        maxLines = 3,
                        placeholder = { Text("消息 JSON：{\"data\":\"hi\"}", fontSize = 11.sp) },
                        textStyle = MaterialTheme.typography.bodyMedium,
                        shape = RoundedCornerShape(14.dp),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = ShadowSurfaceHigh,
                            unfocusedContainerColor = ShadowSurfaceHigh,
                            focusedIndicatorColor = ShadowAmber.copy(alpha = 0.4f),
                            unfocusedIndicatorColor = Color.Transparent
                        )
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ActionPill("发布", ShadowViolet) { vm.publishRos2(ros2Topic, ros2Json) }
                        ActionPill("订阅心跳", ShadowCyan) {
                            vm.subscribeRos2("/shadow/heartbeat", "std_msgs/String")
                        }
                    }
                }
            }
        }

        item {
            Spacer(Modifier.height(4.dp))
            GlassCard(accent = ShadowViolet) {
                Column {
                    Text(
                        "Home Assistant 真控制",
                        color = ShadowViolet, fontSize = 16.sp, fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(5.dp))
                    Text(
                        "REST 读实体、WebSocket 实时订阅、mDNS 自动发现。令牌用 Android Keystore 加密存储，" +
                            "控制结果以设备真实回读状态为准。",
                        color = ShadowMuted, fontSize = 11.sp, lineHeight = 17.sp
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = haUrlInput,
                        onValueChange = { haUrlInput = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        placeholder = { Text("地址：http://192.168.1.10:8123", fontSize = 11.sp) },
                        textStyle = MaterialTheme.typography.bodyMedium,
                        shape = RoundedCornerShape(14.dp),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = ShadowSurfaceHigh,
                            unfocusedContainerColor = ShadowSurfaceHigh,
                            focusedIndicatorColor = ShadowViolet.copy(alpha = 0.4f),
                            unfocusedIndicatorColor = Color.Transparent
                        )
                    )
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = haTokenInput,
                        onValueChange = { haTokenInput = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        placeholder = { Text("长期访问令牌（Long-Lived Token）", fontSize = 11.sp) },
                        textStyle = MaterialTheme.typography.bodyMedium,
                        shape = RoundedCornerShape(14.dp),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = ShadowSurfaceHigh,
                            unfocusedContainerColor = ShadowSurfaceHigh,
                            focusedIndicatorColor = ShadowViolet.copy(alpha = 0.4f),
                            unfocusedIndicatorColor = Color.Transparent
                        )
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ActionPill("保存并连接", ShadowGreen) {
                            vm.saveHa(haUrlInput, haTokenInput)
                        }
                        ActionPill(if (vm.mdnsBusy) "发现中…" else "mDNS 发现", ShadowCyan) {
                            vm.discoverHa()
                        }
                        ActionPill("断开", ShadowMuted) { vm.disconnectHa() }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        vm.haStatus,
                        color = if (vm.haBusy) ShadowAmber else ShadowMuted,
                        fontSize = 10.5.sp
                    )
                }
            }
        }

        if (vm.haEntities.isNotEmpty()) {
            item { Text("HA 实体（${vm.haEntities.size}）", color = ShadowMuted, fontSize = 11.sp) }
            items(vm.haEntities.take(120)) { entity ->
                GlassCard(accent = if (entity.active) ShadowGreen else ShadowMuted) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                entity.name,
                                color = MaterialTheme.colorScheme.onSurface,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                "${entity.entityId} · ${entity.readableState}",
                                color = ShadowMuted, fontSize = 10.sp
                            )
                        }
                        when {
                            entity.domain == "scene" || entity.domain == "script" ->
                                ActionPill(entity.actionLabel(), ShadowCyan) { vm.runHaScene(entity) }
                            entity.controllable -> Switch(
                                checked = entity.active,
                                onCheckedChange = { vm.toggleHa(entity) },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = ShadowGreen,
                                    checkedTrackColor = ShadowGreen.copy(alpha = 0.35f),
                                    uncheckedThumbColor = ShadowMuted
                                )
                            )
                        }
                    }
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = vm.manualAddress,
                    onValueChange = { vm.manualAddress = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    placeholder = { Text("手动地址：192.168.1.10:8123", fontSize = 12.sp) },
                    textStyle = MaterialTheme.typography.bodyMedium,
                    shape = RoundedCornerShape(14.dp),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = ShadowSurfaceHigh,
                        unfocusedContainerColor = ShadowSurfaceHigh,
                        focusedIndicatorColor = ShadowCyan.copy(alpha = 0.4f),
                        unfocusedIndicatorColor = Color.Transparent
                    )
                )
                ActionPill("探测", ShadowGreen) {
                    vm.probe(vm.manualAddress)
                }
            }
        }

        item {
            Text("已发现设备（${vm.devices.size}）", color = ShadowMuted, fontSize = 11.sp)
        }

        if (vm.devices.isEmpty()) {
            item { EmptyState("还没有设备。先扫描局域网，或手动填一个地址。") }
        }

        items(vm.devices) { device ->
            // 设备战术舱：切角装甲描边 + 深空玻璃渐变，卡片内按钮与行为保持不变
            ArmorPanel(accent = ShadowCyan) {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(device.name, color = MaterialTheme.colorScheme.onSurface, fontSize = 14.sp,
                            fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                        Pill(device.kind.take(12), ShadowCyan)
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(device.address, color = ShadowViolet, fontSize = 12.sp)
                    Text(device.state, color = ShadowMuted, fontSize = 11.sp)
                    Text(
                        "最后在线 " + SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)
                            .format(Date(device.lastSeen)),
                        color = ShadowMuted, fontSize = 10.sp
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ActionPill("回读状态", ShadowGreen) { vm.probe(device.address) }
                        ActionPill("验证并回读（需验证）", ShadowRed) {
                            requireAuth(
                                "未签名设备验证",
                                "该设备未通过签名校验，回读前必须确认身份",
                                { ok -> if (ok) vm.probe(device.address) }
                            )
                        }
                    }
                }
            }
        }

        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun ActionPill(text: String, color: Color, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.14f))
            .border(1.dp, color.copy(alpha = 0.4f), RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 7.dp)
    ) {
        Text(text, color = color, fontSize = 11.5.sp)
    }
}

/** 切角八边形：四角各切 [chamfer]。 */
private fun linkChamferPath(width: Float, height: Float, chamfer: Float): Path {
    val c = chamfer.coerceAtMost(minOf(width, height) / 2f)
    return Path().apply {
        moveTo(c, 0f)
        lineTo(width - c, 0f)
        lineTo(width, c)
        lineTo(width, height - c)
        lineTo(width - c, height)
        lineTo(c, height)
        lineTo(0f, height - c)
        lineTo(0f, c)
        close()
    }
}

/** 机甲装甲框：深空玻璃斜向渐变填充 + 1dp 渐变描边（切角八边形），内容照常绘制在上层。 */
private fun Modifier.armorFrame(
    accent: Color,
    chamfer: Dp = 10.dp,
    strokeWidth: Dp = 1.dp
): Modifier = this.drawWithContent {
    val w = size.width
    val h = size.height
    val path = linkChamferPath(w, h, chamfer.toPx())
    clipPath(path) {
        drawRect(
            brush = Brush.linearGradient(
                colors = listOf(Color(0xFF111827), Color(0xFF111827), Color(0xFF111827)),
                start = Offset(0f, 0f),
                end = Offset(w, h)
            )
        )
        // 左上装甲高光
        drawRect(
            brush = Brush.linearGradient(
                colors = listOf(accent.copy(alpha = 0.10f), Color.Transparent),
                start = Offset(0f, 0f),
                end = Offset(w * 0.8f, h)
            )
        )
    }
    drawPath(
        path = path,
        brush = Brush.linearGradient(
            colors = listOf(
                accent.copy(alpha = 0.55f),
                accent.copy(alpha = 0.16f),
                ShadowCyan.copy(alpha = 0.30f)
            ),
            start = Offset(0f, 0f),
            end = Offset(w, h)
        ),
        style = Stroke(width = strokeWidth.toPx())
    )
    drawContent()
}

/** 装甲卡片容器：只换外观，不碰内部内容。 */
@Composable
private fun ArmorPanel(
    accent: Color,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .armorFrame(accent = accent)
            .padding(14.dp)
    ) {
        content()
    }
}

/**
 * 全息战术沙盘底纹：水平透视网格（越远越密、越淡）+ 两条缓慢移动的扫描线。
 * 所有描边 alpha 都锁在 0.10~0.18，只做底纹，不与前景文字抢对比度。
 */
private fun DrawScope.drawTacticalSandbox(scanA: Float, scanB: Float) {
    val horizon = size.height * 0.16f
    val depth = (size.height - horizon).coerceAtLeast(1f)
    // 水平透视网格：t 越小越靠近地平线，行距越密、亮度越淡
    val rows = 14
    for (i in 0 until rows) {
        val t = i / (rows - 1f)
        val y = horizon + depth * (t * t)
        drawLine(
            color = ShadowCyan.copy(alpha = 0.10f + 0.07f * t),
            start = Offset(0f, y),
            end = Offset(size.width, y),
            strokeWidth = 1f
        )
    }
    // 纵深线：全部汇聚到地平线中点（战术沙盘透视）
    val vanishing = Offset(size.width / 2f, horizon)
    val cols = 8
    for (i in 0..cols) {
        val x = size.width * i / cols.toFloat()
        drawLine(
            color = ShadowCyan.copy(alpha = 0.10f),
            start = vanishing,
            end = Offset(x, size.height),
            strokeWidth = 1f
        )
    }
    // 两条缓慢移动的扫描线
    listOf(scanA, scanB).forEach { progress ->
        val y = horizon + depth * progress
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(
                    ShadowCyan.copy(alpha = 0f),
                    ShadowCyan.copy(alpha = 0.10f),
                    ShadowCyan.copy(alpha = 0f)
                ),
                startY = y - 26f,
                endY = y + 26f
            ),
            topLeft = Offset(0f, y - 26f),
            size = Size(size.width, 52f)
        )
        drawLine(
            color = ShadowCyan.copy(alpha = 0.18f),
            start = Offset(0f, y),
            end = Offset(size.width, y),
            strokeWidth = 1.5f
        )
    }
}

/**
 * 声呐拓扑雷达：同心波纹 + 扫描扇区 + 设备光点。
 * 光点角度与半径由地址哈希决定——这是"拓扑示意"，不是真实测距，界面上已写明。
 */
@androidx.compose.runtime.Composable
private fun SonarRadar(devices: List<com.shadow.allthings.data.DeviceEntry>) {
    val transition = androidx.compose.animation.core.rememberInfiniteTransition(label = "sonar")
    val sweep by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(
            animation = androidx.compose.animation.core.tween(2600, easing = androidx.compose.animation.core.LinearEasing),
            repeatMode = androidx.compose.animation.core.RepeatMode.Restart
        ),
        label = "sweep"
    )
    androidx.compose.foundation.Canvas(
        modifier = androidx.compose.ui.Modifier
            .fillMaxWidth()
            .height(170.dp)
    ) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val maxR = minOf(cx, cy) - 6f
        // 同心水波
        listOf(0.32f, 0.56f, 0.8f, 1f).forEachIndexed { index, ratio ->
            drawCircle(
                color = ShadowCyan.copy(alpha = 0.10f + index * 0.05f),
                radius = maxR * ratio,
                center = androidx.compose.ui.geometry.Offset(cx, cy),
                style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1f)
            )
        }
        drawLine(ShadowCyan.copy(alpha = 0.10f), androidx.compose.ui.geometry.Offset(cx - maxR, cy),
            androidx.compose.ui.geometry.Offset(cx + maxR, cy), strokeWidth = 1f)
        drawLine(ShadowCyan.copy(alpha = 0.10f), androidx.compose.ui.geometry.Offset(cx, cy - maxR),
            androidx.compose.ui.geometry.Offset(cx, cy + maxR), strokeWidth = 1f)
        // 扫描扇区
        val rad = Math.toRadians(sweep.toDouble())
        drawLine(
            color = ShadowGreen.copy(alpha = 0.55f),
            start = androidx.compose.ui.geometry.Offset(cx, cy),
            end = androidx.compose.ui.geometry.Offset(
                cx + (maxR * Math.cos(rad)).toFloat(),
                cy + (maxR * Math.sin(rad)).toFloat()
            ),
            strokeWidth = 1.8f
        )
        // 设备光点
        devices.take(24).forEach { device ->
            val hash = kotlin.math.abs(device.address.hashCode())
            val angle = Math.toRadians((hash % 360).toDouble())
            val radius = maxR * (0.35f + (hash / 360 % 60) / 100f)
            val x = cx + (radius * Math.cos(angle)).toFloat()
            val y = cy + (radius * Math.sin(angle)).toFloat()
            drawCircle(ShadowAmber.copy(alpha = 0.18f), 8f, androidx.compose.ui.geometry.Offset(x, y))
            drawCircle(ShadowAmber, 3.2f, androidx.compose.ui.geometry.Offset(x, y))
        }
        drawCircle(ShadowCyan, 3.5f, androidx.compose.ui.geometry.Offset(cx, cy))
    }
}
