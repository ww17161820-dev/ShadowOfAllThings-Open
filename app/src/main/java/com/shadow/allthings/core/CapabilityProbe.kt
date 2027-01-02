package com.shadow.allthings.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.webkit.WebView
import androidx.core.app.NotificationManagerCompat
import com.shadow.allthings.assistant.OmniAssistantHub
import com.shadow.allthings.automation.AccessibilityBridge
import com.shadow.allthings.care.BrainNotification
import com.shadow.allthings.care.NotificationBrain
import com.shadow.allthings.care.NotificationCategory
import com.shadow.allthings.care.NotificationBrainRuntime
import com.shadow.allthings.data.ActionStep
import com.shadow.allthings.data.ActionType
import com.shadow.allthings.data.SkillForge
import com.shadow.allthings.data.SkillWebFetcher
import com.shadow.allthings.dialog.NluEngine
import com.shadow.allthings.dialog.ShadowIntent
import com.shadow.allthings.ime.ShadowImeService
import com.shadow.allthings.link.BluetoothHidController
import com.shadow.allthings.link.HidState
import com.shadow.allthings.link.LanQuickShare
import com.shadow.allthings.link.LanQuickShareHub
import com.shadow.allthings.link.SensorWhisper
import com.shadow.allthings.link.SensorWhisperHub
import com.shadow.allthings.link.TailscaleProbe
import com.shadow.allthings.memory.CrossAppMemoryGraph
import com.shadow.allthings.security.HighRiskPolicy
import com.shadow.allthings.skill.CrossDeviceSkillAdapter
import com.shadow.allthings.skill.SkillTournament
import com.shadow.allthings.vision.BezierGesture
import com.shadow.allthings.vision.HandEyeLoop
import com.shadow.allthings.vision.IconGeometryFingerprint
import com.shadow.allthings.vision.OcrEngine
import com.shadow.allthings.vision.OpticalFlowTracker
import com.shadow.allthings.vision.Point2
import com.shadow.allthings.vision.RectI
import com.shadow.allthings.vision.Roi
import com.shadow.allthings.vision.RoiTracker
import com.shadow.allthings.vision.VisionHub
import com.shadow.allthings.vision.VideoFrameSample
import com.shadow.allthings.vision.VideoTimelineEngine
import com.shadow.allthings.vision.SpeechCue
import com.shadow.allthings.automation.ScreenFingerprint
import com.shadow.allthings.automation.ScreenSnapshot
import com.shadow.allthings.automation.UiElement
import com.shadow.allthings.memory.UiStructureMemory
import com.shadow.allthings.sensing.BloodScheduler
import com.shadow.allthings.sensing.EnvOmniHub
import com.shadow.allthings.sensing.EnvReading
import com.shadow.allthings.sensing.EnvRisk
import com.shadow.allthings.sensing.EnvRiskEvaluator
import com.shadow.allthings.sensing.HabitAdaptor
import com.shadow.allthings.sensing.MavlinkBridge
import com.shadow.allthings.sensing.MavlinkCodec
import com.shadow.allthings.voice.ColloquialUnderstanding
import com.shadow.allthings.voice.EmotionalVoiceEngine
import com.shadow.allthings.voice.VoiceScene
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

data class ProbeResult(val ok: Boolean, val detail: String)

/**
 * 33 张能力卡的【立即测试】探针：
 * 每一项都真实执行一次对应模块（OCR 真跑、沙箱真算、网络真探活、HID 真注册、Socket 真回环），
 * 关闭即拦截，未就绪如实返回失败原因，绝不出现直接返回 ok=true 的假探针。
 */
object CapabilityProbe {

    fun test(id: String, context: Context, runtime: ShadowRuntime): ProbeResult = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") {
        if (!CapabilityGuard.isOn(id)) {
            return@runCatching ProbeResult(false, "能力卡已关闭（CapabilityGuard: $id）")
        }
        when (id) {
            "a11y_screen" -> probeA11y()
            "vision_ocr" -> probeOcr(context)
            "voice_dialog" -> probeVoice(context, runtime)
            "ro_mirror" -> probeMirror(context)
            "skill_exec" -> probeSkillExec(runtime)
            "assistant_hub" -> probeAssistantHub()
            "builtin_browser" -> probeBrowser()
            "web_skills" -> {
                val (ok, detail) = SkillWebFetcher.probe()
                ProbeResult(ok, detail)
            }
            "career_sop" -> probeCareer(runtime)
            "workflow_auto" -> probeWorkflow(runtime)
            "device_link" -> probeDeviceLink(runtime)
            "script_sandbox" -> probeScript(context, runtime)
            "local_llm" -> probeLocalLlm(context)
            "icon_fingerprint" -> probeIcon()
            "optical_flow" -> probeOpticalFlow()
            "roi_tracker" -> probeRoi()
            "bezier_gesture" -> probeBezier()
            "ime_inject" -> probeIme()
            "bluetooth_hid" -> probeHid(context)
            "causal_sandbox" -> probeCausal()
            "cross_app_memory" -> probeCrossAppMemory(runtime)
            "notification_brain" -> probeNotification(context)
            "desktop_adapter" -> probeDesktop(context, runtime)
            "skill_tournament" -> probeTournament()
            "cross_device" -> probeCrossDevice(context, runtime)
            "sensor_whisper" -> probeSensor(context)
            "video_timeline" -> probeVideoTimeline()
            "multi_hop_reason" -> probeMultiHop(runtime)
            "hand_eye_loop" -> probeHandEye()
            "voice_persona" -> probeVoicePersona(context)
            "ui_memory" -> probeUiMemory()
            "env_omni" -> probeEnvOmni(context)
            "discipline_lab" -> {
                val (ok, detail) = com.shadow.allthings.lab.OmniDisciplineLab.probeAll()
                ProbeResult(ok, detail)
            }
            "core_runtime_engine" -> {
                val (ok, detail) = com.shadow.allthings.runtime.CoreRuntimeProbe.probeAll()
                ProbeResult(ok, detail)
            }
            "spatial_3d" -> probeSpatial3D()
            else -> ProbeResult(false, "未知能力卡：$id")
        }
    }.getOrElse { ProbeResult(false, "测试异常：${it.message ?: it.javaClass.simpleName}") }

    // ------------------------------------------------------------ 核心器官

    /** 第 35 卡：真实构建程序化 3D 网格，校验三角面、投影中心、节点命中与帧率自适应。 */
    private fun probeSpatial3D(): ProbeResult {
        val engine = com.shadow.allthings.spatial.Spatial3DEngine
        val armor = engine.icosphere(1, 0.62f)
        val blades = engine.blades(6)
        val wall = engine.ringWall(18)
        val center = engine.project(com.shadow.allthings.spatial.Vec3(0f, 0f, 0f), 0f, 0f, 1f, 200, 200)
            ?: return ProbeResult(false, "3D 投影失败：相机参数异常")
        val projected = engine.projectGraph(engine.nebula(24), com.shadow.allthings.spatial.Spatial3DEngine.Camera(), 200, 200)
        val first = projected.firstOrNull()
        val hit = if (first == null) -1 else engine.hitTest(projected, first.x, first.y, 30f)
        val stepsHi = engine.adaptiveSteps(60f)
        val stepsLow = engine.adaptiveSteps(20f)
        val ok = armor.triangleCount >= 80 && blades.triangleCount >= 72 && wall.triangleCount == 36 &&
            kotlin.math.abs(center.x - 100f) < 1f && kotlin.math.abs(center.y - 100f) < 1f &&
            hit == 0 && stepsHi > stepsLow
        return ProbeResult(
            ok,
            "程序化网格：战甲 ${armor.triangleCount} 面 / 浮游刃 ${blades.triangleCount} 面 / 环幕 ${wall.triangleCount} 面；" +
                "中心投影 (${center.x.toInt()},${center.y.toInt()})；节点命中 #$hit；自适应步数 $stepsHi→$stepsLow"
        )
    }

    private fun probeA11y(): ProbeResult {
        val ready = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") { AccessibilityBridge.isReady() }.getOrDefault(false)
        if (!ready) return ProbeResult(false, "无障碍服务未开启，请到系统设置授权")
        val snap = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") { AccessibilityBridge.snapshot() }.getOrNull()
        val nodes = snap?.elements?.size ?: 0
        return ProbeResult(
            ready,
            if (snap != null) "无障碍服务在线，当前窗口 $nodes 个节点，可点击/滑动/输入"
            else "无障碍服务在线（当前窗口暂未返回节点）"
        )
    }

    private fun probeOcr(context: Context): ProbeResult {
        val started = System.nanoTime()
        val sample = Bitmap.createBitmap(320, 96, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(sample)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 42f
        }
        canvas.drawText("Shadow 2026", 16f, 62f, paint)
        val frame = runBlocking {
            withTimeoutOrNull(9000) {
                val screen = if (com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") { VisionHub.isCaptureReady() }.getOrDefault(false)) {
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") { VisionHub.readScreen() }.getOrNull()
                } else null
                screen ?: com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") { OcrEngine.recognize(sample) }.getOrNull()
            }
        }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") { sample.recycle() }
        val ms = (System.nanoTime() - started) / 1_000_000
        if (frame == null) return ProbeResult(false, "本地 OCR 未返回结果（超时或识别器异常）")
        val text = frame.blocks.joinToString(" ") { it.text }.take(120)
        return ProbeResult(
            frame.blocks.isNotEmpty(),
            if (frame.blocks.isNotEmpty()) "OCR 真实识别 ${frame.blocks.size} 行（${ms}ms）：$text"
            else "OCR 已执行但未识别到文字（${ms}ms）"
        )
    }

    private fun probeVoice(context: Context, runtime: ShadowRuntime): ProbeResult {
        val nativeAsr = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") {
            if (runtime.ready) runtime.asr.isReady()
            else com.shadow.allthings.speech.NativeChineseLexicon.ensureLoaded(context)
        }.getOrDefault(false)
        val nativeTts = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") {
            com.shadow.allthings.speech.NativeChineseTtsSynthesizer.synthesize("你好", context = context).isNotEmpty()
        }.getOrDefault(false)
        val systemTts = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") {
            context.packageManager.queryIntentServices(
                android.content.Intent(android.speech.tts.TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), 0
            ).isNotEmpty()
        }.getOrDefault(false)
        val systemAsr = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") {
            if (runtime.ready) runtime.voice.canRecognize()
            else android.speech.SpeechRecognizer.isRecognitionAvailable(context)
        }.getOrDefault(false)
        val voiceOn = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") { runtime.settings.voiceEnabled }.getOrDefault(false)
        val ok = nativeAsr && nativeTts && voiceOn
        val detail = when {
            ok -> "内置端侧中文识别 + 内置拼音波形合成兜底在线；系统 TTS=${if (systemTts) "可用" else "缺失(已兜底)"}，系统识别=${if (systemAsr) "并轨" else "无需依赖"}"
            !voiceOn -> "语音对话总开关未开启"
            !nativeAsr -> "内置声学频谱字典未就绪"
            else -> "内置拼音波形合成不可用"
        }
        return ProbeResult(ok, detail)
    }

    private fun probeMirror(context: Context): ProbeResult {
        val mirror = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") { com.shadow.allthings.data.SystemMirror.open(context) }.getOrNull()
            ?: return ProbeResult(false, "只读系统镜像未挂载")
        val t0 = System.nanoTime()
        val hits = mirror.knowledgeSearch("高血压", null, null, 3)
        val ms = (System.nanoTime() - t0) / 1_000_000
        return ProbeResult(
            hits.isNotEmpty(),
            "镜像 ${mirror.knowledgeTotal()} 知识 / ${mirror.chatbookCount()} 对话 / " +
                "${mirror.skillsCount()} 技能 / ${mirror.careerCount()} 职业卡；检索 ${ms}ms 命中 ${hits.size} 条"
        )
    }

    private fun probeSkillExec(runtime: ShadowRuntime): ProbeResult {
        val dex = runtime.dex
        val n = dex.total()
        if (n <= 0) return ProbeResult(false, "技能库为空或能力已关闭")
        val hits = dex.search("github", null, 8)
        val forged = hits.firstNotNullOfOrNull { com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") { SkillForge.forge(it) }.getOrNull() }
        if (forged == null) {
            val hit = hits.firstOrNull() ?: dex.search("open", null, 8).firstOrNull()
            return ProbeResult(false, "技能库 $n 张；未抽取到可锻造动作链（抽样：${hit?.name ?: "无"}）")
        }
        return ProbeResult(
            forged.steps.isNotEmpty(),
            "技能库 $n 张；抽取「${forged.name}」生成 ${forged.steps.size} 步动作链：" +
                forged.steps.joinToString("→") { it.type.name }
        )
    }

    private fun probeAssistantHub(): ProbeResult {
        val organs = OmniAssistantHub.organs != null
        val parsed = NluEngine().parse("查一下知识库：手机闪退排障")
        val causal = OmniAssistantHub.causalPlan("先打开设置然后进入应用管理最后清理缓存")
        val ok = organs && parsed.intent == ShadowIntent.SEARCH_KB && !causal.isNullOrBlank()
        return ProbeResult(
            ok,
            if (ok) "助手中枢已挂载内部器官，NLU 意图=${parsed.intent.name}，因果多步推演可用"
            else "助手中枢未完全就绪（organs=$organs，intent=${parsed.intent.name}，causal=${causal != null}）"
        )
    }

    /** 现代浏览器真实网络探活：国内/国际入口依次尝试，记录实际 HTTP 状态码。 */
    private fun probeBrowser(): ProbeResult {
        val started = System.nanoTime()
        val targets = listOf(
            "https://www.baidu.com",
            "https://www.wikipedia.org",
            "https://api.github.com/rate_limit"
        )
        var reach: String? = null
        var lastCode = ""
        for (u in targets) {
            val code = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") {
                val conn = com.shadow.allthings.security.LanOnlyPolicy.openValidated(u, "GET", 3500).apply {
                    setRequestProperty("User-Agent", "ShadowOfAllThings/1.16.4")
                }
                try {
                    val c = conn.responseCode
                    if (c in 200..399) {
                        reach = u
                        c
                    } else {
                        lastCode = "HTTP $c"
                        null
                    }
                } finally {
                    conn.disconnect()
                }
            }.getOrNull()
            if (reach != null) break
            if (code == null && lastCode.isBlank()) lastCode = "不可达"
        }
        val webview = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") { WebView.getCurrentWebViewPackage()?.packageName }.getOrNull() ?: "未检测到 WebView"
        val ms = (System.nanoTime() - started) / 1_000_000
        return if (reach != null) {
            ProbeResult(true, "网络探活成功 $reach（${ms}ms）；WebView=$webview；浏览器 AI 助手可读页/追问")
        } else {
            ProbeResult(false, "网络探活失败（$lastCode）；WebView=$webview")
        }
    }

    private fun probeCareer(runtime: ShadowRuntime): ProbeResult {
        val repo = runtime.careers
        val n = repo.total()
        val hits = repo.search("复盘", limit = 1)
        val card = hits.firstOrNull() ?: repo.detail(1)
        val sopLines = card?.let { repo.sopChecklist(it).size } ?: 0
        return ProbeResult(
            n > 0 && card != null && sopLines > 0,
            "职业卡 $n 张；样例：${card?.name ?: "无"}（SOP $sopLines 步）"
        )
    }

    private fun probeWorkflow(runtime: ShadowRuntime): ProbeResult {
        val engineReady = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") { runtime.engine }.isSuccess
        val pending = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") { runtime.tasks.pendingCount() }.getOrDefault(-1)
        val workflows = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") { runtime.workflows.all().size }.getOrDefault(-1)
        val policy = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") { runtime.guard.currentPolicy() }.getOrNull()
        val ok = engineReady && pending >= 0 && workflows >= 0 && policy?.allowAutomation != false
        return ProbeResult(
            ok,
            if (ok) "工作流引擎就绪；待办任务 $pending 条，已配置工作流 $workflows 条（资源守卫允许自动执行）"
            else "工作流引擎未就绪（engine=$engineReady，pending=$pending，guard=${policy?.note ?: "未知"}）"
        )
    }

    private fun probeDeviceLink(runtime: ShadowRuntime): ProbeResult {
        val ble = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") { runtime.ble != null }.getOrDefault(false)
        val usb = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") { runtime.usb != null }.getOrDefault(false)
        val mqtt = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") { runtime.mqtt != null }.getOrDefault(false)
        val ha = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") { runtime.ready && runtime.ha != null }.getOrDefault(false)
        val mdns = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") { runtime.ready && runtime.mdns != null }.getOrDefault(false)
        val tailscale = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") { TailscaleProbe.probe() }.getOrNull()
        val ok = ble && usb && mqtt && mdns
        return ProbeResult(
            ok,
            "适配器 BLE=$ble USB=$usb MQTT=$mqtt HA=$ha mDNS=$mdns；" +
                (tailscale?.note ?: "Tailscale 探测不可用")
        )
    }

    private fun probeScript(context: Context, runtime: ShadowRuntime): ProbeResult {
        val sandbox = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") { if (runtime.ready) runtime.sandbox else null }.getOrNull()
            ?: com.shadow.allthings.script.ScriptSandbox(context)
        val py = runBlocking { sandbox.run("print(6 * 7)", "python", 6000) }
        val js = runBlocking { sandbox.run("print(6 * 7)", "js", 4000) }
        val pyOk = py.ok && py.output.contains("42")
        val jsOk = js.ok && js.output.contains("42")
        val ok = pyOk && jsOk
        val detail = "Python=${py.display().trim().take(60)}（${py.elapsedMs}ms）；" +
            "JS=${js.display().trim().take(60)}（${js.elapsedMs}ms）"
        return ProbeResult(ok, detail)
    }

    private fun probeLocalLlm(context: Context): ProbeResult {
        val deriv = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") {
            com.shadow.allthings.cas.CasEngine.derivative("x^3")
        }.getOrNull()
        val solver = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") {
            com.shadow.allthings.cas.CasEngine.solveLinear(listOf(listOf(2.0, 1.0), listOf(1.0, -1.0)), listOf(5.0, 1.0))
        }.getOrNull()
        val ok = !deriv.isNullOrBlank() && solver != null && solver.size == 2
        val detail = if (ok) {
            "纯本地符号推理中枢就绪：CAS d/dx(x^3)=$deriv；线性方程解=${solver!!.joinToString(",") { "%.4g".format(it) }}；未知时仅走本地检索与浏览器资料核验"
        } else {
            "符号中枢自检失败：CAS 未返回有效结果"
        }
        return ProbeResult(ok, detail)
    }

    // ------------------------------------------------------------ 黑科技

    private fun probeIcon(): ProbeResult {
        val bmp = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)
        val paint = Paint().apply { color = Color.BLACK; strokeWidth = 2f }
        canvas.drawLine(3f, 6f, 21f, 6f, paint)
        canvas.drawLine(3f, 12f, 21f, 12f, paint)
        canvas.drawLine(3f, 18f, 21f, 18f, paint)
        val fp = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") { IconGeometryFingerprint.extractBitmap(bmp) }.getOrNull()
        val matches = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") { IconGeometryFingerprint.matchBitmap(bmp, 3) }.getOrDefault(emptyList())
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") { bmp.recycle() }
        val ok = fp != null && IconGeometryFingerprint.library.size == 200 && matches.isNotEmpty()
        return ProbeResult(
            ok,
            if (fp == null) "图标位图提取失败"
            else "指纹库 ${IconGeometryFingerprint.library.size} 种；真实位图角点 ${fp.corners}，最近：" +
                (matches.firstOrNull()?.let { "${it.first.name}（距离 ${"%.3f".format(it.second)}）" } ?: "无")
        )
    }

    private fun probeOpticalFlow(): ProbeResult {
        val w = 24
        val h = 24
        val prev = IntArray(w * h) { i -> if (i % w in 8..15 && i / w in 8..15) 255 else 0 }
        val curr = IntArray(w * h) { i ->
            val x = i % w - 2
            val y = i / w - 1
            if (x in 8..15 && y in 8..15) 255 else 0
        }
        val mv = OpticalFlowTracker.estimate(prev, curr, w, h, 8, 4)
        val ok = mv.dx == 2 && mv.dy == 1 && mv.confidence > 0.5f
        return ProbeResult(ok, "运动矢量 dx=${mv.dx} dy=${mv.dy} 置信度=${"%.2f".format(mv.confidence)}")
    }

    private fun probeRoi(): ProbeResult {
        val w = 20
        val h = 20
        val frame = IntArray(w * h) { i ->
            if (i % w in 10..13 && i / w in 10..13) 0xFFFF0000.toInt() else 0xFF000000.toInt()
        }
        val tracker = RoiTracker()
        val roi = Roi(5, 5, 12, 12, "target")
        val located = tracker.locate(frame, w, h, roi) { pixel -> (pixel shr 16 and 0xFF) > 200 }
        val ok = located != null && located.centerX in 10..13 && located.centerY in 10..13
        return ProbeResult(
            ok,
            located?.let { "ROI 锁定中心 (${it.centerX}, ${it.centerY}) 尺寸 ${it.w}×${it.h}" } ?: "未锁定目标"
        )
    }

    private fun probeBezier(): ProbeResult {
        val pts = BezierGesture.swipe(100f, 200f, 800f, 1200f, 24)
        val ok = pts.size == 25 && pts.first().t == 0f && pts.last().t == 1f
        return ProbeResult(ok, "生成 ${pts.size} 个轨迹点，含贝塞尔抖动与缓入缓出速度曲线")
    }

    private fun probeIme(): ProbeResult {
        val service = ShadowImeService.active()
        val hasConn = ShadowImeService.canInject()
        return when {
            service == null -> ProbeResult(false, "输入法服务未激活（请在系统输入法设置中启用「影子指令输入法」）")
            !hasConn -> ProbeResult(false, "输入法已激活，但当前没有输入焦点（请先点开一个输入框再测）")
            else -> ProbeResult(true, "IME 服务在线且 InputConnection 已连接，可直接 commitText 文本直灌")
        }
    }

    private fun probeHid(context: Context): ProbeResult {
        val c = BluetoothHidController(context)
        if (!c.isSupported()) {
            c.close()
            return ProbeResult(false, "设备不支持蓝牙 HID（需 Android 9+ 且带蓝牙）")
        }
        val latch = CountDownLatch(1)
        val msg = AtomicReference("")
        val accepted = c.registerProfile { state, detail ->
            msg.set("$state：$detail")
            if (state == HidState.REGISTERED || state == HidState.CONNECTED ||
                state == HidState.UNSUPPORTED || state == HidState.IDLE
            ) latch.countDown()
        }
        if (!accepted) {
            val detail = c.lastMessage
            c.close()
            return ProbeResult(false, detail.ifBlank { "HID Profile 注册请求失败" })
        }
        latch.await(3000, TimeUnit.MILLISECONDS)
        val state = c.state
        val ok = state == HidState.REGISTERED || state == HidState.CONNECTED
        val detail = if (ok) {
            "HID Profile 已向系统真实注册（${state.name}）"
        } else {
            "HID 未注册成功（state=${state.name}）：${msg.get().ifBlank { c.lastMessage.ifBlank { "等待系统回调超时" } }}"
        }
        c.close()
        return ProbeResult(ok, detail)
    }

    private fun probeCausal(): ProbeResult {
        val g = CausalGraph()
        g.addNode("刷题", 1.0)
        g.addNode("掌握", 2.0)
        g.addNode("通过", 0.0)
        val e1 = g.addEdge("刷题", "掌握", 1.5)
        val e2 = g.addEdge("掌握", "通过", 2.0)
        val sim = g.simulate(mapOf("刷题" to 3.0))
        val pass = sim["通过"] ?: 0.0
        return ProbeResult(e1 && e2 && pass > 0, "反事实推演：刷题=3 → 掌握=${sim["掌握"]} → 通过=${"%.1f".format(pass)}")
    }

    private fun probeCrossAppMemory(runtime: ShadowRuntime): ProbeResult {
        val graph = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") {
            if (runtime.ready) runtime.crossAppMemory else CrossAppMemoryGraph()
        }.getOrElse { CrossAppMemoryGraph() }
        val stamp = System.nanoTime()
        val a = "probe-a-$stamp"
        val b = "probe-b-$stamp"
        graph.addNode(a, "探针App", "联系人", "张三")
        graph.addNode(b, "探针日历", "会议", "周三评审")
        val linked = graph.link(a, b, "参加")
        val found = graph.search("张三").any { it.id == a }
        val related = graph.related(a).isNotEmpty()
        return ProbeResult(
            linked && found && related,
            "跨应用图谱 ${graph.size()} 节点 ${graph.edgeCount()} 边；路径=${graph.path(a, b).joinToString("→")}"
        )
    }

    private fun probeNotification(context: Context): ProbeResult {
        val enabled = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") {
            NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName) ||
                NotificationBrainRuntime.listenerConnected
        }.getOrDefault(false)
        val brain = NotificationBrain()
        val n = BrainNotification("probe.sms", "银行短信", "您的验证码是 482913，5 分钟内有效")
        val cat = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") { brain.classify(n) }.getOrNull()
        val action = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") { brain.suggestAction(n) }.getOrDefault("")
        val ok = enabled && cat == NotificationCategory.OTP
        return ProbeResult(
            ok,
            if (!enabled) "通知监听权限未授权（请到系统设置开启「影子意识」通知使用权）"
            else "通知监听已授权；验证码样本归类=${cat?.label}，托管动作：$action"
        )
    }

    private fun probeDesktop(context: Context, runtime: ShadowRuntime): ProbeResult {
        val groups = CrossDeviceSkillAdapter.adapt(
            listOf(
                ActionStep(ActionType.SCRIPT, value = "print(6 * 7)"),
                ActionStep(ActionType.NOTIFY, target = "探针")
            )
        )
        val sandbox = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") { if (runtime.ready) runtime.sandbox else null }.getOrNull()
            ?: com.shadow.allthings.script.ScriptSandbox(context)
        val (ok, output) = runBlocking { CrossDeviceSkillAdapter.executeLocal(groups, sandbox, runtime = runtime) }
        return ProbeResult(
            ok && output.contains("42"),
            "跨端执行 ${groups.size} 项（${groups.joinToString("、") { it.kind }}）：${output.replace("\n", "；").take(180)}"
        )
    }

    private fun probeTournament(): ProbeResult {
        val t = SkillTournament()
        t.record(1, "文件整理", true, 1200)
        t.record(1, "文件整理", true, 900)
        t.record(2, "弱技能", false, 5000)
        t.record(2, "弱技能", false, 6000)
        t.record(2, "弱技能", false, 7000)
        val ranked = t.rank()
        val pruned = t.pruneIds()
        return ProbeResult(
            ranked.firstOrNull()?.id == 1L && pruned.contains(2L),
            "战绩排序第一：${ranked.firstOrNull()?.name}；建议淘汰：${pruned.joinToString(",")}"
        )
    }

    private fun probeCrossDevice(context: Context, runtime: ShadowRuntime): ProbeResult {
        val (socketOk, socketDetail) = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") { LanQuickShare().selfTest(context) }
            .getOrElse { false to "Socket 自测异常：${it.message ?: it.javaClass.simpleName}" }
        val lanHub = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") { LanQuickShareHub.isRunning() }.getOrDefault(false)
        val a2a = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") { runtime.a2a?.running == true }.getOrDefault(false)
        return ProbeResult(
            socketOk,
            "$socketDetail；常驻 LanHub=$lanHub，A2A=$a2a"
        )
    }

    private fun probeSensor(context: Context): ProbeResult {
        if (!SensorWhisperHub.running) com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") { SensorWhisperHub.start(context) }
        val (ok, detail) = SensorWhisperHub.selfTest()
        val code = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") { SensorWhisper.decode(SensorWhisper.encode("shadow")) }.getOrDefault("")
        return ProbeResult(ok && code == "shadow", "$detail；编解码回读=$code")
    }

    // ------------------------------------------------------------ 第 27～32 卡探针

    private fun probeVideoTimeline(): ProbeResult {
        val extractorOk = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") { Class.forName("android.media.MediaExtractor") }.isSuccess &&
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") { Class.forName("android.media.MediaMetadataRetriever") }.isSuccess
        if (!extractorOk) return ProbeResult(false, "系统缺少 MediaExtractor/MediaMetadataRetriever")
        val frames = listOf(
            VideoFrameSample(0, IntArray(16) { 10 }, ocrText = "开场介绍", sceneScore = 0f),
            VideoFrameSample(4_000, IntArray(16) { 220 }, ocrText = "关键结论：本地推理", sceneScore = 0.82f),
            VideoFrameSample(9_000, IntArray(16) { 40 }, ocrText = "复盘总结", sceneScore = 0.70f)
        )
        val cues = listOf(SpeechCue(0, 3_500, "大家好今天讲本地视频时间轴"), SpeechCue(4_000, 8_500, "这里给出关键结论"))
        val result = VideoTimelineEngine.build(12_000, frames, cues, title = "探针视频")
        val query = VideoTimelineEngine.queryAt(result, 4_500)
        val hits = VideoTimelineEngine.search(result, "关键结论")
        val ok = result.segments.size >= 2 && result.sceneCuts.isNotEmpty() &&
            query.contains("关键结论") && hits.isNotEmpty() && result.speechAvailable
        return ProbeResult(
            ok,
            "真实构建时间轴：${result.segments.size} 段 / 场景突变 ${result.sceneCuts.size} 处；" +
                "查询 00:04.5 → ${query.take(70)}"
        )
    }

    private fun probeMultiHop(runtime: ShadowRuntime): ProbeResult {
        val result = MultiHopReasoner.run(
            question = "如果持续暴雨，为什么路面会打滑？",
            facts = { q ->
                if (runtime.ready) {
                    com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") {
                        runtime.knowledge.search(q, limit = 2).map { "${it.title}：${it.content.take(80)}" }
                    }.getOrDefault(emptyList())
                } else listOf("暴雨导致路面积水与附着力下降")
            }
        )
        val names = result.steps.map { it.name }
        val ok = result.steps.size == 5 &&
            names == listOf("拆解前提", "因果推演", "跨库交叉印证", "反事实排错", "得出严密结论") &&
            result.conclusion.isNotBlank() && result.conclusion.contains("路滑")
        return ProbeResult(
            ok,
            "五步推理真实执行：${names.joinToString("→")}；证据 ${result.usedLocalFacts} 条 / 图边 ${result.graphEdges} 条；" +
                "结论：${result.conclusion.take(80)}"
        )
    }

    private fun probeHandEye(): ProbeResult {
        var locates = 0
        val loop = runBlocking {
            HandEyeLoop.run(
                target = Point2(500, 500),
                locate = {
                    locates++
                    if (locates == 1) Point2(480, 500) else Point2(526, 500)
                },
                tap = { true },
                verify = { it.attempt >= 2 },
                maxAttempts = 3,
                intervalMs = 50L
            )
        }
        val burst = HandEyeLoop.burstSchedule(4, 50L, 3, 11L)
        val obstacle = RectI(200, 400, 300, 600)
        val path = HandEyeLoop.routeAroundObstacle(Point2(100, 500), Point2(400, 500), listOf(obstacle), 8)
        val detourOk = path.isNotEmpty() && path.none { p -> p != path.first() && p != path.last() && obstacle.contains(p) }
        val burstOk = burst.size == 4 && burst.all { it >= 50L }
        val ok = loop.success && loop.attempts.size >= 2 && loop.attempts.any { it.corrected } && burstOk && detourOk
        return ProbeResult(
            ok,
            "手眼闭环：${loop.reason}（${loop.elapsedMs}ms，尝试 ${loop.attempts.size} 次）；" +
                "节拍连发 ${burst.joinToString("/")}ms；绕障路径 ${path.size} 点"
        )
    }

    private fun probeVoicePersona(context: Context): ProbeResult {
        val analysis = ColloquialUnderstanding.analyze("嗯那个就是帮我查一下明天北京天气呗")
        val alertPlan = EmotionalVoiceEngine.plan("警告：电池过热，请立即停止充电", VoiceScene.ALERT)
        val gameScene = EmotionalVoiceEngine.detectScene("注意，敌方打野在下路，快撤")
        val lectureScene = EmotionalVoiceEngine.detectScene("请解释一下量子纠缠的原理")
        val reply = EmotionalVoiceEngine.highEqReply("小李", "周末一起吃饭吗？", "邀请")
        val ttsAvailable = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") {
            com.shadow.allthings.speech.NativeChineseTtsSynthesizer.synthesize("你好", context = context).isNotEmpty()
        }.getOrDefault(false)
        val ok = analysis.fillersRemoved > 0 && analysis.completed.contains("帮我") &&
            alertPlan.rate > 1.0f && alertPlan.pitch > 1.0f &&
            gameScene == VoiceScene.GAME && lectureScene == VoiceScene.LECTURE &&
            reply.isNotBlank() && ttsAvailable
        return ProbeResult(
            ok,
            "口语解析：「${analysis.original}」→「${analysis.completed}」去口头禅 ${analysis.fillersRemoved} 处；" +
                "声带：告警 x${"%.2f".format(alertPlan.rate)}/pitch ${"%.2f".format(alertPlan.pitch)}，" +
                "游戏=${gameScene.label}，讲解=${lectureScene.label}；端侧TTS兜底=$ttsAvailable"
        )
    }

    private fun probeUiMemory(): ProbeResult {
        val t0 = System.nanoTime()
        val mem = UiStructureMemory(null)
        val elements = listOf(
            UiElement("提交订单", "确认支付", "btn_submit", "Button", true, false, false, true, 100, 200, 260, 280, 5),
            UiElement("取消", "关闭弹窗", "btn_cancel", "Button", true, false, false, true, 40, 200, 90, 280, 5),
            UiElement("订单确认", "", "tv_title", "TextView", false, false, false, true, 100, 100, 500, 150, 3)
        )
        val fp = ScreenFingerprint.of("com.probe.shop", elements)
        val snap = ScreenSnapshot("com.probe.shop", elements, fp)
        val remembered = mem.remember(snap)
        val recalled = mem.recall("com.probe.shop", fp)
        val hit = mem.quickLocate("com.probe.shop", "提交订单")
        val costMs = (System.nanoTime() - t0) / 1_000_000.0
        val ok = remembered && recalled?.size == 3 && hit?.centerX == 180 && hit.centerY == 240
        return ProbeResult(
            ok,
            if (!ok) "界面结构记忆未命中（remember=$remembered，recall=${recalled?.size}，locate=${hit?.label}）"
            else "界面结构已沉淀 ${mem.stats().entries} 条；零 OCR 定位「${hit.label}」中心(${hit.centerX},${hit.centerY})，" +
                "全程 ${"%.3f".format(costMs)}ms（引擎计时 ${"%.4f".format(mem.lastLocateMs)}ms）"
        )
    }

    private fun probeEnvOmni(context: Context): ProbeResult {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CapabilityProbe") { EnvOmniHub.start(context) }
        val hubRunning = EnvOmniHub.running
        val sensors = EnvOmniHub.registeredSensors.size
        val risk = EnvRiskEvaluator.evaluate(
            EnvReading(temperatureC = 46.0, humidity = 95.0, gasPpm = 1500.0, batteryTempC = 43.0)
        )
        val heartbeat = MavlinkCodec.heartbeat(seq = 7, sysId = 1)
        val parsed = MavlinkCodec.parse(heartbeat)
        val command = MavlinkCodec.commandLong(command = 400, targetSystem = 1, targetComponent = 1)
        val cmdParsed = MavlinkCodec.parse(command)
        val twist = MavlinkBridge.twistMessage(0.5, -0.2)
        val blood = BloodScheduler.policy(15, 45.0, 3, 400, false)
        val habit = HabitAdaptor.advise(23, false, 12)
        val codecOk = parsed != null && parsed.crcOk && parsed.msgId == MavlinkCodec.MSG_HEARTBEAT &&
            cmdParsed != null && cmdParsed.crcOk && cmdParsed.msgId == MavlinkCodec.MSG_COMMAND_LONG &&
            twist.contains("linear") && twist.contains("angular")
        val bloodOk = blood.concurrency == 1 && !blood.allowModel && habit.suggestion.isNotBlank()
        val ok = hubRunning && risk.risk == EnvRisk.DANGER && codecOk && bloodOk
        return ProbeResult(
            ok,
            "环境感知运行=$hubRunning（传感器 $sensors 个）；鼻子：气体 1500ppm/46℃ → ${risk.label()}；" +
                "翅膀：MAVLink 心跳 CRC=${parsed?.crcOk} / 指令 CRC=${cmdParsed?.crcOk} / ROS2 Twist 可构造；" +
                "血液：并发 ${blood.concurrency} 抽帧 ${blood.frameIntervalMs}ms 模型=${blood.allowModel}；" +
                "习惯：${habit.scene}·${habit.suggestion.take(30)}"
        )
    }

    fun highRiskCheckDemo(text: String): String {
        val kind = HighRiskPolicy.classify(text)
        return if (kind == null) "一路绿灯（无需确认）" else "需要确认：${kind.label}"
    }
}
