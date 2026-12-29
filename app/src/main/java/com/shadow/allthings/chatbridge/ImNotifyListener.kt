package com.shadow.allthings.chatbridge

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * 通知监听通道：只读微信 / QQ 的通知标题与正文，交给 [ImAutoReply] 做刹车与建议。
 * 不读取其他应用通知，不落盘原文，只写审计摘要。
 */
class ImNotifyListener : NotificationListenerService() {

    override fun onCreate() {
        super.onCreate()
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ImNotifyListener") { ImAutoReply.load(this) }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val notification = sbn ?: return
        if (notification.packageName !in ImAutoReply.PACKAGES) return
        val extras = notification.notification?.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (
            extras.getCharSequence(Notification.EXTRA_TEXT)
                ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            )?.toString().orEmpty()
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ImNotifyListener") { ImAutoReply.onIncoming(this, notification.packageName, title, text) }
    }
}
