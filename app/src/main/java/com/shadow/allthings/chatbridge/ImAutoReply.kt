package com.shadow.allthings.chatbridge

import android.content.Context
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.shadow.allthings.core.ShadowApp

/**
 * 微信 / QQ 代聊（半自动）：
 *  1. 通知监听捕获新消息 → 风险刹车 → 生成建议回复；
 *  2. 以通知形式呈现，用户点开即可复制/发送；
 *  3. 「全自动发送」默认关闭且当前版本不开放：不同 IM 输入节点差异大，
 *     盲发有误发风险，代码只保留开关位与审计，绝不假装已经自动发出。
 */
object ImAutoReply {

    val PACKAGES = setOf("com.tencent.mm", "com.tencent.mobileqq")

    private const val PREFS = "shadow_im_bridge"
    private const val KEY_ENABLED = "enabled"

    @Volatile
    var enabled: Boolean = false
        private set

    fun load(context: Context) {
        enabled = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, false)
    }

    fun setEnabled(context: Context, value: Boolean) {
        enabled = value
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ENABLED, value).apply()
        audit(context, "代聊开关", if (value) "已开启半自动代聊（仅建议，不自动发送）" else "已关闭代聊")
    }

    fun onIncoming(context: Context, pkg: String, title: String, text: String) {
        if (!enabled || pkg !in PACKAGES) return
        if (text.isBlank()) return
        val app = if (pkg == "com.tencent.mm") "微信" else "QQ"
        val risk = RiskGuard.check(text)
        if (risk != null) {
            notify(context, "$app 代聊已刹车", "收到含「$risk」的消息，未自动回复，请本人确认。")
            audit(context, "代聊刹车", "$app · ${title.ifBlank { "未知联系人" }} · 命中 $risk")
            return
        }
        val suggestion = RiskGuard.suggest(text)
        notify(
            context,
            "$app 代聊建议 · ${title.ifBlank { "未知联系人" }}",
            "对方：${text.take(40)}\n建议回复：$suggestion（点「复制建议」粘贴发送）",
            suggestion,
            true
        )
        audit(context, "代聊建议", "$app · ${title.ifBlank { "未知联系人" }} · $suggestion")
    }

    private fun notify(
        context: Context,
        title: String,
        text: String,
        copyText: String? = null,
        withToggle: Boolean = false
    ) {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ImAutoReply") {
            val builder = NotificationCompat.Builder(context, ShadowApp.CHANNEL_ALERTS)
                .setSmallIcon(android.R.drawable.sym_action_chat)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
            if (copyText != null) {
                builder.addAction(
                    android.R.drawable.ic_menu_edit,
                    "复制建议",
                    android.app.PendingIntent.getBroadcast(
                        context, 7301,
                        android.content.Intent(context, ImActionReceiver::class.java).apply {
                            action = ImActionReceiver.ACTION_COPY
                            putExtra(ImActionReceiver.EXTRA_TEXT, copyText)
                        },
                        android.app.PendingIntent.FLAG_IMMUTABLE or
                            android.app.PendingIntent.FLAG_UPDATE_CURRENT
                    )
                )
            }
            if (withToggle) {
                builder.addAction(
                    android.R.drawable.ic_menu_manage,
                    if (enabled) "自动回复：开" else "自动回复：关",
                    android.app.PendingIntent.getBroadcast(
                        context, 7302,
                        android.content.Intent(context, ImActionReceiver::class.java).apply {
                            action = ImActionReceiver.ACTION_TOGGLE
                        },
                        android.app.PendingIntent.FLAG_IMMUTABLE or
                            android.app.PendingIntent.FLAG_UPDATE_CURRENT
                    )
                )
            }
            NotificationManagerCompat.from(context).notify(7321, builder.build())
        }.onFailure { Log.w("ImAutoReply", "通知失败", it) }
    }

    private fun audit(context: Context, action: String, detail: String) {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ImAutoReply") {
            com.shadow.allthings.core.runtimeFrom(context.applicationContext).memory.audit(action, detail)
        }
    }
}
