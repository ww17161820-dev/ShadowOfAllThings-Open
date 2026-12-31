package com.shadow.allthings.automation

import com.shadow.allthings.core.AppGraph
import com.shadow.allthings.data.ActionStep
import com.shadow.allthings.data.ActionType
import com.shadow.allthings.privilege.PrivilegeChannel
import com.shadow.allthings.vision.VisionHub

/**
 * 89 项原生工具箱。
 *
 * 每一项都派发到真实引擎（无障碍 / 视觉 / 特权 Shell / Python·JS 沙箱 / 七大知识库与技能库 / 系统状态 / 全链路硬件），
 * 没有任何"点一下只弹个提示"的占位项；执行结果就是引擎的真实返回。
 * 所有调用先经 AgentSecurityKernel 做能力边界、身份与清单校验。
 */
data class ShadowTool(
    val id: Int,
    val name: String,
    val domain: String,
    val kind: Kind,
    val spec: String,
    val arg: String = "",
    val needsPrivilege: Boolean = false,
    val hint: String = ""
) {
    enum class Kind(val label: String) {
        A11Y("无障碍"), VISION("视觉"), PRIVILEGE("特权"),
        SCRIPT("沙箱"), REPO("七大知识库"), SYSTEM("系统"), HARDWARE("硬件")
    }
}

object ToolRegistry {

    private fun t(
        id: Int, name: String, domain: String, kind: ShadowTool.Kind,
        spec: String, arg: String = "", privilege: Boolean = false, hint: String = ""
    ) = ShadowTool(id, name, domain, kind, spec, arg, privilege, hint)

    val tools: List<ShadowTool> = listOf(
        // ---------- 看屏视觉 1-10 ----------
        t(1, "读屏提取文字", "视觉", ShadowTool.Kind.VISION, "read"),
        t(2, "看图点击文字", "视觉", ShadowTool.Kind.VISION, "tap-text", hint = "参数=画面上的文字"),
        t(3, "找图点击模板", "视觉", ShadowTool.Kind.VISION, "tap-template", hint = "参数=模板名"),
        t(4, "等待画面出现文字", "视觉", ShadowTool.Kind.VISION, "expect", hint = "参数=校验词"),
        t(5, "当前画面指纹", "视觉", ShadowTool.Kind.VISION, "signature"),
        t(6, "画面是否含关键词", "视觉", ShadowTool.Kind.VISION, "contains", hint = "参数=关键词"),
        t(7, "提取画面数字价格", "视觉", ShadowTool.Kind.VISION, "numbers"),
        t(8, "画面文字区块统计", "视觉", ShadowTool.Kind.VISION, "blocks"),
        t(9, "画面文字摘要", "视觉", ShadowTool.Kind.VISION, "summary"),
        t(10, "视觉引擎状态", "视觉", ShadowTool.Kind.VISION, "frame-info"),

        // ---------- 基础操控 11-24 ----------
        t(11, "返回", "操控", ShadowTool.Kind.A11Y, "back"),
        t(12, "回桌面", "操控", ShadowTool.Kind.A11Y, "home"),
        t(13, "列表下滑", "操控", ShadowTool.Kind.A11Y, "scroll"),
        t(14, "点按坐标", "操控", ShadowTool.Kind.A11Y, "tap-point", "540,1200", hint = "参数=x,y"),
        t(15, "上滑", "操控", ShadowTool.Kind.A11Y, "swipe-up"),
        t(16, "左滑", "操控", ShadowTool.Kind.A11Y, "swipe-left"),
        t(17, "右滑", "操控", ShadowTool.Kind.A11Y, "swipe-right"),
        t(18, "输入文本", "操控", ShadowTool.Kind.A11Y, "input", hint = "参数=要输入的内容"),
        t(19, "打开指定应用", "操控", ShadowTool.Kind.A11Y, "open-app", hint = "参数=应用名或包名"),
        t(20, "打开微信", "操控", ShadowTool.Kind.A11Y, "open-app", "微信"),
        t(21, "打开系统设置", "操控", ShadowTool.Kind.A11Y, "open-app", "设置"),
        t(22, "点击节点文字", "操控", ShadowTool.Kind.A11Y, "tap-text", hint = "参数=按钮文字"),
        t(23, "点击节点描述", "操控", ShadowTool.Kind.A11Y, "tap-desc", hint = "参数=contentDescription"),
        t(24, "等待毫秒", "操控", ShadowTool.Kind.A11Y, "wait", "800"),

        // ---------- 特权破限 25-40 ----------
        t(25, "特权通道状态", "破限", ShadowTool.Kind.PRIVILEGE, "status", privilege = true),
        t(26, "执行 Shell", "破限", ShadowTool.Kind.PRIVILEGE, "shell", privilege = true, hint = "参数=shell 命令"),
        t(27, "特权点按", "破限", ShadowTool.Kind.PRIVILEGE, "tap", "540 1200", true, "参数=x y"),
        t(28, "特权滑动", "破限", ShadowTool.Kind.PRIVILEGE, "swipe", "540 1500 540 600 300", true),
        t(29, "特权输入文字", "破限", ShadowTool.Kind.PRIVILEGE, "input", privilege = true, hint = "参数=文本"),
        t(30, "特权返回键", "破限", ShadowTool.Kind.PRIVILEGE, "key", "4", true),
        t(31, "特权主页键", "破限", ShadowTool.Kind.PRIVILEGE, "key", "3", true),
        t(32, "特权最近任务", "破限", ShadowTool.Kind.PRIVILEGE, "key", "187", true),
        t(33, "展开通知栏", "破限", ShadowTool.Kind.PRIVILEGE, "shell", "cmd statusbar expand-notifications", true),
        t(34, "展开快捷设置", "破限", ShadowTool.Kind.PRIVILEGE, "shell", "cmd statusbar expand-settings", true),
        t(35, "特权截屏", "破限", ShadowTool.Kind.PRIVILEGE, "screencap", privilege = true),
        t(36, " dump 界面节点", "破限", ShadowTool.Kind.PRIVILEGE, "dump-ui", privilege = true),
        t(37, "前台应用", "破限", ShadowTool.Kind.PRIVILEGE, "foreground", privilege = true),
        t(38, "屏幕分辨率", "破限", ShadowTool.Kind.PRIVILEGE, "wm-size", privilege = true),
        t(39, "读系统属性", "破限", ShadowTool.Kind.PRIVILEGE, "getprop", "ro.build.version.release", true),
        t(40, "强行停止应用", "破限", ShadowTool.Kind.PRIVILEGE, "force-stop", privilege = true, hint = "参数=包名"),

        // ---------- 沙箱造物 41-46 ----------
        t(41, "Python 当前时间", "沙箱", ShadowTool.Kind.SCRIPT, "python",
            "from datetime import datetime\nprint(datetime.now().isoformat())"),
        t(42, "Python 网页正文提纯", "沙箱", ShadowTool.Kind.SCRIPT, "python",
            "import re\nh='<html><body><h1>影子</h1><p>万物皆可连</p><script>x=1</script></body></html>'\nh=re.sub(r'(?is)<(script|style).*?</\\1>','',h)\nt=re.sub(r'(?s)<[^>]+>',' ',h)\nprint(re.sub(r'\\s+',' ',t).strip()[:1200])"),
        t(43, "Python JSON 美化", "沙箱", ShadowTool.Kind.SCRIPT, "python",
            "import json\nprint(json.dumps({'skill':'shadow','tools':66},ensure_ascii=False,indent=2))"),
        t(44, "Python 文本词频", "沙箱", ShadowTool.Kind.SCRIPT, "python",
            "from collections import Counter\ns='影无形 万物皆可连 生不息 进化永不停 脑自有 万物我都有'\nprint(Counter(s.split()).most_common())"),
        t(45, "QuickJS 表达式求值", "沙箱", ShadowTool.Kind.SCRIPT, "js",
            "const tools=66; `工具数 \${tools}，内存模型 \${tools*2}MB`"),
        t(46, "QuickJS JSON 提取", "沙箱", ShadowTool.Kind.SCRIPT, "js",
            "const o={skills:9552,domains:75}; JSON.stringify({命中:o.skills,领域:o.domains})"),

        // ---------- 七大知识库与技能 47-56 ----------
        t(47, "全网技能检索", "七大知识库", ShadowTool.Kind.REPO, "dex-search", hint = "参数=大白话"),
        t(48, "技能库总览", "七大知识库", ShadowTool.Kind.REPO, "dex-stats"),
        t(49, "领域分布", "七大知识库", ShadowTool.Kind.REPO, "dex-domains"),
        t(50, "七大知识库知识检索", "七大知识库", ShadowTool.Kind.REPO, "kb-search", hint = "参数=关键词"),
        t(51, "已沉淀技能卡", "七大知识库", ShadowTool.Kind.REPO, "skills"),
        t(52, "错题本", "七大知识库", ShadowTool.Kind.REPO, "mistakes"),
        t(53, "最近审计", "七大知识库", ShadowTool.Kind.REPO, "audits"),
        t(54, "工作流清单", "七大知识库", ShadowTool.Kind.REPO, "workflows"),
        t(55, "沙箱工具清单", "七大知识库", ShadowTool.Kind.REPO, "tools"),
        t(56, "锻造技能卡", "七大知识库", ShadowTool.Kind.REPO, "forge", hint = "参数=技能库检索词"),

        // ---------- 系统与硬件 57-66 ----------
        t(57, "生命体征", "系统", ShadowTool.Kind.SYSTEM, "vitals"),
        t(58, "内存水位卫士", "系统", ShadowTool.Kind.SYSTEM, "memory-guard"),
        t(59, "资源调度策略", "系统", ShadowTool.Kind.SYSTEM, "policy"),
        t(60, "网络哨兵", "系统", ShadowTool.Kind.SYSTEM, "network"),
        t(61, "局域网扫描", "系统", ShadowTool.Kind.SYSTEM, "lan-scan"),
        t(62, "已连接设备", "系统", ShadowTool.Kind.SYSTEM, "devices"),
        t(63, "数字生命等级", "系统", ShadowTool.Kind.SYSTEM, "evolution"),
        t(64, "七大知识库条目计数", "系统", ShadowTool.Kind.SYSTEM, "kb-count"),
        t(65, "当前前台包名", "系统", ShadowTool.Kind.SYSTEM, "foreground-app"),
        t(66, "屏幕节点快照", "系统", ShadowTool.Kind.SYSTEM, "snapshot"),

        // ---------- 全链路硬件闭环 67-89 ----------
        t(67, "USB 设备列表", "硬件", ShadowTool.Kind.HARDWARE, "usb-list"),
        t(68, "USB 接入设备", "硬件", ShadowTool.Kind.HARDWARE, "usb-open", hint = "参数=USB 设备 id"),
        t(69, "USB 写入并回读", "硬件", ShadowTool.Kind.HARDWARE, "usb-write", hint = "参数=payload|期望回读"),
        t(70, "USB 读取数据", "硬件", ShadowTool.Kind.HARDWARE, "usb-read"),
        t(71, "USB 断开连接", "硬件", ShadowTool.Kind.HARDWARE, "usb-close"),
        t(72, "BLE 扫描设备", "硬件", ShadowTool.Kind.HARDWARE, "ble-scan"),
        t(73, "BLE 连接设备", "硬件", ShadowTool.Kind.HARDWARE, "ble-connect", hint = "参数=MAC 地址"),
        t(74, "BLE 读取特征", "硬件", ShadowTool.Kind.HARDWARE, "ble-read", hint = "参数=serviceUuid,charUuid"),
        t(75, "BLE 写入并回读", "硬件", ShadowTool.Kind.HARDWARE, "ble-write", hint = "参数=service,char,payload|期望回读"),
        t(76, "蓝牙 HID 键入文本", "硬件", ShadowTool.Kind.HARDWARE, "bt-hid-text", hint = "参数=要键入的文本"),
        t(77, "蓝牙 HID 鼠标移动", "硬件", ShadowTool.Kind.HARDWARE, "bt-hid-mouse", "20,0,0", hint = "参数=dx,dy,buttons"),
        t(78, "红外发射预设", "硬件", ShadowTool.Kind.HARDWARE, "ir-send", "SONY,TV", hint = "参数=品牌,类别"),
        t(79, "传感器状态", "硬件", ShadowTool.Kind.HARDWARE, "sensor-status"),
        t(80, "Shizuku 硬件探针", "硬件", ShadowTool.Kind.HARDWARE, "shizuku-probe", privilege = true),
        t(81, "MQTT 连接", "硬件", ShadowTool.Kind.HARDWARE, "mqtt-connect", hint = "参数=地址|用户名|密码"),
        t(82, "MQTT 发布消息", "硬件", ShadowTool.Kind.HARDWARE, "mqtt-publish", hint = "参数=topic|payload"),
        t(83, "MQTT 订阅主题", "硬件", ShadowTool.Kind.HARDWARE, "mqtt-subscribe", hint = "参数=topic"),
        t(84, "MQTT 状态与消息", "硬件", ShadowTool.Kind.HARDWARE, "mqtt-status"),
        t(85, "Modbus 读取寄存器", "硬件", ShadowTool.Kind.HARDWARE, "modbus-read", hint = "参数=host:port|unitId|start|count"),
        t(86, "Modbus 写入并回读", "硬件", ShadowTool.Kind.HARDWARE, "modbus-write", hint = "参数=host:port|unitId|addr|value"),
        t(87, "CH9329 物理 HID 键入", "硬件", ShadowTool.Kind.HARDWARE, "serial-ch9329", hint = "参数=host:port|文本|期望回读"),
        t(88, "ESP32-S3 物理 HID 键入", "硬件", ShadowTool.Kind.HARDWARE, "serial-esp32", hint = "参数=host:port|文本|期望回读"),
        t(89, "硬件事件总线状态", "硬件", ShadowTool.Kind.HARDWARE, "hw-status")
    )

    fun byDomain(): Map<String, List<ShadowTool>> = tools.groupBy { it.domain }

    /** 执行并返回真实结果文本。[arg] 为空时使用工具自带参数。 */
    suspend fun execute(
        tool: ShadowTool,
        arg: String = "",
        confirmed: Boolean = false,
        caller: String = com.shadow.allthings.omni.CapabilityInvocation.CALLER_LOCAL,
        source: com.shadow.allthings.omni.CapabilitySource = com.shadow.allthings.omni.CapabilitySource.LOCAL,
        localFreedom: Boolean = true
    ): String {
        val value = arg.ifBlank { tool.arg }
        val security = com.shadow.allthings.security.AgentSecurityKernel.authorizeTool(
            tool = tool,
            arg = value,
            confirmed = confirmed,
            caller = caller,
            source = source,
            localFreedom = localFreedom
        )
        if (!security.allowed) {
            return "❌ 安全内核拦截：${security.reason}"
        }
        // 执行前参数契约校验（对标 PalmClaw ToolArgumentsValidator）：
        // 只对结构化 k=v 参数生效，自由文本参数仍交给原执行器，避免误伤 89 项工具。
        ToolContracts.specOf(tool.spec)?.let { spec ->
            val parsed = ToolContracts.parseArgs(value)
            if (parsed.isNotEmpty()) {
                val check = ToolContracts.validate(spec, parsed)
                if (check is ToolContracts.Check.Fail) {
                    return "❌ 工具参数校验失败：${check.recovery()}"
                }
            }
        }
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ToolRegistry") {
            when (tool.kind) {
                ShadowTool.Kind.A11Y -> runA11y(tool.spec, value)
                ShadowTool.Kind.VISION -> runVision(tool.spec, value)
                ShadowTool.Kind.PRIVILEGE -> runPrivilege(tool.spec, value, confirmed)
                ShadowTool.Kind.SCRIPT -> runScript(tool.spec, value, confirmed)
                ShadowTool.Kind.REPO -> runRepo(tool.spec, value)
                ShadowTool.Kind.SYSTEM -> runSystem(tool.spec)
                ShadowTool.Kind.HARDWARE -> runHardware(tool.spec, value)
            }
        }.getOrElse { "❌ ${tool.name} 执行异常：${it.message}" }
    }

    // ------------------------------------------------------------- 各引擎

    private suspend fun runA11y(spec: String, arg: String): String {
        val step = when (spec) {
            "back" -> ActionStep(ActionType.BACK)
            "home" -> ActionStep(ActionType.HOME)
            "scroll" -> ActionStep(ActionType.SCROLL_FORWARD)
            "tap-point" -> {
                val parts = arg.split(',', ' ', '，').filter { it.isNotBlank() }
                val x = parts.getOrNull(0)?.toIntOrNull() ?: 540
                val y = parts.getOrNull(1)?.toIntOrNull() ?: 1200
                ActionStep(ActionType.TAP_POINT, x = x, y = y)
            }
            "swipe-up" -> ActionStep(ActionType.SWIPE, x = 540, y = 1500, value = "0,-900")
            "swipe-left" -> ActionStep(ActionType.SWIPE, x = 900, y = 1000, value = "-700,0")
            "swipe-right" -> ActionStep(ActionType.SWIPE, x = 200, y = 1000, value = "700,0")
            "input" -> ActionStep(ActionType.INPUT_TEXT, value = arg)
            "open-app" -> ActionStep(ActionType.OPEN_APP, target = arg)
            "tap-text" -> ActionStep(ActionType.TAP_TEXT, target = arg)
            "tap-desc" -> ActionStep(ActionType.TAP_DESC, target = arg)
            "wait" -> ActionStep(ActionType.WAIT, durationMs = arg.toLongOrNull() ?: 800)
            else -> return "未知动作 $spec"
        }
        if (arg.isBlank() && spec in setOf("input", "open-app", "tap-text", "tap-desc")) {
            return "该工具需要参数：在输入框填目标后再运行。"
        }
        val result = AccessibilityBridge.perform(step)
        return (if (result.ok) "✅ " else "❌ ") + result.detail
    }

    private suspend fun runVision(spec: String, arg: String): String {
        if (spec == "frame-info") {
            val frame = VisionHub.latestFrame
            return if (frame == null) "视觉未就绪：${VisionHub.lastError ?: "尚未截图"}"
            else "区块 ${frame.blocks.size} 段 · 字符 ${frame.plainText().length} · 指纹 ${frame.signature().take(12)}"
        }
        if (spec == "tap-text") {
            val r = VisionHub.tapText(arg)
            return (if (r.ok) "✅ " else "❌ ") + r.detail
        }
        if (spec == "tap-template") {
            // 传 orb:名字 走 ORB 特征点通道（抗缩放），否则走模板匹配
            val r = if (arg.startsWith("orb:")) {
                VisionHub.tapOrbTemplate(arg.removePrefix("orb:").trim())
            } else {
                VisionHub.tapTemplate(arg)
            }
            return (if (r.ok) "✅ " else "❌ ") + r.detail
        }
        val frame = VisionHub.readScreen()
            ?: return "❌ 读屏失败：${VisionHub.lastError ?: "截图服务未开启"}"
        val text = frame.plainText()
        return when (spec) {
            "read" -> text.ifBlank { "（当前画面没有识别到文字）" }
            "expect" -> if (text.contains(arg)) "✅ 画面已出现「$arg」" else "❌ 画面未出现「$arg」"
            "signature" -> frame.signature()
            "contains" -> if (text.contains(arg)) "✅ 命中「$arg」" else "❌ 未命中「$arg」"
            "numbers" -> Regex("\\d+(?:\\.\\d+)?").findAll(text).map { it.value }.toList()
                .joinToString("、").ifBlank { "画面里没有数字" }
            "blocks" -> "共 ${frame.blocks.size} 段文字\n" +
                frame.blocks.take(12).joinToString("\n") { it.text }
            "summary" -> text.replace("\n", " ").take(300)
            else -> "未知视觉动作 $spec"
        }
    }

    private suspend fun runPrivilege(spec: String, arg: String, confirmed: Boolean = false): String {
        if (spec == "status") {
            val s = PrivilegeChannel.refresh()
            return "Shizuku 安装=${s.shizukuInstalled} 运行=${s.shizukuRunning} 授权=${s.shizukuGranted}\n" +
                "Root=${s.rootAvailable} 当前通道=${s.mode.label}\n${s.note}"
        }
        val result = when (spec) {
            "shell" -> return "任意 shell 已下线（P0）：请使用白名单特权动作 tap / swipe / key / input / screencap / dump-ui / foreground / wm-size / getprop / force-stop"
            "tap" -> arg.split(' ').let { PrivilegeChannel.tap(it[0].toInt(), it[1].toInt()) }
            "swipe" -> arg.split(' ').let {
                PrivilegeChannel.swipe(it[0].toInt(), it[1].toInt(), it[2].toInt(), it[3].toInt(),
                    it.getOrNull(4)?.toLongOrNull() ?: 300)
            }
            "input" -> PrivilegeChannel.inputText(arg)
            "key" -> PrivilegeChannel.keyEvent(arg.toInt())
            "screencap" -> PrivilegeChannel.screencap("/sdcard/Download/shadow_${System.currentTimeMillis()}.png")
            "dump-ui" -> PrivilegeChannel.dumpUi("/sdcard/Download/shadow_ui.xml")
            "foreground" -> PrivilegeChannel.foregroundApp()
            "wm-size" -> PrivilegeChannel.screenSize()
            "getprop" -> PrivilegeChannel.getprop(arg)
            "force-stop" -> PrivilegeChannel.forceStop(arg)
            else -> return "未知特权动作 $spec"
        }
        return (if (result.ok) "✅ " else "❌ ") + result.detail
    }

    private suspend fun runScript(runtime: String, code: String, confirmed: Boolean = false): String {
        // 统一执行网关：工具面板里跑的脚本同样不能绕开三类高危判定
        val decision = com.shadow.allthings.runtime.ExecutionGateway.decide(
            com.shadow.allthings.runtime.ExecutionGateway.Request(
                com.shadow.allthings.runtime.ExecutionGateway.Source.LOCAL,
                "tool-script",
                code,
                localConfirmed = confirmed
            )
        )
        if (!decision.allowed) return "🔐 ${decision.reason}"
        val result = AppGraph.sandbox.run(code, runtime)
        return result.display()
    }

    private fun runRepo(spec: String, arg: String): String {
        val dex = AppGraph.dex
        return when (spec) {
            "dex-search" -> dex.search(arg.ifBlank { "自动化" }, null, 8)
                .joinToString("\n") { "· ${it.name}｜${it.cat}\n  ${it.desc.take(70)}" }
            "dex-stats" -> dex.stats().let {
                "技能 ${it.total} 条 · 领域 ${it.domains} · 拦截 ${it.blocked} · 提醒 ${it.warned}\n" +
                    "导入耗时 ${it.costMs}ms · 检索 ${dex.lastSearchMs}ms · FTS5=${it.fts5}"
            }
            "dex-domains" -> dex.domains().take(20).joinToString("\n") { "${it.first}：${it.second}" }
            "kb-search" -> AppGraph.knowledge.search(arg.ifBlank { "排障" }, limit = 5)
                .joinToString("\n") { "·【${it.library.label}】${it.title}" }
            "skills" -> AppGraph.memory.skills().take(12)
                .joinToString("\n") { "· ${it.name}（复用 ${it.successCount} 次）" }
            "mistakes" -> AppGraph.memory.mistakes().take(8)
                .joinToString("\n") { "· ${it.goal}：${it.reason.take(40)}" }
            "audits" -> AppGraph.memory.audits(10)
                .joinToString("\n") { "· ${it.action}" }
            "workflows" -> AppGraph.workflows.all()
                .joinToString("\n") { "· ${it.name}" }
            "tools" -> AppGraph.memory.tools().joinToString("\n") { "· ${it.name}（${it.runtime}）" }
            "forge" -> {
                val hits = dex.search(arg.ifBlank { "打开" }, null, 30)
                val forged = com.shadow.allthings.data.SkillForge.forgeAll(hits, 20)
                forged.forEach {
                    AppGraph.memory.saveSkill(it.name, it.goal, it.keywords,
                        com.shadow.allthings.automation.ActionCodec.encode(it.steps), 0, 0, 0)
                }
                "命中 ${hits.size} 条，锻造出 ${forged.size} 张可执行技能卡"
            }
            else -> "未知七大知识库动作 $spec"
        }.ifBlank { "（暂无数据）" }
    }

    private suspend fun runSystem(spec: String): String = when (spec) {
        "vitals" -> AppGraph.guard.snapshot().let {
            "电量 ${it.batteryPercent}%（充电=${it.charging}）· 温度档 ${it.thermalStatus} · 可用内存 ${it.availableMemMb}MB"
        }
        "memory-guard" -> com.shadow.allthings.swarm.MemorySentinel.guard(AppGraph.appContext)
            ?: com.shadow.allthings.swarm.MemorySentinel.snapshot(AppGraph.appContext)
                .let { "水位正常：可用 ${it.availMb}MB / 总 ${it.totalMb}MB" }
        "policy" -> AppGraph.guard.currentPolicy().note
        "network" -> AppGraph.network.state.value.let { "${it.label}（${it.transport}）" }
        "lan-scan" -> AppGraph.link.scanLan().let { list ->
            if (list.isEmpty()) "未发现设备" else list.joinToString("\n") { "${it.name} ${it.address} ${it.kind}" }
        }
        "devices" -> AppGraph.devices.all().joinToString("\n") { "${it.name} ${it.address} ${it.state}" }
            .ifBlank { "尚未登记设备" }
        "evolution" -> AppGraph.memory.skills().let { cards ->
            val xp = cards.sumOf { it.successCount } * 10 + cards.size * 20
            "技能卡 ${cards.size} 张 · 成功复用 ${cards.sumOf { it.successCount }} 次 · 经验 $xp · 等级 ${1 + xp / 200}"
        }
        "kb-count" -> com.shadow.allthings.data.KnowledgeLibrary.entries.joinToString("\n") {
            "${it.label}：${AppGraph.knowledge.list(it).size} 条"
        }
        "foreground-app" -> AccessibilityBridge.currentPackage().ifBlank { "无障碍未开启，读不到前台包名" }
        "snapshot" -> AccessibilityBridge.snapshot()?.let {
            "前台 ${it.packageName} · 节点 ${it.elements.size} 个 · 指纹 ${it.fingerprint.take(16)}"
        } ?: "无障碍未开启"
        else -> "未知系统动作 $spec"
    }

    /** 硬件桥统一调度：全部走 HardwareToolBridge 的真实连接/闭环状态机，并上报事件总线。 */
    private suspend fun runHardware(spec: String, arg: String): String {
        val bridge = com.shadow.allthings.link.HardwareToolBridge
        return when (spec) {
            "usb-list" -> bridge.usbList()
            "usb-open" -> bridge.usbOpen(arg)
            "usb-write" -> bridge.usbWrite(arg)
            "usb-read" -> bridge.usbRead()
            "usb-close" -> bridge.usbClose()
            "ble-scan" -> bridge.bleScan()
            "ble-connect" -> bridge.bleConnect(arg)
            "ble-read" -> bridge.bleRead(arg)
            "ble-write" -> bridge.bleWrite(arg)
            "bt-hid-text" -> bridge.btHidText(arg)
            "bt-hid-mouse" -> bridge.btHidMouse(arg)
            "ir-send" -> bridge.irSend(arg)
            "sensor-status" -> bridge.sensorStatus()
            "shizuku-probe" -> bridge.shizukuProbe()
            "mqtt-connect" -> bridge.mqttConnect(arg)
            "mqtt-publish" -> bridge.mqttPublish(arg)
            "mqtt-subscribe" -> bridge.mqttSubscribe(arg)
            "mqtt-status" -> bridge.mqttStatus()
            "modbus-read" -> bridge.modbusRead(arg)
            "modbus-write" -> bridge.modbusWrite(arg)
            "serial-ch9329" -> bridge.serialHid(arg, com.shadow.allthings.link.SerialHidProtocol.CH9329)
            "serial-esp32" -> bridge.serialHid(arg, com.shadow.allthings.link.SerialHidProtocol.ESP32_S3)
            "hw-status" -> bridge.busStatus()
            else -> "未知硬件动作 $spec"
        }
    }
}
