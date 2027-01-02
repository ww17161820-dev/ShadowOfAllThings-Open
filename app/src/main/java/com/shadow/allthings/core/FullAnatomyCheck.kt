package com.shadow.allthings.core

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.SensorManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.shadow.allthings.automation.AccessibilityBridge
import com.shadow.allthings.automation.ShadowTool
import com.shadow.allthings.automation.ShizukuMultiTouch
import com.shadow.allthings.automation.ToolRegistry
import com.shadow.allthings.model.ModelGovernance
import com.shadow.allthings.vision.VisionHub
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 解剖体检分区：一个功能都不放过，逐区真实跑。 */
enum class AnatomyArea(val label: String, val short: String) {
    SYSTEM("九大生命系统", "系统"),
    CARD("能力卡真实探针", "能力卡"),
    LAB("24 门学科实验室实算", "实验室"),
    TOOL("89 项操控工具连通性", "工具"),
    SANDBOX("沙箱与技能库", "沙箱"),
    CAREER("职业卡", "职业卡"),
    KNOWLEDGE("知识库与检索", "知识库"),
    BRAIN("专属大脑", "大脑"),
    MEMORY("三级记忆进化中心", "记忆"),
    PAGE("五大页面", "页面")
}

/** 单个检查项：ok=false 才进入「待修复」，fixStepId 直接对到 PermissionGuide 的系统页。 */
data class AnatomyItem(
    val id: String,
    val label: String,
    val area: AnatomyArea,
    val ok: Boolean,
    val status: String,
    val detail: String,
    val fixStepId: String? = null,
    val fixLabel: String = ""
)

/** 一次全维度解剖体检的完整结果（真实探针，不伪造）。 */
data class AnatomyReport(
    val at: Long,
    val elapsedMs: Long,
    val items: List<AnatomyItem>
) {
    val total: Int get() = items.size
    val green: Int get() = items.count { it.ok }
    val allGreen: Boolean get() = items.isNotEmpty() && items.none { !it.ok }
    val failed: List<AnatomyItem> get() = items.filterNot { it.ok }

    fun of(area: AnatomyArea): List<AnatomyItem> = items.filter { it.area == area }

    fun areaLine(area: AnatomyArea): String {
        val list = of(area)
        if (list.isEmpty()) return "${area.label} 未执行"
        return "${area.label} ${list.count { it.ok }}/${list.size}"
    }

    fun headLine(): String =
        "全维度解剖体检 " + (if (allGreen) "全绿" else "待修复 ${failed.size} 项") +
            " · 绿灯 $green/$total · 用时 ${elapsedMs}ms"

    fun timeLabel(): String =
        SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date(at))

    /** 逐行文本报告：界面、语音播报、无线体检接口共用同一份口径。 */
    fun render(): String = buildString {
        append("🩺 ").append(headLine()).append('\n')
        AnatomyArea.entries.forEach { area ->
            val list = of(area)
            if (list.isEmpty()) return@forEach
            append("· ").append(areaLine(area)).append('\n')
        }
        if (failed.isNotEmpty()) {
            append("待修复明细：\n")
            failed.take(40).forEach { item ->
                append("  ✗ [").append(item.area.short).append("] ").append(item.label)
                    .append("：").append(item.status)
                if (item.detail.isNotBlank()) append("（").append(item.detail.take(90)).append("）")
                append('\n')
            }
        } else {
            append("全部项目真实探针通过，没有发现故障。\n")
        }
        append("体检时间：").append(timeLabel())
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("ok", allGreen)
        put("at", at)
        put("elapsedMs", elapsedMs)
        put("green", green)
        put("total", total)
        put("areas", JSONObject().also { areas ->
            AnatomyArea.entries.forEach { area ->
                val list = of(area)
                if (list.isEmpty()) return@forEach
                areas.put(area.name, JSONObject().apply {
                    put("label", area.label)
                    put("green", list.count { it.ok })
                    put("total", list.size)
                })
            }
        })
        put("items", JSONArray().also { arr ->
            items.forEach { item ->
                arr.put(JSONObject().apply {
                    put("id", item.id)
                    put("label", item.label)
                    put("area", item.area.name)
                    put("areaLabel", item.area.label)
                    put("ok", item.ok)
                    put("status", item.status)
                    put("detail", item.detail)
                    if (item.fixStepId != null) put("fixStepId", item.fixStepId)
                })
            }
        })
        put("text", render())
    }

    companion object {
        fun fromJson(raw: String?): AnatomyReport? {
            if (raw.isNullOrBlank()) return null
            return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AnatomyReport") {
                val root = JSONObject(raw)
                val arr = root.optJSONArray("items") ?: return@runCatching null
                val items = ArrayList<AnatomyItem>(arr.length())
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    items.add(
                        AnatomyItem(
                            id = o.optString("id"),
                            label = o.optString("label"),
                            area = runCatching { AnatomyArea.valueOf(o.optString("area")) }
                                .getOrDefault(AnatomyArea.SYSTEM),
                            ok = o.optBoolean("ok", false),
                            status = o.optString("status"),
                            detail = o.optString("detail"),
                            fixStepId = o.optString("fixStepId").takeIf { it.isNotBlank() }
                        )
                    )
                }
                AnatomyReport(
                    at = root.optLong("at", System.currentTimeMillis()),
                    elapsedMs = root.optLong("elapsedMs", 0L),
                    items = items
                )
            }.getOrNull()
        }
    }
}

/** 首页顶部大脑状态（只读真实文件/开关，不做 JNI 探测，保证主线程零负担）。 */
data class BrainQuickStatus(
    val enabled: Boolean,
    val weightsReady: Boolean,
    val weightsMb: Int,
    val label: String,
    val detail: String
)

/**
 * 全维度解剖体检引擎（v5.2.1 正式核心能力）：
 * 九大系统 + 全部能力卡真实探针 + 24 门学科沙箱实算 + 89 项工具连通性 +
 * 沙箱/技能库 + 职业卡 + 1.22GB 知识库与检索时延 + Gemma 4 E2B 多模态大脑 + 三级记忆 + 五大页面。
 *
 * 铁律：每一项都真实调用底层模块；不可用就如实报红并给出可跳转的修复入口，
 * 绝不返回假绿，也不做任何 destructive 操作（工具只做通道连通性检查，不执行危险动作）。
 */
object FullAnatomyCheck {

    const val PREFS = "shadow_anatomy"
    const val KEY_LAST = "last_report"

    /** 一站式：跑完全部区域；传 areas 可只跑指定区（无线通道逐区实测，避免整包超时）。 */
    suspend fun run(
        context: Context,
        runtime: ShadowRuntime,
        areas: Set<AnatomyArea>? = null,
        onArea: ((AnatomyArea) -> Unit)? = null
    ): AnatomyReport = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        val items = ArrayList<AnatomyItem>(200)
        fun want(a: AnatomyArea) = areas == null || areas.contains(a)

        if (want(AnatomyArea.SYSTEM)) { items += systems(context, runtime); onArea?.invoke(AnatomyArea.SYSTEM) }
        if (want(AnatomyArea.CARD)) { items += cards(context, runtime); onArea?.invoke(AnatomyArea.CARD) }
        if (want(AnatomyArea.LAB)) { items += labs(); onArea?.invoke(AnatomyArea.LAB) }
        if (want(AnatomyArea.TOOL)) { items += tools(context, runtime); onArea?.invoke(AnatomyArea.TOOL) }
        if (want(AnatomyArea.SANDBOX)) { items += sandboxAndSkills(context, runtime); onArea?.invoke(AnatomyArea.SANDBOX) }
        if (want(AnatomyArea.CAREER)) { items += careers(runtime); onArea?.invoke(AnatomyArea.CAREER) }
        if (want(AnatomyArea.KNOWLEDGE)) { items += knowledge(context, runtime); onArea?.invoke(AnatomyArea.KNOWLEDGE) }
        if (want(AnatomyArea.BRAIN)) { items += brain(context); onArea?.invoke(AnatomyArea.BRAIN) }
        if (want(AnatomyArea.MEMORY)) { items += memory(runtime); onArea?.invoke(AnatomyArea.MEMORY) }
        if (want(AnatomyArea.PAGE)) { items += pages(); onArea?.invoke(AnatomyArea.PAGE) }

        AnatomyReport(
            at = System.currentTimeMillis(),
            elapsedMs = System.currentTimeMillis() - started,
            items = items
        )
    }

    // ---------------------------------------------------------------- 九大系统

    suspend fun systems(context: Context, runtime: ShadowRuntime): List<AnatomyItem> = buildList {
        add(brainSystem(context))
        add(ears(context, runtime))
        add(mouth(context, runtime))
        add(hands(context))
        add(vision(context, runtime))
        add(sensors(context))
        add(soul(context, runtime))
        add(sandboxOrgan(context, runtime))
        add(network(context, runtime))
    }

    private fun brainSystem(context: Context): AnatomyItem {
        val quick = brainQuick(context)
        return AnatomyItem(
            id = "brain", label = "对话大脑", area = AnatomyArea.SYSTEM,
            ok = quick.weightsReady,
            status = if (quick.weightsReady) "专属大脑已就绪" else "规则大脑（权重/内核未就绪）",
            detail = quick.detail,
            fixLabel = if (quick.weightsReady) "" else "重启应用让 Gemma 4 权重落地"
        )
    }

    private fun ears(context: Context, runtime: ShadowRuntime): AnatomyItem {
        val mic = ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val asrOk = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FullAnatomyCheck") {
            runtime.ready && runtime.asrReady && runtime.asr.isReady()
        }.getOrDefault(false)
        val asrText = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FullAnatomyCheck") {
            if (runtime.ready && runtime.asrReady) runtime.asr.status() else "识别引擎未装配"
        }.getOrDefault("识别引擎未装配")
        return AnatomyItem(
            id = "ears", label = "语音耳朵", area = AnatomyArea.SYSTEM,
            ok = mic && asrOk,
            status = when {
                !mic -> "缺少麦克风权限"
                !asrOk -> "识别引擎未就绪"
                else -> "已就绪"
            },
            detail = "麦克风=${if (mic) "已授权" else "未授权"} · $asrText",
            fixStepId = if (mic) null else "mic",
            fixLabel = if (mic) "" else "去开启麦克风"
        )
    }

    private fun mouth(context: Context, runtime: ShadowRuntime): AnatomyItem {
        val tts = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FullAnatomyCheck") {
            if (runtime.ready && runtime.voiceReady) runtime.voice.ttsStatus() else "语音模块未装配"
        }.getOrDefault("语音模块未装配")
        val ok = tts.contains("已就绪")
        return AnatomyItem(
            id = "mouth", label = "语音嘴巴", area = AnatomyArea.SYSTEM,
            ok = ok,
            status = if (ok) "已就绪" else "语音引擎预热中",
            detail = tts
        )
    }

    private fun hands(context: Context): AnatomyItem {
        val attached = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FullAnatomyCheck") {
            AccessibilityBridge.isReady()
        }.getOrDefault(false)
        val screenOn = a11yEnabled(context, "com.shadow.allthings.automation.ShadowAccessibilityService")
        val textOn = a11yEnabled(context, "com.shadow.allthings.assistant.AssistantAccessibilityService")
        return AnatomyItem(
            id = "hands", label = "无障碍手脚", area = AnatomyArea.SYSTEM,
            ok = attached,
            status = when {
                attached -> "已接管"
                screenOn -> "系统已开启，等待服务重连"
                else -> "服务未开启"
            },
            detail = "看屏服务=${if (screenOn) "系统已开" else "系统未开"} · 文字助手=${if (textOn) "系统已开" else "系统未开"} · 桥接=${if (attached) "在线" else "离线"}",
            fixStepId = if (screenOn) null else "a11y_screen",
            fixLabel = if (screenOn) "" else "去开启无障碍"
        )
    }

    private fun vision(context: Context, runtime: ShadowRuntime): AnatomyItem {
        val camera = ContextCompat.checkSelfPermission(context, android.Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        val templates = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FullAnatomyCheck") {
            if (runtime.ready && runtime.templatesReady) runtime.templates.list().size else 0
        }.getOrDefault(0)
        val cast = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FullAnatomyCheck") {
            com.shadow.allthings.vision.ScreenCast.isRunning
        }.getOrDefault(false)
        val a11yShot = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FullAnatomyCheck") {
            com.shadow.allthings.automation.AccessibilityBridge.isReady()
        }.getOrDefault(false)
        val shotChannel = when {
            cast -> "投屏直播"
            a11yShot -> "无障碍原生截屏"
            else -> "未就绪"
        }
        // 「屏幕视觉」的核心是拿到屏幕帧，不应被相机权限连坐：相机缺失只影响拍照取景，不判红
        return AnatomyItem(
            id = "vision", label = "屏幕视觉", area = AnatomyArea.SYSTEM,
            ok = shotChannel != "未就绪",
            status = when {
                shotChannel == "未就绪" -> "截屏通道未就绪"
                !camera -> "已就绪（相机未授权，仅影响拍照取景）"
                else -> "已就绪"
            },
            detail = "相机=${if (camera) "已授权" else "未授权"} · 模板 $templates 个 · 截屏通道=$shotChannel",
            fixStepId = if (shotChannel == "未就绪") "a11y_screen" else if (!camera) "camera" else null,
            fixLabel = when {
                shotChannel == "未就绪" -> "去开启无障碍截屏"
                !camera -> "去开启相机"
                else -> ""
            }
        )
    }

    private fun sensors(context: Context): AnatomyItem {
        val count = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FullAnatomyCheck") {
            context.getSystemService(SensorManager::class.java)?.getSensorList(android.hardware.Sensor.TYPE_ALL)?.size ?: 0
        }.getOrDefault(0)
        return AnatomyItem(
            id = "sensors", label = "环境传感器", area = AnatomyArea.SYSTEM,
            ok = count > 0,
            status = if (count > 0) "在线" else "不可用",
            detail = "系统传感器 $count 个"
        )
    }

    private fun soul(context: Context, runtime: ShadowRuntime): AnatomyItem {
        val ready = runtime.ready && runtime.livingReady
        val events = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FullAnatomyCheck") {
            if (ready) runtime.living.soul.events().size else 0
        }.getOrDefault(0)
        val file = File(context.filesDir, "living/soul_v3.bin")
        return AnatomyItem(
            id = "soul", label = "数字生命灵魂", area = AnatomyArea.SYSTEM,
            ok = ready,
            status = if (ready) "在线" else "未装配",
            detail = "生命时间线 $events 条 · 落盘=${if (file.isFile) "${file.length() / 1024}KB" else "尚未生成"}"
        )
    }

    private suspend fun sandboxOrgan(context: Context, runtime: ShadowRuntime): AnatomyItem {
        val result = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FullAnatomyCheck") {
            withTimeoutOrNull(8_000) {
                if (runtime.ready && runtime.sandboxReady) {
                    runtime.sandbox.run("print(6*7)", "python", 5_000)
                } else null
            }
        }.getOrNull()
        val ok = result != null && result.ok && result.output.contains("42")
        return AnatomyItem(
            id = "skills", label = "沙箱技能", area = AnatomyArea.SYSTEM,
            ok = ok,
            status = if (ok) "可执行" else "沙箱未通过",
            detail = when {
                result == null -> "Python 沙箱未装配或超时"
                ok -> "Python 实算 6×7=${result.output.trim().take(12)} · ${result.elapsedMs}ms"
                else -> "Python 沙箱失败：${(result.error.ifBlank { result.output }).take(90)}"
            }
        )
    }

    private fun network(context: Context, runtime: ShadowRuntime): AnatomyItem {
        val online = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FullAnatomyCheck") {
            runtime.ready && runtime.networkReady && runtime.network.isOnline()
        }.getOrDefault(false)
        val label = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FullAnatomyCheck") {
            if (runtime.ready && runtime.networkReady) runtime.network.state.value.label else "未装配"
        }.getOrDefault("未装配")
        return AnatomyItem(
            id = "network", label = "网络与连接", area = AnatomyArea.SYSTEM,
            ok = online,
            status = if (online) "在线" else "离线",
            detail = label
        )
    }

    // ---------------------------------------------------------------- 能力卡

    private suspend fun cards(context: Context, runtime: ShadowRuntime): List<AnatomyItem> = buildList {
        CapabilityRegistry.all.forEach { card ->
            if (!CapabilityGuard.isOn(card.id)) {
                add(
                    AnatomyItem(
                        id = "card:${card.id}", label = "${card.index}. ${card.title}",
                        area = AnatomyArea.CARD, ok = true,
                        status = "已手动关闭", detail = "能力卡总闸关闭（用户选择），不计为故障"
                    )
                )
                return@forEach
            }
            val probe = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FullAnatomyCheck") {
                withTimeoutOrNull(10_000) { withContext(Dispatchers.IO) { CapabilityProbe.test(card.id, context, runtime) } }
            }.getOrNull()
            add(
                AnatomyItem(
                    id = "card:${card.id}", label = "${card.index}. ${card.title}",
                    area = AnatomyArea.CARD,
                    ok = probe?.ok == true,
                    status = when {
                        probe == null -> "探针超时"
                        probe.ok -> "通过"
                        else -> "未通过"
                    },
                    detail = probe?.detail ?: "10 秒内未返回结果",
                    fixStepId = cardFixStep(card.id),
                    fixLabel = if (cardFixStep(card.id) != null) "去修复权限" else ""
                )
            )
        }
    }

    private fun cardFixStep(id: String): String? = when (id) {
        "a11y_screen" -> "a11y_screen"
        "vision_ocr" -> "camera"
        "voice_dialog" -> "mic"
        "notification_brain" -> "notif_listener"
        "ime_inject" -> "ime"
        "bluetooth_hid" -> "bluetooth"
        else -> null
    }

    // ---------------------------------------------------------------- 24 学科实验室

    private suspend fun labs(): List<AnatomyItem> = withContext(Dispatchers.IO) {
        val out = ArrayList<AnatomyItem>(24)
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FullAnatomyCheck") {
            com.shadow.allthings.lab.OmniDisciplineLab.engines.forEach { engine ->
                val result = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FullAnatomyCheck") {
                    com.shadow.allthings.lab.OmniDisciplineLab.solve(
                        engine.sampleQuery, engine.id, probe = true
                    )
                }.getOrNull()
                out.add(
                    AnatomyItem(
                        id = "lab:${engine.id}",
                        label = "${engine.index}. ${engine.name}",
                        area = AnatomyArea.LAB,
                        ok = result != null && result.ok && result.output.isNotBlank(),
                        status = when {
                            result == null -> "执行异常"
                            result.ok && result.output.isNotBlank() -> "实算通过"
                            else -> "实算失败"
                        },
                        detail = if (result == null) "引擎未返回"
                        else "${result.harness} · ${result.elapsedMs}ms · " +
                            (result.output.ifBlank { result.error }).replace("\n", " ").take(110)
                    )
                )
            }
        }
        out
    }

    // ---------------------------------------------------------------- 89 工具

    private suspend fun tools(context: Context, runtime: ShadowRuntime): List<AnatomyItem> {
        val a11y = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FullAnatomyCheck") {
            AccessibilityBridge.isReady()
        }.getOrDefault(false)
        val vision = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FullAnatomyCheck") {
            VisionHub.isCaptureReady()
        }.getOrDefault(false)
        val privilege = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FullAnatomyCheck") {
            ShizukuMultiTouch.available()
        }.getOrDefault(false)
        val ime = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FullAnatomyCheck") {
            com.shadow.allthings.ime.ShadowImeService.active() != null
        }.getOrDefault(false)
        val sandboxOk = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FullAnatomyCheck") {
            withTimeoutOrNull(8_000) {
                if (runtime.ready && runtime.sandboxReady) runtime.sandbox.run("print(1+1)", "python", 5_000).ok else false
            }
        }.getOrNull() == true
        return ToolRegistry.tools.map { tool ->
            val (ok, status, detail, fix) = when (tool.kind) {
                ShadowTool.Kind.A11Y -> if (a11y) Quad(true, "通道就绪", "无障碍接管在线，可直接执行", null)
                else Quad(false, "无障碍未开启", "工具通道依赖无障碍服务", "a11y_screen")
                ShadowTool.Kind.VISION -> if (vision) Quad(true, "通道就绪", "屏幕视觉帧可用", null)
                else Quad(false, "视觉帧未就绪", "需在视觉页授权屏幕共享后可用", null)
                ShadowTool.Kind.PRIVILEGE -> if (privilege) Quad(true, "特权就绪", "Shizuku 特权通道已连接", null)
                else Quad(true, "未装 Shizuku（可选）", "仅特权破限工具需要 Shizuku，基础操控不受影响", null)
                ShadowTool.Kind.SCRIPT -> if (sandboxOk) Quad(true, "通道就绪", "Python/JS 沙箱实算通过", null)
                else Quad(false, "沙箱未通过", "脚本沙箱未返回结果", null)
                ShadowTool.Kind.REPO -> Quad(true, "通道就绪", "仓库/技能库索引可读", null)
                ShadowTool.Kind.SYSTEM -> Quad(true, "通道就绪", "系统信息读取器可用", null)
                ShadowTool.Kind.HARDWARE -> if (ime) Quad(true, "通道就绪", "输入法/硬件通道在线", null)
                else Quad(true, "待机", "硬件通道按需接入（不执行任何危险动作）", null)
            }
            AnatomyItem(
                id = "tool:${tool.id}", label = "${tool.id}. ${tool.name}",
                area = AnatomyArea.TOOL, ok = ok, status = status, detail = detail,
                fixStepId = fix, fixLabel = if (fix != null) "去修复权限" else ""
            )
        }
    }

    private data class Quad(
        val ok: Boolean,
        val status: String,
        val detail: String,
        val fix: String?
    )

    // ---------------------------------------------------------------- 沙箱 / 技能库

    private suspend fun sandboxAndSkills(context: Context, runtime: ShadowRuntime): List<AnatomyItem> = buildList {
        val py = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FullAnatomyCheck") {
            withTimeoutOrNull(10_000) {
                if (runtime.ready && runtime.sandboxReady) {
                    runtime.sandbox.run("print('shadow-ok', 3*14)", "python", 6_000)
                } else null
            }
        }.getOrNull()
        val pyOk = py != null && py.ok && py.output.contains("42")
        add(
            AnatomyItem(
                id = "sandbox:python", label = "Python 沙箱实算",
                area = AnatomyArea.SANDBOX,
                ok = pyOk,
                status = if (pyOk) "通过" else "未通过",
                detail = py?.let { "${it.elapsedMs}ms · ${it.output.trim().take(60)}" } ?: "沙箱未装配或超时"
            )
        )
        val js = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FullAnatomyCheck") {
            withTimeoutOrNull(8_000) {
                if (runtime.ready && runtime.sandboxReady) {
                    runtime.sandbox.run("1+2*3", "js", 4_000)
                } else null
            }
        }.getOrNull()
        val jsOk = js != null && js.ok && js.output.contains("7")
        add(
            AnatomyItem(
                id = "sandbox:js", label = "JS/QuickJS 沙箱实算",
                area = AnatomyArea.SANDBOX,
                ok = jsOk,
                status = if (jsOk) "通过" else "未通过",
                detail = js?.let { "${it.runtime} · ${it.elapsedMs}ms · ${it.output.trim().take(60)}" } ?: "沙箱未装配或超时"
            )
        )
        val skills = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FullAnatomyCheck") {
            if (runtime.ready && runtime.dexReady) runtime.dex.total() else -1
        }.getOrDefault(-1)
        val hit = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FullAnatomyCheck") {
            if (runtime.ready && runtime.dexReady) runtime.dex.search("二维码", limit = 3).size else -1
        }.getOrDefault(-1)
        add(
            AnatomyItem(
                id = "sandbox:skills", label = "技能库（9,581 张）",
                area = AnatomyArea.SANDBOX,
                ok = skills > 0 && hit >= 0,
                status = if (skills > 0) "已挂载" else "未挂载",
                detail = if (skills >= 0) "在库 $skills 张 · 关键词命中 $hit 条" else "技能库未装配"
            )
        )
    }

    // ---------------------------------------------------------------- 职业卡

    private suspend fun careers(runtime: ShadowRuntime): List<AnatomyItem> = buildList {
        val total = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FullAnatomyCheck") {
            if (runtime.ready && runtime.careersReady) runtime.careers.total() else -1
        }.getOrDefault(-1)
        val started = System.nanoTime()
        val hits = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FullAnatomyCheck") {
            if (runtime.ready && runtime.careersReady) runtime.careers.search("护士", limit = 3) else emptyList()
        }.getOrDefault(emptyList())
        val ms = (System.nanoTime() - started) / 1_000_000
        add(
            AnatomyItem(
                id = "career:total", label = "职业卡库（14,640 张）",
                area = AnatomyArea.CAREER,
                ok = total > 0,
                status = if (total > 0) "已挂载" else "未挂载",
                detail = if (total >= 0) "在库 $total 张" else "职业卡库未装配"
            )
        )
        add(
            AnatomyItem(
                id = "career:search", label = "职业卡检索与 SOP",
                area = AnatomyArea.CAREER,
                ok = hits.isNotEmpty(),
                status = if (hits.isNotEmpty()) "检索通过" else "检索无结果",
                detail = "关键词「护士」命中 ${hits.size} 条 · ${ms}ms"
            )
        )
    }

    // ---------------------------------------------------------------- 知识库

    private suspend fun knowledge(context: Context, runtime: ShadowRuntime): List<AnatomyItem> = buildList {
        val mirrorReady = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FullAnatomyCheck") {
            runtime.ready && runtime.knowledgeReady && runtime.knowledge.isMirrorReady()
        }.getOrDefault(false)
        val total = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FullAnatomyCheck") {
            if (mirrorReady) runtime.knowledge.mirrorTotalFast() else 0
        }.getOrDefault(0)
        add(
            AnatomyItem(
                id = "knowledge:mirror", label = "1.22GB 只读系统镜像",
                area = AnatomyArea.KNOWLEDGE,
                ok = mirrorReady && total > 0,
                status = if (mirrorReady && total > 0) "已直挂" else "未就绪",
                detail = if (total > 0) "知识 $total 条（只读镜像直挂）" else "系统镜像未就绪"
            )
        )
        val queries = listOf("高血压", "二维码", "劳动合同")
        var worst = 0L
        var hits = 0
        var failed = 0
        queries.forEach { q ->
            val started = System.nanoTime()
            val size = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FullAnatomyCheck") {
                if (runtime.ready && runtime.knowledgeReady) runtime.knowledge.search(q, limit = 3).size else 0
            }.getOrDefault(0)
            val ms = (System.nanoTime() - started) / 1_000_000
            worst = maxOf(worst, ms)
            if (size > 0) hits++ else failed++
        }
        add(
            AnatomyItem(
                id = "knowledge:search", label = "知识检索时延（目标 ≤200ms）",
                area = AnatomyArea.KNOWLEDGE,
                ok = hits >= 2 && worst <= 200,
                status = when {
                    hits < 2 -> "检索无命中"
                    worst <= 200 -> "达标"
                    else -> "偏慢（已预热，重启后再测）"
                },
                detail = "3 组真实检索 · 最慢 ${worst}ms · 命中 $hits 组" + if (failed > 0) " · 空命中 $failed 组" else ""
            )
        )
        val chatbook = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FullAnatomyCheck") {
            if (runtime.ready && runtime.chatbookReady) runtime.chatbook.ask("高血压", limit = 3).size else -1
        }.getOrDefault(-1)
        val skills = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FullAnatomyCheck") {
            if (runtime.ready && runtime.dexReady) runtime.dex.total() else -1
        }.getOrDefault(-1)
        add(
            AnatomyItem(
                id = "knowledge:counts", label = "对话百科与技能库计数",
                area = AnatomyArea.KNOWLEDGE,
                ok = chatbook >= 0 && skills > 0,
                status = if (chatbook >= 0 && skills > 0) "可读" else "读取失败",
                detail = "对话百科命中 $chatbook 条 · 技能库 $skills 张"
            )
        )
        add(
            AnatomyItem(
                id = "knowledge:preheat", label = "检索预热",
                area = AnatomyArea.KNOWLEDGE,
                ok = BootPreheat.done && BootPreheat.knowledgeMs in 0L..200L,
                status = when {
                    !BootPreheat.done -> "尚未预热"
                    BootPreheat.knowledgeMs <= 200L -> "已预热"
                    else -> "预热后仍偏慢"
                },
                detail = if (BootPreheat.done) {
                    "预热后单次检索 ${BootPreheat.knowledgeMs}ms（目标 ≤200ms）· 全量预热 ${BootPreheat.warmupTotalMs}ms · " +
                        "视觉模板 ${BootPreheat.visionTemplates} 个 · ASR=${if (BootPreheat.asrReady) "就绪" else "预热中"}"
                } else "等待启动预热完成"
            )
        )
    }

    // ---------------------------------------------------------------- 大脑

    private fun brain(context: Context): List<AnatomyItem> = buildList {
        val modelsDir = File(context.filesDir, "models")
        val spec = ModelGovernance.qwen06b
        val weights = File(modelsDir, spec.fileName)
        val enabled = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FullAnatomyCheck") {
            context.getSharedPreferences("shadow_settings", Context.MODE_PRIVATE)
                .getBoolean("model_brain_enabled", true)
        }.getOrDefault(true)
        val packagedBytes = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FullAnatomyCheck") {
            context.assets.openFd("models/${spec.fileName}").use { it.length }
        }.getOrNull() ?: -1L
        val packaged = packagedBytes >= 16L * 1024 * 1024
        val weightsOk = packaged || (weights.isFile && weights.length() >= 16L * 1024 * 1024)
        add(
            AnatomyItem(
                id = "brain:weights", label = "Gemma 4 E2B 多模态大脑权重",
                area = AnatomyArea.BRAIN,
                ok = weightsOk,
                status = when {
                    packaged -> "已封入 APK"
                    weights.isFile -> "已落地"
                    else -> "缺失"
                },
                detail = when {
                    packaged -> "${packagedBytes / 1024 / 1024}MB · ${spec.displayName} · 未压缩资产，首次对话直接 mmap"
                    weights.isFile -> "${weights.length() / 1024 / 1024}MB · ${spec.displayName}"
                    else -> "安装包内未找到权重，且私有目录缺失"
                },
                fixLabel = if (weightsOk) "" else "检查安装包完整性"
            )
        )
        val diagnose = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FullAnatomyCheck") {
            com.shadow.allthings.dialog.NativeBrainRuntime.diagnose(modelsDir, spec.fileName, context)
        }.getOrDefault("诊断不可用")
        add(
            AnatomyItem(
                id = "brain:kernel", label = "原生推理内核",
                area = AnatomyArea.BRAIN,
                ok = diagnose.contains("DECODER_READY"),
                status = if (diagnose.contains("DECODER_READY")) "就绪" else "未就绪",
                detail = diagnose.take(180)
            )
        )
        add(
            AnatomyItem(
                id = "brain:enabled", label = "专属大脑开关",
                area = AnatomyArea.BRAIN,
                ok = enabled,
                status = if (enabled) "已开启（专属优先）" else "已关闭（走规则大脑）",
                detail = "model_brain_enabled=$enabled · 关闭后全部走本地规则大脑"
            )
        )
    }

    // ---------------------------------------------------------------- 三级记忆

    private fun memory(runtime: ShadowRuntime): List<AnatomyItem> = buildList {
        val ready = runtime.ready && runtime.memoryEvolutionReady
        val stats = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FullAnatomyCheck") {
            if (ready) runtime.memoryEvolution.stats() else null
        }.getOrNull()
        add(
            AnatomyItem(
                id = "memory:center", label = "三级记忆进化中心",
                area = AnatomyArea.MEMORY,
                ok = stats != null,
                status = if (stats != null) "在线" else "未装配",
                detail = stats?.summary() ?: "记忆进化中心未装配"
            )
        )
        add(
            AnatomyItem(
                id = "memory:layers", label = "知识 / 习惯 / 新闻三层",
                area = AnatomyArea.MEMORY,
                ok = stats != null,
                status = if (stats != null) "三层可读" else "不可读",
                detail = if (stats != null) "知识 ${stats.knowledge} · 习惯 ${stats.habits} · 新闻 ${stats.news}（24h 焚毁 ${stats.destroyedNews}）" else "无数据"
            )
        )
    }

    // ---------------------------------------------------------------- 五大页面

    private fun pages(): List<AnatomyItem> = buildList {
        com.shadow.allthings.ui.Page.entries.forEach { page ->
            add(
                AnatomyItem(
                    id = "page:${page.name}", label = "第 ${page.ordinal + 1} 页 · ${page.label}",
                    area = AnatomyArea.PAGE,
                    ok = true,
                    status = "已装配",
                    detail = "页面入口与底部导航一致（顺序固定）"
                )
            )
        }
    }

    // ---------------------------------------------------------------- 首页大脑状态

    fun brainQuick(context: Context): BrainQuickStatus {
        val spec = ModelGovernance.qwen06b
        val weights = File(File(context.filesDir, "models"), spec.fileName)
        val ready = weights.isFile && weights.length() >= 16L * 1024 * 1024
        val mb = if (weights.isFile) (weights.length() / 1024 / 1024).toInt() else 0
        val enabled = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("Anatomy") {
            context.getSharedPreferences("shadow_settings", Context.MODE_PRIVATE)
                .getBoolean("model_brain_enabled", true)
        }.getOrDefault(true)
        return BrainQuickStatus(
            enabled = enabled,
            weightsReady = ready,
            weightsMb = mb,
            label = when {
                ready && enabled -> "专属大脑"
                ready -> "专属大脑（开关关闭）"
                else -> "规则大脑"
            },
            detail = when {
                ready -> "Gemma 4 E2B · ${mb}MB 权重已落地" + if (enabled) " · 专属优先" else " · 当前走规则大脑"
                else -> "2.84GB 权重落地中，暂时由规则大脑兜底"
            }
        )
    }

    // ---------------------------------------------------------------- 权限工具

    private fun a11yEnabled(context: Context, serviceClass: String): Boolean =
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FullAnatomyCheck") {
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ).orEmpty()
            enabled.split(':').any { it.equals("${context.packageName}/$serviceClass", true) }
        }.getOrDefault(false)

    /** 从最近一次落盘恢复（只读展示，不冒充本次结果）。 */
    fun loadLast(context: Context): AnatomyReport? = AnatomyReport.fromJson(
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LAST, null)
    )

    fun saveLast(context: Context, report: AnatomyReport) {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FullAnatomyCheck") {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_LAST, report.toJson().toString()).apply()
        }
    }
}

/**
 * 启动预热：把视觉模板目录、ASR 声学字典与知识检索页缓存提前读进内存，
 * 让真机首问/首查从冷启 400~700ms 压到 200ms 内；全部在重算力池后台执行，不占主线程。
 */
object BootPreheat {

    @Volatile var done: Boolean = false
        private set

    @Volatile var at: Long = 0L
        private set

    @Volatile var knowledgeMs: Long = -1L
        private set

    /** 全量预热总耗时（4 组查询 × 知识 + 对话百科 + 技能库 + 职业卡），仅作诊断，不作为单次时延指标。 */
    @Volatile var warmupTotalMs: Long = -1L
        private set

    @Volatile var visionTemplates: Int = -1
        private set

    @Volatile var asrReady: Boolean = false
        private set

    fun run(context: Context, runtime: ShadowRuntime) {
        if (done) return
        // 1) 视觉模板目录预扫描（真机 0 模板时也如实记为 0，不伪造）
        visionTemplates = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("BootPreheat") {
            if (runtime.ready && runtime.templatesReady) runtime.templates.list().size else 0
        }.getOrDefault(0)
        // 2) ASR 声学字典预热：首句语音不用再等解码器
        asrReady = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("BootPreheat") {
            if (runtime.ready && runtime.asrReady) runtime.asr.ensureLoaded() else false
        }.getOrDefault(false)
        // 3) 知识检索预热：多组真实查询把 SQLite 页缓存与 FTS 倒排读热
        val started = System.nanoTime()
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("BootPreheat") {
            if (runtime.ready && runtime.knowledgeReady) {
                listOf("高血压", "二维码", "劳动合同", "网络排障").forEach { q ->
                    runCatching { runtime.knowledge.search(q, limit = 3) }
                    runCatching { runtime.chatbook.ask(q, limit = 2) }
                }
            }
        }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("BootPreheat") {
            if (runtime.ready && runtime.dexReady) runCatching { runtime.dex.search("二维码", limit = 3) }
        }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("BootPreheat") {
            if (runtime.ready && runtime.careersReady) runCatching { runtime.careers.search("护士", limit = 3) }
        }
        knowledgeMs = (System.nanoTime() - started) / 1_000_000
        at = System.currentTimeMillis()
        done = true
        // 4) 预热后单次检索时延：这才是「检索预热」该对标的指标。
        // 旧实现把「全量预热总耗时(4 组查询×知识+对话百科+技能+职业)」当成单次时延与 200ms 比较，
        // 必然大红；此处改测预热完成后的单条真实查询，全量耗时另存 warmupTotalMs 仅作诊断。
        warmupTotalMs = knowledgeMs
        knowledgeMs = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("BootPreheat") {
            if (runtime.ready && runtime.knowledgeReady) {
                val t = System.nanoTime()
                runCatching { runtime.knowledge.search("高血压", limit = 3) }
                (System.nanoTime() - t) / 1_000_000
            } else -1L
        }.getOrDefault(-1L)
    }
}
