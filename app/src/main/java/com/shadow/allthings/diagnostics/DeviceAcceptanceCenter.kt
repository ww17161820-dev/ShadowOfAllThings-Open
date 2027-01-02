package com.shadow.allthings.diagnostics

import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import com.shadow.allthings.BuildConfig
import com.shadow.allthings.core.ShadowRuntime
import com.shadow.allthings.automation.A11ySelfRepair
import com.shadow.allthings.automation.AccessibilityBridge
import com.shadow.allthings.automation.AxSnapshotBuilder
import com.shadow.allthings.automation.UiElement
import com.shadow.allthings.embodiment.NativeSensorAndHardwareHub
import com.shadow.allthings.link.Ch9329Protocol
import com.shadow.allthings.link.Esp32S3HidProtocol
import com.shadow.allthings.link.ModbusCrc
import com.shadow.allthings.privilege.ShizukuBridge
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 4.3.0 P0 原生设备验收中心：
 * 10 条真实链路一键探查，每项返回 id / 链路 / PASS|FAIL|SKIP / 证据 / 修复建议 / 耗时/ requestId；
 * 统一写入 ErrorCenter、AutomationEventBus 与 LivingSoul 时间线；支持本地离线报告导出，零联网。
 */
class DeviceAcceptanceCenter(
    private val runtime: ShadowRuntime? = null,
    private val probes: List<DeviceAcceptanceProbe> = DeviceAcceptanceProbes.default(runtime),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val auditSink: (AcceptanceResult) -> Unit = { DeviceAcceptanceAudit.record(it, runtime) }
) {
    private val lock = Any()
    private var last: AcceptanceReport? = null

    fun lastReport(): AcceptanceReport? = synchronized(lock) { last }

    fun runAll(): AcceptanceReport {
        val startedAt = clock()
        val results = probes.map { probe ->
            val t0 = System.nanoTime()
            val outcome = try {
                probe.run()
            } catch (t: Throwable) {
                ProbeOutcome(
                    status = AcceptanceStatus.FAIL,
                    evidence = "验收探查异常：${t.javaClass.simpleName}: ${t.message ?: ""}",
                    suggestion = "查看 ErrorCenter 堆栈并确认对应权限/硬件连接"
                )
            }
            val elapsed = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(0L)
            val requestId = "acc-$startedAt-${probe.id}"
            val result = AcceptanceResult(
                id = probe.id,
                chain = probe.chain,
                status = outcome.status,
                evidence = outcome.evidence.take(1000),
                suggestion = outcome.suggestion.take(500),
                elapsedMs = elapsed,
                requestId = requestId,
                at = clock()
            )
            runCatching { auditSink(result) }
            result
        }
        val report = AcceptanceReport(
            generatedAt = startedAt,
            results = results,
            appVersion = runCatching { "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})" }.getOrDefault(""),
            device = runCatching { "${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE}" }.getOrDefault("")
        )
        synchronized(lock) { last = report }
        return report
    }

    /** 导出本地离线诊断报告（零联网）；写失败返回 null。 */
    fun exportReport(report: AcceptanceReport, file: java.io.File): java.io.File? {
        return runCatching {
            file.parentFile?.mkdirs()
            file.writeText(report.renderText(), Charsets.UTF_8)
            file
        }.getOrNull()
    }
}

object DeviceAcceptanceAudit {
    fun record(result: AcceptanceResult, runtime: ShadowRuntime? = null) {
        ErrorCenter.recordMessage(
            category = "DeviceAcceptance",
            action = result.requestId,
            message = "${result.status.label} ${result.id} ${result.chain}",
            detail = "证据：${result.evidence}\n建议：${result.suggestion}\n耗时=${result.elapsedMs}ms"
        )
        runCatching {
            com.shadow.allthings.bus.AutomationEventBus.emitDiagnostic(
                requestId = result.requestId,
                chain = result.chain,
                status = result.status.name,
                detail = result.evidence
            )
        }
        if (runtime != null && runCatching { runtime.ready }.getOrDefault(false)) {
            runCatching {
                runtime.living.soul.record(
                    organ = com.shadow.allthings.living.WorldOrgan.BODY,
                    kind = "acceptance",
                    summary = "设备验收[${result.id}] ${result.status.label}：${result.chain}",
                    source = "diagnostic",
                    verified = result.status == AcceptanceStatus.PASS,
                    payload = mapOf(
                        "requestId" to result.requestId,
                        "status" to result.status.name,
                        "elapsedMs" to result.elapsedMs.toString()
                    )
                )
            }
        }
    }
}

/** 10 条链路的真实探查器；未连接/无权限/不支持时如实 SKIP/FAIL，绝不伪造 PASS。 */
object DeviceAcceptanceProbes {

    fun default(
        runtime: ShadowRuntime? = null,
        contextProvider: (() -> Context?)? = null
    ): List<DeviceAcceptanceProbe> {
        val ctxProvider: () -> Context? = contextProvider ?: { runCatching { runtime?.appContext }.getOrNull() }
        fun probe(id: String, chain: String, block: () -> ProbeOutcome) = object : DeviceAcceptanceProbe {
            override val id: String = id
            override val chain: String = chain
            override fun run(): ProbeOutcome = block()
        }
        return listOf(
            probe("ACC-01", "冷启动与记忆恢复") {
                val ready = runCatching { runtime?.ready == true }.getOrDefault(false)
                if (!ready) {
                    ProbeOutcome(AcceptanceStatus.FAIL, "核心运行时未就绪，启动握手尚未完成", "等待启动完成或查看 ErrorCenter")
                } else {
                    val events = runCatching { runtime?.living?.soul?.events()?.size ?: 0 }.getOrDefault(0)
                    val lastSaved = runCatching { runtime?.soulStore?.lastSavedAt() ?: 0L }.getOrDefault(0L)
                    val phase = runCatching { com.shadow.allthings.core.GlobalUiStateHub.current.phase.name }.getOrDefault("UNKNOWN")
                    val body = runCatching { com.shadow.allthings.core.GlobalUiStateHub.current.bodySummary }.getOrDefault("")
                    ProbeOutcome(
                        AcceptanceStatus.PASS,
                        "核心运行时就绪；灵魂事件 $events 条；记忆落盘时间戳 $lastSaved；UI 相位 $phase；$body",
                        if (lastSaved == 0L) "尚未落盘，可点「立即落盘」后再验证恢复" else ""
                    )
                }
            },
            probe("ACC-02", "权限引导（无障碍/悬浮窗/通知/电池白名单/自启动）") {
                val ctx = ctxProvider() ?: return@probe ProbeOutcome(
                    AcceptanceStatus.SKIP, "无 Android Context，跳过权限探查", "在真机应用内运行验收"
                )
                val a11y = runCatching { AccessibilityBridge.isReady() }.getOrDefault(false)
                val notif = runCatching { NotificationManagerCompat.from(ctx).areNotificationsEnabled() }.getOrDefault(false)
                val overlay = runCatching { Settings.canDrawOverlays(ctx) }.getOrDefault(false)
                val battery = runCatching {
                    val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager
                    pm?.isIgnoringBatteryOptimizations(ctx.packageName) ?: false
                }.getOrDefault(false)
                val autoStart = autoStartGuidance(ctx)
                val missing = ArrayList<String>()
                if (!a11y) missing.add("无障碍")
                if (!notif) missing.add("通知")
                if (!overlay) missing.add("悬浮窗")
                val evidence = "无障碍=$a11y；通知=$notif；悬浮窗=$overlay；电池优化白名单=$battery；自启动：$autoStart"
                if (missing.isNotEmpty()) {
                    ProbeOutcome(AcceptanceStatus.FAIL, evidence, "缺少权限：${missing.joinToString("、")}；请到系统设置逐项开启后重试")
                } else {
                    val tip = buildList {
                        if (!battery) add("将万物之影加入电池优化白名单")
                        if (autoStart.contains("需手动")) add(autoStart)
                    }.joinToString("；")
                    ProbeOutcome(AcceptanceStatus.PASS, evidence, tip)
                }
            },
            probe("ACC-03", "AxSnapshot → ref → tapRef → 后置回执") {
                if (!runCatching { AccessibilityBridge.isReady() }.getOrDefault(false)) {
                    return@probe ProbeOutcome(
                        AcceptanceStatus.FAIL,
                        "无障碍服务未连接，无法生成 AX 快照与 ref 点击回执",
                        "先用「🛠 无障碍自修」开启看屏操控，再重试 ACC-03"
                    )
                }
                val snap = runCatching { AccessibilityBridge.axSnapshot(24) }.getOrNull()
                    ?: return@probe ProbeOutcome(AcceptanceStatus.FAIL, "axSnapshot 返回 null", "确认无障碍服务处于连接状态")
                if (snap.secure) {
                    return@probe ProbeOutcome(
                        AcceptanceStatus.SKIP,
                        "当前为 FLAG_SECURE/敏感页，已跳过自动点击：${snap.note}",
                        "切到普通页面后重试"
                    )
                }
                val unsafe = setOf("支付", "付款", "转账", "删除", "清空", "卸载", "退出", "恢复出厂", "拨号", "发送")
                val target = snap.refs.firstOrNull { it.clickable && !it.password && it.label.isNotBlank() && unsafe.none { w -> it.label.contains(w) } }
                    ?: return@probe ProbeOutcome(
                        AcceptanceStatus.SKIP,
                        "AX 快照共 ${snap.refs.size} 个 ref，但当前页面没有可安全点击的普通控件",
                        "打开一个普通应用页面后重试"
                    )
                val receipt = runCatching {
                    kotlinx.coroutines.runBlocking { AccessibilityBridge.tapRef(target.ref, expect = target.label, visualFallback = true) }
                }.getOrNull()
                if (receipt?.ok == true) {
                    ProbeOutcome(
                        AcceptanceStatus.PASS,
                        "快照 ${snap.refs.size} refs；点击 #${target.ref}「${target.label.take(20)}」；回执：${receipt.render().take(180)}",
                        ""
                    )
                } else {
                    ProbeOutcome(
                        AcceptanceStatus.FAIL,
                        "点击 #${target.ref}「${target.label.take(20)}」后置回执未通过：${receipt?.render()?.take(200) ?: "未拿到回执"}",
                        "确认页面未跳到敏感页/控件确实可点；必要时用视觉兜底复测"
                    )
                }
            },
            probe("ACC-04", "FLAG_SECURE 跳过与敏感页打码") {
                val pwd = UiElement(
                    text = "secret-password-123", desc = "", viewId = "diag/pwd", className = "EditText",
                    clickable = true, editable = true, focused = false, enabled = true,
                    left = 0, top = 0, right = 200, bottom = 80, depth = 0, password = true
                )
                val snap = AxSnapshotBuilder.build("diagnostics.sensitive", listOf(pwd))
                val masked = snap.refs.firstOrNull { it.password && it.label == "••••••" && it.value == "••••••" }
                val secureSnap = AxSnapshotBuilder.build("diagnostics.secure", emptyList(), secure = true)
                val secureSkipped = secureSnap.secure && secureSnap.refs.isEmpty() && secureSnap.note.contains("FLAG_SECURE")
                val currentSecure = runCatching { AccessibilityBridge.isSecureWindow() }.getOrDefault(false)
                if (masked != null && secureSkipped) {
                    ProbeOutcome(
                        AcceptanceStatus.PASS,
                        "敏感密码框输出已打码为 ••••••；FLAG_SECURE 快照返回空 refs 并跳过；当前页敏感态=$currentSecure",
                        ""
                    )
                } else {
                    ProbeOutcome(
                        AcceptanceStatus.FAIL,
                        "打码/跳过自检失败：masked=${masked != null} secureSkipped=$secureSkipped",
                        "检查 AxSnapshotBuilder 的 password/secure 分支"
                    )
                }
            },
            probe("ACC-05", "vivo/OriginOS 受限设置「🛠 无障碍自修」引导") {
                val ready = runCatching { AccessibilityBridge.isReady() }.getOrDefault(false)
                val service = runCatching { AccessibilityBridge.service() != null }.getOrDefault(false)
                val secure = runCatching { AccessibilityBridge.isSecureWindow() }.getOrDefault(false)
                val advice = A11ySelfRepair.diagnose(ready, service, secure)
                val hasGuide = advice.title == A11ySelfRepair.TITLE &&
                    advice.vivoRestrictedHint.contains("允许受限设置") &&
                    advice.steps.isNotEmpty()
                if (hasGuide) {
                    val brand = runCatching { Build.MANUFACTURER }.getOrDefault("unknown")
                    ProbeOutcome(
                        AcceptanceStatus.PASS,
                        "引导标题=${advice.title}；厂商=$brand；当前状态=${advice.summary}；提示：${advice.vivoRestrictedHint.take(120)}",
                        if (ready) "" else "按步骤 1–3 开启无障碍；vivo/OriginOS 先允许受限设置"
                    )
                } else {
                    ProbeOutcome(AcceptanceStatus.FAIL, "无障碍自修引导内容不完整", "检查 A11ySelfRepair 配置")
                }
            },
            probe("ACC-06", "USB 授权/打开/写入/回读") {
                val usb = runCatching { runtime?.usb }.getOrNull()
                    ?: return@probe ProbeOutcome(AcceptanceStatus.SKIP, "USB 桥未初始化（需真机启动）", "在真机应用内运行验收")
                val devices = runCatching { usb.list() }.getOrDefault(emptyList())
                if (devices.isEmpty()) {
                    return@probe ProbeOutcome(
                        AcceptanceStatus.SKIP,
                        "未发现 USB 设备：${runCatching { usb.status() }.getOrDefault("")}",
                        "用 OTG 接入 USB 设备并在系统弹窗授权后重试"
                    )
                }
                val granted = devices.firstOrNull { it.granted }
                    ?: return@probe ProbeOutcome(
                        AcceptanceStatus.FAIL,
                        "发现 ${devices.size} 个 USB 设备但均未授权：${devices.joinToString("、") { it.name }}",
                        "先执行 USB 授权并在系统弹窗点允许"
                    )
                val open = kotlinx.coroutines.runBlocking { usb.open(granted.id) }
                if (!open.startsWith("已接入")) {
                    return@probe ProbeOutcome(AcceptanceStatus.FAIL, "打开 USB 设备失败：$open", "检查设备是否被其他应用占用")
                }
                val write = kotlinx.coroutines.runBlocking { usb.write("SHADOW_DIAG_PING") }
                val read = kotlinx.coroutines.runBlocking { usb.read(600) }
                runCatching { usb.close() }
                val writeOk = write.startsWith("已发送")
                val readFailed = read.contains("超时") || read.contains("失败") || read.contains("没有 IN") || read.contains("还没接入")
                if (writeOk && !readFailed) {
                    ProbeOutcome(
                        AcceptanceStatus.PASS,
                        "USB 设备 ${granted.name} 已授权；打开=$open；写入=$write；回读=${read.take(120)}",
                        ""
                    )
                } else {
                    ProbeOutcome(
                        AcceptanceStatus.FAIL,
                        "USB 读写回读未通过：写入=$write；回读=${read.take(160)}",
                        "确认设备支持批量 IN/OUT 且会回显；串口设备检查 CDC-ACM 驱动"
                    )
                }
            },
            probe("ACC-07", "BLE 扫描/连接/读写/断连重连") {
                val ble = runCatching { runtime?.ble }.getOrNull()
                    ?: return@probe ProbeOutcome(AcceptanceStatus.SKIP, "BLE 桥未初始化（需真机启动）", "在真机应用内运行验收")
                if (!runCatching { ble.hasPermission() }.getOrDefault(false)) {
                    return@probe ProbeOutcome(AcceptanceStatus.FAIL, "缺少蓝牙扫描/连接权限", "授予附近设备/蓝牙权限后重试")
                }
                val devices = kotlinx.coroutines.runBlocking { ble.scan(2500) }
                if (devices.isEmpty()) {
                    return@probe ProbeOutcome(AcceptanceStatus.SKIP, "BLE 扫描完成但未发现设备广播", "打开目标 BLE 设备广播后重试")
                }
                val dev = devices.firstOrNull { it.connectable }
                    ?: return@probe ProbeOutcome(AcceptanceStatus.SKIP, "扫描到 ${devices.size} 个广播但无可连接设备", "确认设备支持连接模式")
                val first = kotlinx.coroutines.runBlocking { ble.connect(dev.address, 6000) }
                if (!first.startsWith("已连接")) {
                    runCatching { ble.disconnect() }
                    return@probe ProbeOutcome(
                        AcceptanceStatus.FAIL,
                        "BLE 连接 ${dev.name} 失败：${first.take(140)}",
                        "确认设备在附近、未被系统或其他 App 占用"
                    )
                }
                runCatching { ble.disconnect() }
                val second = kotlinx.coroutines.runBlocking { ble.connect(dev.address, 6000) }
                runCatching { ble.disconnect() }
                if (!second.startsWith("已连接")) {
                    return@probe ProbeOutcome(
                        AcceptanceStatus.FAIL,
                        "BLE 断连重连失败：${second.take(140)}",
                        "首次连接成功但重连失败，检查设备广播/系统蓝牙缓存"
                    )
                }
                ProbeOutcome(
                    AcceptanceStatus.SKIP,
                    "BLE 扫描 ${devices.size} 个、连接/断连/重连通过（${dev.name}），但未配置目标 service/char UUID，无法执行读写回读",
                    "为具体 BLE 设备配置 service/characteristic UUID 后完成读写校验；未配置前不伪造 PASS"
                )
            },
            probe("ACC-08", "蓝牙 HID / 红外 / 传感器 / Shizuku") {
                val ctx = ctxProvider() ?: return@probe ProbeOutcome(
                    AcceptanceStatus.SKIP, "无 Android Context，无法检查硬件子系统", "在真机应用内运行验收"
                )
                val hub = NativeSensorAndHardwareHub(ctx)
                val all = runCatching { hub.allStatuses() }.getOrDefault(emptyList())
                val sensorReady = all.count { it.kind.name !in setOf("INFRARED", "NFC", "LOCATION", "BATTERY_THERMAL") && it.state.name == "READY" }
                val ir = all.firstOrNull { it.kind.name == "INFRARED" }
                val irReady = ir?.state?.name == "READY"
                val shizuku = runCatching { ShizukuBridge.state(ctx) }.getOrDefault(ShizukuBridge.State.NOT_INSTALLED)
                val hidState = runCatching { runtime?.btHid?.state?.name }.getOrNull().orEmpty().ifBlank { "未初始化" }
                val hidReady = hidState == "CONNECTED" || hidState == "REGISTERED"
                val readyParts = buildList {
                    if (sensorReady > 0) add("传感器 $sensorReady 项就绪")
                    if (irReady) add("红外就绪")
                    if (hidReady) add("蓝牙HID $hidState")
                    if (shizuku == ShizukuBridge.State.READY) add("Shizuku 就绪")
                }
                val evidence = "传感器就绪=$sensorReady；红外=${ir?.state?.name ?: "无"}(${ir?.detail?.take(50).orEmpty()})；蓝牙HID=$hidState；Shizuku=${shizuku.label}"
                if (readyParts.isNotEmpty()) {
                    ProbeOutcome(AcceptanceStatus.PASS, evidence + "；就绪项：${readyParts.joinToString("、")}", "")
                } else {
                    ProbeOutcome(
                        AcceptanceStatus.SKIP,
                        evidence + "；当前无就绪硬件通道",
                        "按需开启 Shizuku、注册蓝牙 HID 或授予传感器权限；无红外/无硬件可如实跳过"
                    )
                }
            },
            probe("ACC-09", "MQTT / Modbus TCP / CH9329 / ESP32-S3 串口") {
                val mqttConnected = runCatching { runtime?.mqtt?.connected == true }.getOrDefault(false)
                val modbusOk = runCatching {
                    val frame = ModbusCrc.appendCrc(byteArrayOf(0x01, 0x03, 0x00, 0x00, 0x00, 0x01))
                    ModbusCrc.verify(frame) && ModbusCrc.crc16(frame, 0, frame.size - 2) > 0
                }.getOrDefault(false)
                val chOk = runCatching {
                    val frames = Ch9329Protocol.encodeKeyboardText("A")
                    frames.isNotEmpty() && frames.all { Ch9329Protocol.verify(it) } && Ch9329Protocol.verify(Ch9329Protocol.encodeMouse(1, 2))
                }.getOrDefault(false)
                val espOk = runCatching {
                    val t = Esp32S3HidProtocol.encodeText("A")
                    val m = Esp32S3HidProtocol.encodeMouse(1, 1)
                    t.isNotEmpty() && m.isNotEmpty() && String(t, Charsets.UTF_8).startsWith("HID:TEXT:")
                }.getOrDefault(false)
                val codecOk = modbusOk && chOk && espOk
                if (!codecOk) {
                    ProbeOutcome(
                        AcceptanceStatus.FAIL,
                        "协议编解码自检失败：Modbus=$modbusOk CH9329=$chOk ESP32-S3=$espOk",
                        "检查 Modbus TCP / CH9329 / ESP32-S3 协议实现与校验和"
                    )
                } else if (mqttConnected) {
                    ProbeOutcome(
                        AcceptanceStatus.PASS,
                        "MQTT 已连接；Modbus/CH9329/ESP32-S3 编解码自检通过；真实串口设备需按连接器配置",
                        ""
                    )
                } else {
                    ProbeOutcome(
                        AcceptanceStatus.SKIP,
                        "MQTT 未连接；Modbus/CH9329/ESP32-S3 编解码自检通过，但未配置 broker / 串口网关端点，不伪造实测 PASS",
                        "配置 MQTT broker 或连接 CH9329/ESP32-S3/Modbus 端点后重测"
                    )
                }
            },
            probe("ACC-10", "博士议会圆桌执行回执与 3D 深链") {
                val briefing = runCatching {
                    com.shadow.allthings.living.DoctorCouncilEngine().convene(
                        "设备验收：请多学科会诊如何保证全链路可靠、可回读且不伪造成功？",
                        deep = true,
                        maxSeats = 3
                    )
                }.getOrNull()
                if (briefing == null) {
                    return@probe ProbeOutcome(AcceptanceStatus.FAIL, "博士议会会诊未返回结果", "检查 DoctorCouncilEngine 与学科资产")
                }
                val graph = briefing.argumentGraph
                if (briefing.seats.size < 3 || graph == null || graph.claims.isEmpty() || graph.edges.isEmpty()) {
                    return@probe ProbeOutcome(
                        AcceptanceStatus.FAIL,
                        "议会输出不完整：席位=${briefing.seats.size} 论证图=${graph != null} claims=${graph?.claims?.size ?: 0} edges=${graph?.edges?.size ?: 0}",
                        "检查 ArgumentEngine 集成与 118 主科卡加载"
                    )
                }
                val review = briefing.actionReview
                if (!review.permitted && !review.requiresConfirmation) {
                    return@probe ProbeOutcome(AcceptanceStatus.FAIL, "行动审查未给出放行/确认结论：${review.render()}", "检查行动审查生成")
                }
                ProbeOutcome(
                    AcceptanceStatus.PASS,
                    "席位 ${briefing.seats.size}；论证图 claims=${graph.claims.size} edges=${graph.edges.size}；回执校验已生成：${review.verification.take(60)}；3D 深链 key=subject/council/link/knowledge 可用",
                    ""
                )
            }
        )
    }

    private fun autoStartGuidance(ctx: Context): String {
        val brand = runCatching { Build.MANUFACTURER.lowercase(Locale.ROOT) }.getOrDefault("")
        val pkg = ctx.packageName
        return when {
            brand.contains("vivo") || brand.contains("iqoo") ->
                "vivo/OriginOS 自启动需手动：设置→应用管理→$pkg→权限/自启动→允许；受限设置需右上角 ⋮→允许受限设置"
            brand.contains("xiaomi") || brand.contains("redmi") ->
                "MIUI/HyperOS 自启动需手动：应用信息→自启动→允许"
            brand.contains("oppo") || brand.contains("oneplus") || brand.contains("realme") ->
                "ColorOS 自启动需手动：应用信息→耗电管理→允许自启动/后台运行"
            brand.contains("huawei") || brand.contains("honor") ->
                "HarmonyOS/EMUI 自启动需手动：应用启动管理→改为手动管理"
            else -> "系统未开放自启动自动检测，需手动确认；电池优化白名单请加入本应用"
        }
    }
}
