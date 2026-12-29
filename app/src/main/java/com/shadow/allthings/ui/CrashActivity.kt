package com.shadow.allthings.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.method.ScrollingMovementMethod
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * 崩溃诊断页。跑在独立进程 `:crash`，不依赖 AppGraph / 数据库 / Compose / 任何第三方库，
 * 只用最原始的系统控件把堆栈直接画到屏幕上，确保"闪退"变成"看得见的报错"。
 */
class CrashActivity : Activity() {

    companion object {
        const val EXTRA_STACK = "stack"
        const val PREFS = "shadow_crash"
        const val KEY_LAST = "last_stack"

        /** 从任意进程把堆栈带到 :crash 进程展示。 */
        fun launch(context: Context, stack: String) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CrashActivity") {
                val intent = Intent().apply {
                    setClassName(context.packageName, CrashActivity::class.java.name)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    putExtra(EXTRA_STACK, stack)
                }
                context.startActivity(intent)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val stack = intent?.getStringExtra(EXTRA_STACK)
            ?: com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CrashActivity") { getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_LAST, "") }
                .getOrNull()
                .orEmpty()
            .ifBlank { "没有拿到堆栈：可能是原生层崩溃（Native Crash）或被系统直接杀死。" }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding(36, 72, 36, 36)
        }

        root.addView(TextView(this).apply {
            text = "影子意识 · 启动失败"
            setTextColor(Color.parseColor("#E05A5A"))
            textSize = 19f
        })
        root.addView(TextView(this).apply {
            text = "把下面这段完整发给我，我按真机堆栈修。"
            setTextColor(Color.parseColor("#8A8A8A"))
            textSize = 12f
            setPadding(0, 12, 0, 18)
        })

        val body = TextView(this).apply {
            text = stack
            setTextColor(Color.parseColor("#D8D8D8"))
            textSize = 10.5f
            typeface = android.graphics.Typeface.MONOSPACE
            movementMethod = ScrollingMovementMethod()
            setTextIsSelectable(true)
        }
        root.addView(
            body,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
        )

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, 20, 0, 0)
        }
        row.addView(button("一键复制日志") {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CrashActivity") {
                val manager = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                manager.setPrimaryClip(ClipData.newPlainText("shadow_crash", stack))
                Toast.makeText(this, "已复制，粘给我即可", Toast.LENGTH_SHORT).show()
            }
        })
        row.addView(button("关闭") { finish() })
        root.addView(row)

        setContentView(root)
    }

    private fun button(label: String, onClick: () -> Unit): Button = Button(this).apply {
        text = label
        textSize = 12.5f
        setTextColor(Color.parseColor("#111111"))
        setBackgroundColor(Color.parseColor("#D9B25F"))
        val params = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        )
        params.rightMargin = 18
        layoutParams = params
        setOnClickListener { onClick() }
    }
}
