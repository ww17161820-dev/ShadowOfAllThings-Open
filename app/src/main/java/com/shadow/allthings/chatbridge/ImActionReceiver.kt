package com.shadow.allthings.chatbridge

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast

/**
 * 代聊通知上的两个按钮：
 *  1. 复制回复——把建议文案放进剪贴板，用户自己粘贴发送（不代发、不伪造）；
 *  2. 自动回复开关——一键启用/停用半自动代聊。
 */
class ImActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_COPY -> {
                val text = intent.getStringExtra(EXTRA_TEXT).orEmpty()
                if (text.isBlank()) return
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ImActionReceiver") {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("影子代聊", text))
                    Toast.makeText(context, "建议回复已复制", Toast.LENGTH_SHORT).show()
                }
            }
            ACTION_TOGGLE -> {
                val on = !ImAutoReply.enabled
                ImAutoReply.setEnabled(context, on)
                Toast.makeText(
                    context,
                    if (on) "代聊已开启（仅建议，遇资金/验证码自动刹车）" else "代聊已关闭",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    companion object {
        const val ACTION_COPY = "com.shadow.allthings.IM_COPY"
        const val ACTION_TOGGLE = "com.shadow.allthings.IM_TOGGLE"
        const val EXTRA_TEXT = "text"
    }
}
