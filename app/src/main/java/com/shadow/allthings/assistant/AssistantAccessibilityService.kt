package com.shadow.allthings.assistant

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * 文字助手专用的轻量无障碍服务：只干三件事——
 * 按文字找到可点击节点并点击、全局返回、回桌面。
 *
 * 与「看屏操控」服务并存、互不干扰：那个负责节点快照与指纹比对，
 * 这个只服务底部文字面板的「点击 X / 返回 / 回桌面」。
 */
class AssistantAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        Log.i(TAG, "助手无障碍服务已连接")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // 助手只按需读当前窗口，不需要事件流
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    /** 递归找包含目标文字（或描述）的节点，沿可点击父节点回溯并点击。 */
    fun clickText(target: String): Boolean {
        val keyword = target.trim()
        if (keyword.isEmpty()) return false
        val root = rootInActiveWindow ?: return false
        val node = find(root, keyword, 0) ?: return false

        val clickable = clickableAncestor(node)
        val clicked = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AssistantAccessibilityService") {
            clickable?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        }.getOrDefault(false)
        if (clicked) return true

        val rect = Rect()
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AssistantAccessibilityService") { node.getBoundsInScreen(rect) }
        if (rect.width() <= 0 || rect.height() <= 0) return false
        return tap(rect.centerX().toFloat(), rect.centerY().toFloat())
    }

    private fun find(node: AccessibilityNodeInfo, keyword: String, depth: Int): AccessibilityNodeInfo? {
        if (depth > 40) return null
        val text = node.text?.toString().orEmpty()
        val desc = node.contentDescription?.toString().orEmpty()
        if (text.contains(keyword) || desc.contains(keyword)) return node
        for (i in 0 until node.childCount) {
            val child = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AssistantAccessibilityService") { node.getChild(i) }.getOrNull() ?: continue
            find(child, keyword, depth + 1)?.let { return it }
        }
        return null
    }

    /** 最多上溯 6 层，找到真正能点的容器。 */
    private fun clickableAncestor(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var current: AccessibilityNodeInfo? = node
        var level = 0
        while (current != null && level <= 6) {
            if (current.isClickable && current.isEnabled) return current
            current = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AssistantAccessibilityService") { current?.parent }.getOrNull()
            level++
        }
        return null
    }

    private fun tap(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 60))
            .build()
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AssistantAccessibilityService") { dispatchGesture(gesture, null, null) }.getOrDefault(false)
    }

    companion object {
        private const val TAG = "AssistantA11y"

        @Volatile
        private var instance: AssistantAccessibilityService? = null

        fun isReady(): Boolean = instance != null

        fun clickNodeByText(text: String): Boolean {
            val service = instance ?: return false
            return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AssistantAccessibilityService") { service.clickText(text) }.getOrDefault(false)
        }

        fun performGlobalBack(): Boolean {
            val service = instance ?: return false
            return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AssistantAccessibilityService") { service.performGlobalAction(GLOBAL_ACTION_BACK) }.getOrDefault(false)
        }

        fun performGlobalHome(): Boolean {
            val service = instance ?: return false
            return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AssistantAccessibilityService") { service.performGlobalAction(GLOBAL_ACTION_HOME) }.getOrDefault(false)
        }
    }
}
