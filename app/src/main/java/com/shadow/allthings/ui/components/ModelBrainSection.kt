package com.shadow.allthings.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shadow.allthings.automation.MobileCommandTranspiler
import com.shadow.allthings.automation.TranspiledHttpRunner
import com.shadow.allthings.core.ShadowRuntime
import com.shadow.allthings.ui.LocalShadowRuntime
import com.shadow.allthings.core.CapabilityTruthRegistry
import com.shadow.allthings.dialog.ModelBrain
import com.shadow.allthings.dialog.NativeBrainRuntime
import com.shadow.allthings.model.ChatRequest
import com.shadow.allthings.model.ModelGovernance
import com.shadow.allthings.model.ModelInstaller
import com.shadow.allthings.model.ModelProtocol
import com.shadow.allthings.model.OpenAiCompatibleRuntime
import com.shadow.allthings.ui.theme.ShadowAmber
import com.shadow.allthings.ui.theme.ShadowCyan
import com.shadow.allthings.ui.theme.ShadowGreen
import com.shadow.allthings.ui.theme.ShadowMuted
import com.shadow.allthings.ui.theme.ShadowRed
import com.shadow.allthings.ui.theme.ShadowSurfaceHigh
import com.shadow.allthings.ui.theme.ShadowViolet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 大小脑控制台：慢思考 0.6B 与快反射视觉引擎的白名单开关、外置权重下载与自检。
 *
 * 诚实口径：
 * · 权重永远不随 APK 分发，必须由用户填官方地址 + 64 位 SHA-256 后按需下载；
 * · 缺地址或缺哈希一律拒绝下载（fail-closed），界面如实显示拒绝原因；
 * · 未下载权重 / 未配置推理端 / 自检失败时，回答自动回落本地规则大脑，不假装模型在线。
 */
@Composable
fun ModelBrainSection() {
    val rt = LocalShadowRuntime.current
    if (!rt.ready) {
        SectionCard("大小脑 · 端侧模型", "启动尚未完成，稍后再打开本面板。")
        return
    }
    val scope = rememberCoroutineScope()
    val settings = rt.settings
    val spec = ModelGovernance.qwen06b
    var enabled by remember { mutableStateOf(settings.modelBrainEnabled) }
    var endpoint by remember { mutableStateOf(settings.modelBaseUrl) }
    var modelName by remember { mutableStateOf(settings.modelName) }
    var downloadUrl by remember { mutableStateOf(settings.modelDownloadUrl) }
    var pinned by remember { mutableStateOf(settings.modelPinnedSha256) }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("待检测") }
    var weights by remember { mutableStateOf(rt.modelInstaller.state(spec)) }

    SectionCard("大小脑 · 端侧模型（外置按需下载）", null) {
        Text(
            "慢思考：${spec.displayName} · 常驻约 ${spec.residentMb}MB · 权重不进 APK\n" +
                "快反射：${ModelGovernance.visionYoloNano.displayName} · 常驻约 ${ModelGovernance.visionYoloNano.residentMb}MB",
            color = ShadowMuted, fontSize = 9.5.sp, lineHeight = 14.sp
        )
        Spacer(Modifier.height(6.dp))
        Text(
            "状态：${if (enabled) "大脑已启用" else "大脑未启用（全部走规则大脑）"}｜" +
                "权重：${when (weights) {
                    ModelInstaller.State.READY -> "已下载"
                    ModelInstaller.State.PARTIAL -> "下载中断（半成品未落地）"
                    ModelInstaller.State.NOT_INSTALLED -> "未下载"
                }}｜最近路由：${(rt.brain as? ModelBrain)?.lastRoute() ?: "本地规则"}",
            color = ShadowGreen, fontSize = 9.5.sp, lineHeight = 14.sp
        )
        Spacer(Modifier.height(8.dp))
        Field("推理端地址（本机 llama.cpp / MNN / ollama 或自建网关）", endpoint) { endpoint = it }
        Field("模型名（推理端注册名）", modelName) { modelName = it }
        Field("官方发布页下载地址（留空则拒绝下载）", downloadUrl) { downloadUrl = it }
        Field("官方 SHA-256（64 位，留空则拒绝下载）", pinned) { pinned = it }
        if (progress.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(progress, color = ShadowViolet, fontSize = 9.5.sp)
        }
        Spacer(Modifier.height(6.dp))
        Text(status, color = if (status.startsWith("失败") || status.startsWith("拒绝")) ShadowRed else ShadowCyan, fontSize = 9.5.sp, lineHeight = 14.sp)
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            PanelBtn(if (enabled) "保存" else "保存并启用", ShadowGreen) {
                settings.modelBaseUrl = endpoint
                settings.modelName = modelName
                settings.modelDownloadUrl = downloadUrl
                settings.modelPinnedSha256 = pinned
                settings.modelBrainEnabled = true
                enabled = true
                status = "已保存并启用：推理端不可用时自动回落规则大脑（不会假装在线）"
            }
            PanelBtn("关闭大脑", ShadowMuted) {
                settings.modelBrainEnabled = false
                enabled = false
                status = "已关闭：全部回答由本地规则大脑生成"
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            PanelBtn(if (busy) "处理中…" else "下载权重并校验", ShadowCyan) {
                if (busy) return@PanelBtn
                busy = true
                status = "下载中：先校验地址与 SHA-256，再逐字节校验落地"
                scope.launch {
                    val outcome = withContext(Dispatchers.IO) {
                        rt.modelInstaller.download(spec, downloadUrl.trim(), pinned.trim()) { done, total ->
                            progress = if (total > 0) "已下载 ${done / 1024 / 1024}MB / ${total / 1024 / 1024}MB"
                            else "已下载 ${done / 1024 / 1024}MB"
                        }
                    }
                    weights = rt.modelInstaller.state(spec)
                    status = if (outcome.ok) "下载完成：SHA-256 校验通过，已落地 ${outcome.bytes / 1024 / 1024}MB"
                    else "失败（${outcome.code}）：${outcome.detail}"
                    busy = false
                }
            }
            PanelBtn("卸载权重", ShadowMuted) {
                if (busy) return@PanelBtn
                val removed = rt.modelInstaller.delete(spec)
                weights = rt.modelInstaller.state(spec)
                status = if (removed) "已删除本地权重（磁盘占用释放）" else "本地没有可删除的权重"
            }
        }
        Spacer(Modifier.height(6.dp))
        PanelBtn(if (busy) "自检中…" else "自检（发一次结构化请求）", ShadowViolet) {
            if (busy) return@PanelBtn
            busy = true
            status = "自检中…"
            scope.launch {
                status = withContext(Dispatchers.IO) {
                    val decision = ModelGovernance.authorizeInfer(endpoint.trim(), enabled)
                    if (!decision.allowed) {
                        "拒绝（${decision.code}）：${decision.reason}"
                    } else {
                        runCatching {
                            val runtime = OpenAiCompatibleRuntime(
                                baseUrl = endpoint.trim(),
                                apiKey = settings.modelApiKey,
                                model = modelName.trim().ifBlank { "qwen0.6b" },
                                timeoutMs = settings.modelTimeoutMs
                            )
                            val raw = runtime.complete(
                                ChatRequest(
                                    system = ModelProtocol.systemPrompt(""),
                                    user = "只输出一个 JSON：{\"say\":\"pong\",\"plan\":[],\"citations\":[]}",
                                    maxTokens = 64
                                )
                            )
                            val parsed = ModelProtocol.parse(raw)
                            if (parsed.ok) "通过：推理端返回合规结构化 JSON，plan 动作 ${parsed.steps.size} 条"
                            else "失败：模型输出不符合协议（${parsed.error}），线上会自动回落规则大脑"
                        }.getOrElse { "失败：${it.javaClass.simpleName} ${it.message.orEmpty()}" }
                    }
                }
                busy = false
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "说明：模型只做语言组织与规划候选，所有手机操作仍经动作链的真实屏幕指纹校验；" +
                "未通过校验的动作一律记失败，不会被说成成功。",
            color = ShadowMuted, fontSize = 9.sp, lineHeight = 13.sp
        )
    }
    LocalGgufSection()
    CapabilityTruthSection()
}

/** 本机 .gguf 扫描与一键装配（借鉴 Operit LlamaProvider 的本地模型发现与头文件校验）。 */
@Composable
private fun LocalGgufSection() {
    val rt = LocalShadowRuntime.current
    if (!rt.ready) return
    val scope = rememberCoroutineScope()
    var models by remember { mutableStateOf(emptyList<com.shadow.allthings.model.LocalGgufModel>()) }
    var note by remember { mutableStateOf("扫描手机 Download / 私有目录里的 .gguf 多模态权重（8GB 预算分级）") }
    var busy by remember { mutableStateOf(false) }
    SectionCard("本机 .gguf 一键装配", null) {
        Text(note, color = ShadowCyan, fontSize = 9.5.sp, lineHeight = 14.sp)
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            PanelBtn(if (busy) "处理中…" else "扫描本机 .gguf", ShadowGreen) {
                if (busy) return@PanelBtn
                busy = true
                scope.launch {
                    note = withContext(Dispatchers.IO) {
                        val found = com.shadow.allthings.model.LocalGgufLoader.scan(rt.appContext)
                        models = found
                        if (found.isEmpty()) "未发现 .gguf 文件（可把权重放进 Download 目录后重扫）"
                        else "发现 ${found.size} 个 .gguf：\n" + found.take(6).joinToString("\n") { "· ${it.summary}" }
                    }
                    busy = false
                }
            }
            if (models.isNotEmpty()) {
                PanelBtn("装配推荐主脑", ShadowViolet) {
                    if (busy) return@PanelBtn
                    val pair = com.shadow.allthings.model.LocalGgufScanner.selectPair(models)
                    val lm = pair.first ?: return@PanelBtn
                    busy = true
                    scope.launch {
                        note = withContext(Dispatchers.IO) {
                            com.shadow.allthings.model.LocalGgufLoader.install(
                                rt.appContext, lm, pair.second
                            ) { progress -> note = progress }.fold(
                                onSuccess = { loaded ->
                                    rt.setLocalGgufOverride(
                                        com.shadow.allthings.model.LocalGgufLoader.runtimeOf(loaded)
                                    )
                                    loaded.summary
                                },
                                onFailure = { "装配失败：${it.message}" }
                            )
                        }
                        busy = false
                    }
                }
            }
        }
    }
}

/**
 * 能力真实性 · 技能转译实跑 面板。
 *
 * 四同步铁律要求：徽章必须直读 [CapabilityTruthRegistry]，结果必须落盘、切页重启后仍可见；
 * 因此这里不写死任何“已完成”，每次自检都重新跑注册表比对 + 真实 SkillDex 转译分类 + 原生内核探针。
 */
@Composable
private fun CapabilityTruthSection() {
    val rt = LocalShadowRuntime.current
    if (!rt.ready) {
        SectionCard("能力真实性 · 技能转译", "启动尚未完成，稍后再打开本面板。")
        return
    }
    val scope = rememberCoroutineScope()
    val prefs = remember {
        rt.appContext.getSharedPreferences("omni_truth_ui", android.content.Context.MODE_PRIVATE)
    }
    var result by remember { mutableStateOf(prefs.getString("last_result", "尚未自检").orEmpty()) }
    var at by remember { mutableStateOf(prefs.getLong("last_at", 0L)) }
    var busy by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf(prefs.getString("last_query", "化学 摩尔质量") ?: "化学 摩尔质量") }
    var runText by remember { mutableStateOf(prefs.getString("last_run", "尚未执行转译技能卡") ?: "尚未执行转译技能卡") }

    SectionCard("能力真实性 · 技能转译实跑（35 卡五态徽章）", null) {
        Text(
            "徽章口径：闭环 / 需授权 / 转译实跑 / 资料 / 硬件依赖；" +
                "未登记的能力一律显示「未登记」，不冒充闭环。",
            color = ShadowMuted, fontSize = 9.5.sp, lineHeight = 14.sp
        )
        Spacer(Modifier.height(6.dp))
        Text(result, color = ShadowCyan, fontSize = 9.5.sp, lineHeight = 14.sp)
        if (at > 0L) {
            Spacer(Modifier.height(4.dp))
            Text(
                "上次自检：" + java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.CHINA).format(java.util.Date(at)),
                color = ShadowMuted, fontSize = 9.sp
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            PanelBtn(if (busy) "自检中…" else "自检：35 卡真实性 + 技能转译", ShadowGreen) {
                if (busy) return@PanelBtn
                busy = true
                scope.launch {
                    val text = withContext(Dispatchers.IO) { runTruthAudit(rt) }
                    val now = System.currentTimeMillis()
                    prefs.edit().putString("last_result", text).putLong("last_at", now).apply()
                    result = text
                    at = now
                    busy = false
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            CapabilityTruthRegistry.renderAll().take(5).joinToString("\n"),
            color = ShadowMuted, fontSize = 8.5.sp, lineHeight = 12.sp
        )
        Spacer(Modifier.height(8.dp))
        Field("技能检索词（用于挑一张可转译卡真实执行）", query) { query = it }
        Spacer(Modifier.height(4.dp))
        Text(runText, color = ShadowAmber, fontSize = 9.sp, lineHeight = 13.sp)
        Spacer(Modifier.height(6.dp))
        PanelBtn(if (busy) "执行中…" else "转译并真实执行（沙箱 / Python / JS / 只读接口）", ShadowCyan) {
            if (busy) return@PanelBtn
            busy = true
            runText = "正在检索技能卡并执行…"
            scope.launch {
                val (name, outcome) = withContext(Dispatchers.IO) {
                    val items = runCatching {
                        rt.dex.search(query.trim(), null, 30).map { it.name to it.body }
                    }.getOrDefault(emptyList())
                    val sandbox = com.shadow.allthings.automation.VirtualLinuxSandbox.forAppFiles(
                        rt.appContext.filesDir
                    )
                    com.shadow.allthings.automation.SkillRunEngine.runFirst(rt.appContext, items, sandbox)
                }
                val text = "「$name」" + outcome.render()
                prefs.edit().putString("last_query", query).putString("last_run", text).apply()
                runText = text
                busy = false
            }
        }
    }
}

/** 真实自检：注册表比对 + SkillDex 抽样转译 + 原生内核探针，三段都给出真实结论。 */
private fun runTruthAudit(rt: ShadowRuntime): String {
    val audit = CapabilityTruthRegistry.audit()
    val cards = runCatching { rt.dex.search("", null, 120) }.getOrDefault(emptyList())
    val stats = MobileCommandTranspiler.classify(cards.map { it.name to it.body })
    val kernel = NativeBrainRuntime.diagnose(
        java.io.File(rt.appContext.filesDir, "models"),
        ModelGovernance.qwen06b.fileName,
        rt.appContext
    )
    return buildString {
        append(CapabilityTruthRegistry.summary())
        append("｜登记差异：").append(if (audit.isEmpty()) "0（35 张全登记）" else audit.joinToString("、"))
        append("\n").append(stats.summary())
        append("\n原生推理：").append(kernel)
    }
}

@Composable
private fun SectionCard(title: String, body: String?, content: (@Composable () -> Unit)? = null) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            .clip(RoundedCornerShape(0.dp))
            .background(ShadowSurfaceHigh.copy(alpha = 0.65f))
            .border(1.dp, ShadowCyan.copy(alpha = 0.25f), RoundedCornerShape(0.dp))
            .padding(10.dp)
    ) {
        Text(title, color = ShadowCyan, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
        if (body != null) {
            Spacer(Modifier.height(3.dp))
            Text(body, color = ShadowMuted, fontSize = 9.5.sp, lineHeight = 14.sp)
        }
        if (content != null) {
            Spacer(Modifier.height(4.dp))
            content()
        }
    }
}

@Composable
private fun Field(label: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        label = { Text(label, fontSize = 9.sp) },
        singleLine = true,
        shape = RoundedCornerShape(0.dp),
        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 10.5.sp, color = Color(0xFF1E2126))
    )
}

@Composable
private fun PanelBtn(label: String, color: Color, onClick: () -> Unit) {
    Text(
        label,
        color = color,
        fontSize = 10.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .clip(RoundedCornerShape(0.dp))
            .background(color.copy(alpha = 0.14f))
            .border(1.dp, color.copy(alpha = 0.45f), RoundedCornerShape(0.dp))
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 6.dp)
    )
}
