package com.shadow.allthings.ime

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.shadow.allthings.automation.ActionCodec
import com.shadow.allthings.core.runtimeFrom
import com.shadow.allthings.core.HeavyWork
import com.shadow.allthings.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 暗影快捷指令输入法。
 *
 * 定位：不是替代系统键盘，而是在任意界面提供一个"一句话直达技能"的窄条。
 * - 打字 → 命中技能卡就直接执行（跳过大模型与主界面）；未命中则把文字送到主界面继续处理
 * - 剪贴板哨兵：开启后监听主剪贴板变化，把内容一键变成可执行指令
 *
 * 刻意做得很窄：IME 里不跑重型 UI，避免和前台 App 抢渲染。
 */
class ShadowImeService : InputMethodService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** 输入法进程独立于界面：首次使用时从 Hilt 入口取注入运行时。 */
    private val runtime by lazy { runtimeFrom(this) }
    private lateinit var input: EditText
    private lateinit var status: TextView
    private lateinit var clipButton: Button

    private var clipListener: ClipboardManager.OnPrimaryClipChangedListener? = null
    private var lastClip: String = ""

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    /** 真实 IME 底层直灌：向当前焦点输入连接 commitText。 */
    fun injectText(text: String): Boolean {
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("ime_inject")) return false
        val ic = currentInputConnection ?: return false
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowImeService") {
            ic.commitText(text, 1)
            ic.finishComposingText()
            true
        }.getOrDefault(false)
    }

    fun hasActiveConnection(): Boolean = currentInputConnection != null

    companion object {
        @Volatile
        private var instance: ShadowImeService? = null

        fun active(): ShadowImeService? = instance

        fun canInject(): Boolean = instance?.hasActiveConnection() == true

        fun injectActive(text: String): Boolean = instance?.injectText(text) == true
    }

    override fun onCreateInputView(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0A0A0A"))
            setPadding(dp(10), dp(8), dp(10), dp(10))
        }

        status = TextView(this).apply {
            text = "影子输入法 · 说一句话就直接办"
            setTextColor(Color.parseColor("#8A8A8A"))
            textSize = 10.5f
            setPadding(0, 0, 0, dp(6))
        }
        root.addView(status)

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        input = EditText(this).apply {
            hint = "例如：打开微信 / 查知识库：闪退 / 统计词频"
            setHintTextColor(Color.parseColor("#5A5A5A"))
            setTextColor(Color.parseColor("#F2F2F2"))
            textSize = 13f
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEND
            setSingleLine(true)
            setBackgroundColor(Color.parseColor("#121212"))
            setPadding(dp(10), dp(7), dp(10), dp(7))
        }
        row.addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val run = Button(this).apply {
            text = "执行"
            setTextColor(Color.parseColor("#111111"))
            textSize = 12.5f
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(Color.parseColor("#D9B25F"))
            }
            setOnClickListener { submit(input.text.toString()) }
        }
        row.addView(run, LinearLayout.LayoutParams(dp(58), ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(row)

        val tools = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        clipButton = pill("剪贴板：关") { }
        tools.addView(clipButton)
        tools.addView(pill("切换键盘") {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowImeService") { switchToNextInputMethodCompat() }
        })
        tools.addView(pill("打开主界面") {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowImeService") {
                startActivity(
                    Intent(this, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        putExtra(MainActivity.EXTRA_PREFILL, input.text.toString())
                    }
                )
            }
        })
        root.addView(tools)

        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                submit(input.text.toString())
                true
            } else false
        }
        refreshClipState()
        return root
    }

    private fun pill(label: String, onClick: () -> Unit): Button = Button(this).apply {
        text = label
        textSize = 10.5f
        setTextColor(Color.parseColor("#7FD4E8"))
        background = GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
            setStroke(dp(1), Color.parseColor("#1E1E1E"))
            setColor(Color.parseColor("#0A0A0A"))
        }
        val p = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34))
        p.rightMargin = dp(6)
        layoutParams = p
        setOnClickListener { onClick() }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        refreshClipState()
    }

    // ------------------------------------------------------ 剪贴板哨兵

    private val clipEnabled: Boolean
        get() = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowImeService") { runtime.settings.imeClipboardWatch }.getOrDefault(false)

    private fun refreshClipState() {
        clipButton.text = if (clipEnabled) "剪贴板：开" else "剪贴板：关"
        clipButton.setOnClickListener {
            val next = !clipEnabled
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowImeService") { runtime.settings.imeClipboardWatch = next }
            refreshClipState()
            Toast.makeText(this, if (next) "剪贴板哨兵已开：复制即触发" else "剪贴板哨兵已关",
                Toast.LENGTH_SHORT).show()
        }
        updateClipListener()
    }

    private fun updateClipListener() {
        val manager = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        clipListener?.let { manager.removePrimaryClipChangedListener(it) }
        clipListener = null
        if (!clipEnabled) return
        val listener = ClipboardManager.OnPrimaryClipChangedListener {
            val text = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowImeService") {
                manager.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
            }.getOrNull().orEmpty().trim()
            if (text.isNotBlank() && text != lastClip) {
                lastClip = text
                // 2.0.4 P2：剪贴板自动填充前先经 Redactor 脱敏，绝不把身份证/银行卡/密钥直灌输入框
                val safe = com.shadow.allthings.core.Redactor.redact(text)
                input.setText(safe)
                input.setSelection(safe.length)
                status.text = "已捕获剪贴板：${safe.take(24)}（点执行）"
            }
        }
        manager.addPrimaryClipChangedListener(listener)
        clipListener = listener
    }

    override fun onDestroy() {
        val manager = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipListener?.let { manager?.removePrimaryClipChangedListener(it) }
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun switchToNextInputMethodCompat() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE)
            as? android.view.inputmethod.InputMethodManager ?: return
        imm.showInputMethodPicker()
    }

    // ------------------------------------------------------ 指令执行

    private fun submit(raw: String) {
        val text = raw.trim()
        if (text.isBlank()) return
        if (!runtime.ready) {
            status.text = "影子尚未装配完成，稍候再试"
            return
        }
        status.text = "解析中…"
        scope.launch {
            val result = withContext(HeavyWork.dispatcher) { execute(text) }
            status.text = result.first
            if (result.second) {
                input.setText("")
                Toast.makeText(this@ShadowImeService, result.first, Toast.LENGTH_SHORT).show()
            }
        }
    }

    /**
     * 命中技能卡就直接执行；否则交给主脑（意图机 + 对话百科）。
     * 返回（可展示文案, 是否已办成）。
     */
    private suspend fun execute(text: String): Pair<String, Boolean> {
        // 1) 技能卡精确/关键词命中：0.05 秒级瞬发
        val card = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowImeService") {
            runtime.memory.skills().firstOrNull { skill ->
                skill.name.equals(text, true) ||
                    skill.keywords.any { it.isNotBlank() && text.contains(it, true) }
            }
        }.getOrNull()
        if (card != null) {
            val steps = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowImeService") { ActionCodec.decode(card.steps) }.getOrDefault(emptyList())
            if (steps.isNotEmpty()) {
                val outcome = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowImeService") { runtime.chain.execute(text, steps) }.getOrNull()
                if (outcome != null && outcome.ok) {
                    return "✅ 已执行「${card.name}」（${outcome.elapsedMs}ms）" to true
                }
                return "❌ 「${card.name}」执行失败：${outcome?.detail ?: "未知"}" to false
            }
        }
        // 2) 技能库检索 → 锻造一条真实动作链
        val hit = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowImeService") { runtime.dex.search(text, null, 1).firstOrNull() }.getOrNull()
        if (hit != null) {
            val forged = com.shadow.allthings.data.SkillForge.forge(hit)
            if (forged != null) {
                val outcome = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowImeService") { runtime.chain.execute(text, forged.steps) }.getOrNull()
                if (outcome != null && outcome.ok) {
                    return "✅ 技能库命中「${hit.name}」并已执行" to true
                }
            }
        }
        // 3) 主脑兜底（意图机 + 七大知识库 + 对话百科），只回话不动手
        val reply = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ShadowImeService") { runtime.brain.reply(text) }.getOrNull()
        return (reply?.text?.take(90) ?: "没听懂，也不硬猜") to false
    }
}
