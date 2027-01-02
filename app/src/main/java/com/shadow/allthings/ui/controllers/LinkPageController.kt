package com.shadow.allthings.ui.controllers

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.shadow.allthings.core.GlobalUiStateHub
import com.shadow.allthings.data.DeviceEntry
import com.shadow.allthings.link.HaEntity
import com.shadow.allthings.link.HomeAssistantClient
import com.shadow.allthings.link.ProbeResult
import com.shadow.allthings.link.RosbridgeClient
import com.shadow.allthings.link.TailscaleProbe
import com.shadow.feature.link.LinkUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 批次 E：按 feature 边界拆 ShadowViewModel —— 连接（Link）页专属状态控制器。
 *
 * 拥有连接页全部读取状态（设备 / 协议探活 / HA / Tailscale / ROS2）与全部引擎交互：
 * - 页面只读 [uiState] 产出的不可变 `LinkUiState`；
 * - 动作经 `LinkActions` 由 ViewModel 转发到本控制器；
 * - 对话与数字生命属于跨页能力，通过回调注入，不反向引用 ViewModel。
 *
 * 模块依赖方向：本类位于 app 层，可使用 app 引擎与 :feature:link 的只读契约；
 * :feature:link 不依赖本类。
 */
class LinkPageController(
    private val scope: CoroutineScope,
    private val runtime: () -> com.shadow.allthings.core.ShadowRuntime,
    private val onShadow: (String) -> Unit,
    private val onBusy: (String?) -> Unit,
    private val onDigitalLife: (ok: Boolean, detail: String, verified: Boolean) -> Unit
) {

    var devices by mutableStateOf<List<DeviceEntry>>(emptyList())
        private set
    var scanning by mutableStateOf(false)
        private set
    var manualAddress by mutableStateOf("")

    /** 逐协议真探活结果：key = 协议 id，value = 真实连接结果（不是聚合绿灯）。 */
    var linkProbes by mutableStateOf<Map<String, ProbeResult>>(emptyMap())
        private set

    private var haUrl by mutableStateOf("")
    private var haToken by mutableStateOf("")
    private var haEntities by mutableStateOf<List<HaEntity>>(emptyList())
    private var haStatus by mutableStateOf("未连接")
    private var haBusy by mutableStateOf(false)
    private var mdnsBusy by mutableStateOf(false)
    private var tailscaleAvailable by mutableStateOf(false)
    private var tailscaleNote by mutableStateOf("")
    private var ros2Url by mutableStateOf("")
    private var ros2Status by mutableStateOf("未连接")

    private val fallbackRos2Client = RosbridgeClient()
    private val ros2Client: RosbridgeClient
        get() = if (runtime().ready) runtime().ros2 ?: fallbackRos2Client else fallbackRos2Client
    private var ros2Listening = false

    /** 页面唯一不可变投影：跨页口径（授权 / 任务 / 技能总数）由 app 侧 hub 扁平注入。 */
    fun uiState(hub: GlobalUiStateHub.State): LinkUiState = LinkUiState(
        devices = devices,
        scanning = scanning,
        manualAddress = manualAddress,
        linkProbes = linkProbes,
        haUrl = haUrl,
        haToken = haToken,
        haEntities = haEntities,
        haStatus = haStatus,
        haBusy = haBusy,
        mdnsBusy = mdnsBusy,
        tailscaleAvailable = tailscaleAvailable,
        tailscaleNote = tailscaleNote,
        ros2Url = ros2Url,
        ros2Status = ros2Status,
        a11yGranted = hub.a11yGranted,
        taskBusy = hub.task.busy,
        skillTotal = hub.skillTotal
    )

    /** 事件上行：手动地址输入变更。 */
    fun onManualAddressChange(value: String) {
        manualAddress = value
    }

    // ---------- 初始化 / 生命周期同步（原 ViewModel 内直接写状态处） ----------

    fun loadDevices() {
        if (runtime().ready) devices = runtime().devices.all()
    }

    fun loadInitial() {
        val rt = runtime()
        if (!rt.ready) return
        devices = rt.devices.all()
        ros2Url = rt.settings.ros2Url
    }

    fun loadHaFromSettings() {
        val rt = runtime()
        if (!rt.ready) return
        haUrl = rt.settings.haBaseUrl
        haToken = rt.settings.haToken
    }

    fun loadRos2FromSettings() {
        val rt = runtime()
        if (!rt.ready) return
        ros2Url = rt.settings.ros2Url
    }

    fun reloadDevicesIfEmpty() {
        if (devices.isEmpty()) {
            val rt = runtime()
            if (rt.ready) devices = rt.devices.all()
        }
    }

    fun onHaStatus(message: String) {
        haStatus = message
    }

    fun onEntityState(entity: HaEntity) {
        haEntities = haEntities.map {
            if (it.entityId == entity.entityId) entity.copy(name = it.name) else it
        }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("LinkPageController") {
            com.shadow.allthings.sensing.EnvOmniHub.observeHa(listOf(entity))
        }
    }

    // ---------- 设备发现与协议探活 ----------

    /** 对单个协议做真实 TCP/协议握手，禁止用「网络在线」冒充连通。 */
    fun probeProtocol(protocolId: String, host: String, portText: String) {
        if (!runtime().ready) return
        val target = host.trim()
        if (target.isBlank()) {
            onShadow("先在适配器里填目标 IP（例如 192.168.1.9），再点真探活。")
            return
        }
        val defaultPort = when (protocolId) {
            "ssh" -> 22
            "mqtt" -> 1883
            "rosbridge" -> 9090
            "adb" -> 5555
            "modbus" -> 502
            "matter" -> 5540
            else -> 5985
        }
        val port = portText.trim().toIntOrNull() ?: defaultPort
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                com.shadow.allthings.link.SocketProbe.probe(protocolId, target, port)
            }
            linkProbes = linkProbes + (protocolId to result)
            runtime().memory.audit(
                "probe", "真探活 $protocolId $target:$port",
                (if (result.ok) "通" else "不通") + " · ${result.detail}"
            )
            onShadow(
                (if (result.ok) "🟢" else "🔴") + " $protocolId $target:$port：${result.detail}" +
                    "（${result.latencyMs}ms）"
            )
        }
    }

    fun scanLan() {
        val rt = runtime()
        if (!rt.ready) {
            onDigitalLife(false, "应用尚未就绪，无法扫描局域网", false)
            return
        }
        if (scanning) {
            onDigitalLife(false, "局域网扫描正在进行中，请稍候", false)
            return
        }
        scanning = true
        com.shadow.allthings.core.GlobalUiActions.publishAdapterActive(true)
        scope.launch {
            val found = withContext(Dispatchers.IO) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { runtime().link.scanLan() }.getOrDefault(emptyList())
            }
            devices = runtime().devices.all()
            scanning = false
            com.shadow.allthings.core.GlobalUiActions.publishAdapterActive(false)
            val ok = found.isNotEmpty()
            val detail = if (ok) "局域网扫描完成：发现 ${found.size} 台设备" else "局域网扫描完成：未发现可回读设备"
            onDigitalLife(ok, detail, true)
            onShadow(
                if (found.isEmpty()) "局域网扫描完成：没发现可回读的设备。确认与目标在同一网段，或直接给我 IP。"
                else "局域网扫描完成，发现 ${found.size} 台：\n" +
                    found.joinToString("\n") { "· ${it.name} — ${it.address}（${it.state}）" }
            )
        }
    }

    fun probe(address: String) {
        val target = address.trim()
        if (target.isBlank() || !runtime().ready) {
            val reason = if (target.isBlank()) "未找到要探测的设备地址" else "应用尚未就绪，无法探测设备"
            onDigitalLife(false, reason, false)
            return
        }
        scope.launch {
            onBusy("连通性回读…")
            val found = withContext(Dispatchers.IO) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { runtime().link.probe(target) }.getOrNull()
            }
            onBusy(null)
            devices = runtime().devices.all()
            val detail = if (found == null) "$target 未回读到有效状态" else "已回读设备 ${found.name}"
            onDigitalLife(found != null, detail, found != null)
            onShadow(
                if (found == null) "❌ $target 未回读到有效状态（已记录，不假装连通）"
                else "✅ ${found.name}\n地址：${found.address}\n类型：${found.kind}\n状态：${found.state}"
            )
        }
    }

    // ---------- Home Assistant ----------

    fun saveHa(url: String, token: String) {
        val rt = runtime()
        if (!rt.ready) return
        rt.settings.haBaseUrl = HomeAssistantClient.normalize(url)
        if (token.isNotBlank()) rt.settings.haToken = token
        haUrl = rt.settings.haBaseUrl
        haToken = rt.settings.haToken
        connectHa()
    }

    fun connectHa() {
        val rt = runtime()
        if (!rt.ready) return
        if (!rt.ha.configured()) {
            haStatus = "先填地址和长期访问令牌"
            return
        }
        scope.launch {
            haBusy = true
            haStatus = "连接中…"
            val ping = withContext(Dispatchers.IO) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { rt.ha.ping() }.getOrNull()
            }
            if (ping == null) {
                haBusy = false
                haStatus = "连接失败：地址不通或令牌无效"
                return@launch
            }
            val states = withContext(Dispatchers.IO) { rt.ha.states() }
            haEntities = states
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                com.shadow.allthings.sensing.EnvOmniHub.observeHa(states)
            }
            haStatus = "$ping · 实体 ${states.size} 个"
            rt.haSocket.start()
            haBusy = false
        }
    }

    fun disconnectHa() {
        val rt = runtime()
        if (!rt.ready) return
        rt.haSocket.stop()
        haEntities = emptyList()
        haStatus = "已断开"
    }

    fun toggleHa(entity: HaEntity) {
        val rt = runtime()
        if (!rt.ready) return
        scope.launch {
            haStatus = "下发控制：${entity.name}…"
            val error = withContext(Dispatchers.IO) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { rt.ha.toggle(entity) }.getOrNull()
            }
            if (error != null) {
                haStatus = "控制失败：$error"
                return@launch
            }
            haStatus = "已执行：${entity.name} · ${entity.actionLabel()}"
            val states = withContext(Dispatchers.IO) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") { rt.ha.states() }.getOrNull()
            }
            if (!states.isNullOrEmpty()) {
                haEntities = states
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                    com.shadow.allthings.sensing.EnvOmniHub.observeHa(states)
                }
            }
        }
    }

    fun runHaScene(entity: HaEntity) {
        val rt = runtime()
        if (!rt.ready) return
        scope.launch {
            val error = withContext(Dispatchers.IO) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                    rt.ha.callService(entity.domain, "turn_on", entity.entityId)
                }.getOrNull()
            }
            haStatus = if (error == null) "已执行：${entity.name}" else "执行失败：$error"
        }
    }

    fun discoverHa() {
        val rt = runtime()
        if (!rt.ready || mdnsBusy) return
        mdnsBusy = true
        haStatus = "mDNS 发现中（约 9 秒）…"
        rt.mdns.discover(
            onFound = { found ->
                scope.launch {
                    haUrl = found.url
                    rt.settings.haBaseUrl = found.url
                    haStatus = "发现「${found.name}」→ ${found.url}"
                }
            },
            onDone = { message ->
                scope.launch {
                    mdnsBusy = false
                    haStatus = message
                }
            }
        )
    }

    // ---------- Tailscale / ROS2 ----------

    fun refreshTailscale() {
        val state = TailscaleProbe.probe()
        tailscaleAvailable = state.available
        tailscaleNote = state.note
    }

    fun connectRos2(url: String) {
        ros2Url = url
        val rt = runtime()
        if (rt.ready && url.isNotBlank()) rt.settings.ros2Url = url
        val result = ros2Client.connect(url) { text ->
            scope.launch {
                ros2Status = "收到消息：${text.take(200)}"
            }
        }
        ros2Status = result.getOrElse { it.message ?: "连接失败" }
        if (ros2Listening) {
            // 重连后恢复之前的订阅
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowViewModel") {
                ros2Client.subscribe("/shadow/heartbeat", "std_msgs/String")
            }
        }
        onShadow("🤖 ROS2：$ros2Status")
    }

    fun subscribeRos2(topic: String, type: String) {
        ros2Client.subscribe(topic, type)
            .onSuccess { ros2Status = it; onShadow("🤖 $it") }
            .onFailure { ros2Status = "订阅失败：${it.message}"; onShadow("❌ $ros2Status") }
    }

    fun publishRos2(topic: String, json: String) {
        val message = RosbridgeClient.parseMessage(json)
        if (message == null) {
            ros2Status = "JSON 解析失败：请填合法对象，例如 {\"data\":\"hi\"}"
            onShadow("❌ ROS2：$ros2Status")
            return
        }
        ros2Client.publish(topic, message)
            .onSuccess { ros2Status = it; onShadow("🤖 $it") }
            .onFailure { ros2Status = "下发失败：${it.message}"; onShadow("❌ $ros2Status") }
    }

    fun disconnectRos2() {
        ros2Client.disconnect()
        ros2Status = "未连接"
    }

}
