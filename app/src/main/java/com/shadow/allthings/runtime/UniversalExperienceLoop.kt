package com.shadow.allthings.runtime

import android.content.Context
import com.shadow.allthings.vision.VisionFrame
import com.shadow.allthings.vision.VisionHub
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 通用「看屏理解 → 大脑实时决策 → 现学现记」闭环。
 *
 * 通吃任意游戏与任意现实 App：不写死游戏名、包名、固定像素坐标或脚本步骤。
 * 屏幕文字由通用 OCR 识字，图标/按钮由通用特征检测给出语义锚点（归一化 [0,1] 位置，
 * 只作为定位参考而非固定坐标），交给本地 Gemma 3 1B 实时决策，
 * 交互结果写成经验条目进海马体长期记忆（FTS5 / sqlite-vec 混合召回），越用越熟。
 */
object UniversalExperienceLoop {

    /** 单次端侧推理硬超时：首 token 预算的约 30 倍，超时即 abort 并回落，不允许无限等待。 */
    const val INFER_TIMEOUT_MS = 12_000L

    enum class Sensitive { Captcha, Face, Payment }

    data class Anchor(val label: String, val nx: Float, val ny: Float)

    data class Understanding(
        val texts: List<String>,
        val iconLabels: List<String>,
        val anchors: List<Anchor>,
        val chatMessages: List<String>,
        val inputBox: Anchor?,
        val sensitive: Set<Sensitive>,
    )

    sealed class Decision {
        data class Tap(val label: String, val nx: Float, val ny: Float) : Decision()
        data class Reply(val text: String) : Decision()
        data class Type(val text: String) : Decision()
        object Wait : Decision()
        data class Pause(val reason: String) : Decision()
        /** 模型只能「声明完成」并附证据；是否真的完成由独立 [GoalChecker] 按屏幕证据验收。 */
        data class Done(val summary: String) : Decision()
    }

    private val captchaWords = listOf("验证码", "图形验证", "滑块验证", "captcha", "人机验证")
    private val faceWords = listOf("人脸识别", "人脸核验", "刷脸", "实名认证", "face id")
    private val payWords = listOf("支付", "付款", "充值", "购买确认", "扣款", "输入密码", "银行卡")
    private val inputWords = listOf("输入框", "输入", "发送", "回复")
    private val chatWords = listOf("公屏", "私聊", "[", "：", "说", "消息")

    /** OCR 帧 → 通用理解：像素坐标一律换算成归一化锚点，语义标签保留给人脑决策。 */
    fun fromFrame(frame: VisionFrame): Understanding {
        val w = frame.width.coerceAtLeast(1)
        val h = frame.height.coerceAtLeast(1)
        val anchors = frame.blocks.filter { it.text.isNotBlank() }.map {
            Anchor(
                label = it.text.trim().take(40),
                nx = (it.centerX.toFloat() / w).coerceIn(0f, 1f),
                ny = (it.centerY.toFloat() / h).coerceIn(0f, 1f),
            )
        }
        val texts = anchors.map { it.label }
        val inputBox = anchors.firstOrNull { a -> inputWords.any { a.label.contains(it) } }
        val chatMessages = texts.filter { t ->
            chatWords.any { t.contains(it) } && t.length >= 4 && !inputWords.any { t == it }
        }.take(12)
        return Understanding(
            texts = texts,
            iconLabels = anchors.filter { it.label.length <= 6 }.map { it.label },
            anchors = anchors,
            chatMessages = chatMessages,
            inputBox = inputBox,
            sensitive = detectSensitive(texts.joinToString("\n")),
        )
    }

    /** 三大底线之外全开放：仅图形验证码、人脸核验、真实支付/充值时暂停提醒用户。 */
    fun detectSensitive(text: String): Set<Sensitive> {
        val t = text.lowercase()
        val out = LinkedHashSet<Sensitive>()
        if (captchaWords.any { t.contains(it.lowercase()) }) out.add(Sensitive.Captcha)
        if (faceWords.any { t.contains(it.lowercase()) }) out.add(Sensitive.Face)
        if (payWords.any { t.contains(it.lowercase()) }) out.add(Sensitive.Payment)
        return out
    }

    fun shouldPause(u: Understanding): Sensitive? = u.sensitive.firstOrNull()

    /** 构造给本地 1B 的短提示：界面文字 + 语义锚点 + 目标 + 长期记忆提示，要求单行 JSON 决策。 */
    fun buildPrompt(u: Understanding, goal: String, memoryHints: List<String> = emptyList()): String {
        val screen = u.texts.take(40).joinToString(" | ")
        val anchors = u.anchors.take(24).joinToString(" | ") { "${it.label}@${"%.2f".format(it.nx)},${"%.2f".format(it.ny)}" }
        val chat = u.chatMessages.take(6).joinToString(" / ")
        val memory = memoryHints.take(4).joinToString(" / ")
        return buildString {
            append("你在手机上看屏操作，像真人一样根据文字与按钮形态摸索，不使用任何固定坐标脚本。\n")
            append("当前目标：").append(goal.take(80)).append('\n')
            append("屏幕文字：").append(screen.take(700)).append('\n')
            append("可点锚点（标签@归一化位置）：").append(anchors.take(700)).append('\n')
            if (chat.isNotBlank()) append("聊天消息：").append(chat.take(300)).append('\n')
            if (memory.isNotBlank()) append("以往经验：").append(memory.take(240)).append('\n')
            append("只输出一行 JSON：{\"action\":\"tap|reply|type|wait|done\",\"label\":\"要点或输入的锚点标签\",\"text\":\"要说或要输入的话\"}。")
            append("回复聊天用真人口吻、简短自然；遇到不懂的界面先 tap 最可能的锚点试一次。")
            append("确认目标已经达成时输出 {\"action\":\"done\",\"text\":\"可核对的完成证据\"}，不要凭空宣布完成。")
        }
    }

    private val field = Regex("\"(action|label|text|say)\"\\s*:\\s*\"([^\"]*)\"")

    /** 容错解析本地模型输出：兼容 say/plan 协议与简洁 action 协议，绝不因毛刺输出崩溃。 */
    fun parseDecision(raw: String): Decision {
        val kv = HashMap<String, String>()
        field.findAll(raw).forEach { kv[it.groupValues[1]] = it.groupValues[2] }
        val action = (kv["action"] ?: "").lowercase()
        val text = kv["text"] ?: kv["say"] ?: ""
        val label = kv["label"] ?: ""
        return when {
            action == "tap" || (action.isEmpty() && label.isNotBlank()) ->
                Decision.Tap(label, 0f, 0f)
            action == "reply" || (action.isEmpty() && text.isNotBlank() && label.isBlank()) ->
                Decision.Reply(text.take(120))
            action == "type" -> Decision.Type(text.take(120))
            action == "done" || action == "finish" || action == "complete" -> Decision.Done(text.take(120))
            else -> Decision.Wait
        }
    }

    /** 把一次交互写成可检索的经验条目，供 FTS5 / sqlite-vec 长期记忆召回。 */
    fun learn(u: Understanding, goal: String, decision: Decision, outcome: String): String {
        val act = when (decision) {
            is Decision.Tap -> "点击锚点「${decision.label}」"
            is Decision.Reply -> "回复「${decision.text.take(40)}」"
            is Decision.Type -> "输入「${decision.text.take(40)}」"
            is Decision.Wait -> "等待观察"
            is Decision.Pause -> "暂停并提醒用户：${decision.reason}"
            is Decision.Done -> "声明完成：${decision.summary.take(40)}（待独立验收）"
        }
        val scene = u.texts.take(8).joinToString("/").take(120)
        return "场景[$scene] 目标[${goal.take(40)}] 界面锚点[${u.anchors.size}] 动作[$act] 结果[${outcome.take(60)}]"
    }

    /**
     * Android 接入：通用看屏识字 → 请求大脑轻量常驻档 → 实时决策 → 现学现记。
     * 具体点击/输入由上层无障碍与类人手势执行器按语义锚点执行，本闭环不写死坐标。
     */
    suspend fun runOnce(context: Context, goal: String, memoryHints: List<String> = emptyList()): Decision {
        val frame = VisionHub.readScreen() ?: return Decision.Wait
        val u = fromFrame(frame)
        val sensitive = shouldPause(u)
        if (sensitive != null) return Decision.Pause("遇到${sensitive.name}，按安全底线暂停并提醒用户")
        ModelMemoryGovernor.requestBrain()
        val prompt = buildPrompt(u, goal, memoryHints)
        // 对标 Mika stepGate / ARTEMIS 超时重试：1B 原生推理是有界重活，绝不在调用线程上裸跑。
        // 下沉到 HeavyWork 有界池 + 超时后触发原生 abort，避免模型卡住把整个自动化闭环拖死。
        val raw = withContext(com.shadow.allthings.core.HeavyWork.dispatcher) {
            withTimeoutOrNull(INFER_TIMEOUT_MS) {
                com.shadow.allthings.dialog.NativeBrainKernel.generate(
                    prompt, ModelMemoryGovernor.currentBudget()
                )
            } ?: run {
                com.shadow.allthings.dialog.NativeBrainKernel.abort()
                "ERR|INFER_TIMEOUT"
            }
        }
        val decision = parseDecision(raw)
        com.shadow.allthings.care.CareMemory.remember(
            context,
            "experience",
            learn(u, goal, decision, if (raw.startsWith("ERR|")) "大脑未就绪" else "已执行待观察"),
        )
        return decision
    }
}
