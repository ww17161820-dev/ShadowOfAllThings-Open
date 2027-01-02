package com.shadow.allthings.care

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.shadow.allthings.chatbridge.ImAutoReply
import com.shadow.allthings.core.CapabilityGuard

/**
 * 通知栏大脑托管服务：真实接收系统通知事件流。
 * 1) 交给 NotificationBrainRuntime 分类并捕获验证码/取件码、触发职业卡；
 * 2) 保持原微信/QQ 代聊刹车与建议通道。
 */
class NotificationBrainService : NotificationListenerService() {

    override fun onCreate() {
        super.onCreate()
        NotificationBrainRuntime.listenerConnected = false
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("NotificationBrainService") { ImAutoReply.load(this) }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        NotificationBrainRuntime.listenerConnected = true
    }

    override fun onListenerDisconnected() {
        NotificationBrainRuntime.listenerConnected = false
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        NotificationBrainRuntime.listenerConnected = false
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val notification = sbn ?: return
        val extras = notification.notification?.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (
            extras.getCharSequence(Notification.EXTRA_TEXT)
                ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            )?.toString().orEmpty()
        if (CapabilityGuard.isOn("notification_brain")) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("NotificationBrainService") { NotificationBrainRuntime.onPosted(notification.packageName, title, text, com.shadow.allthings.core.runtimeFrom(this@NotificationBrainService)) }
        }
        // 通知事件进入无人值守总线：满足 notify= 条件的工作流由 WorkManager 可靠调度
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("NotificationBrainService") {
            com.shadow.allthings.bus.AutomationEventBus.emitNotification(
                notification.packageName.orEmpty(), (title + " " + text).trim()
            )
        }
        // 原微信/QQ 代聊只处理这两个包名
        if (notification.packageName in ImAutoReply.PACKAGES) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("NotificationBrainService") { ImAutoReply.onIncoming(this, notification.packageName, title, text) }
        }
    }
}
