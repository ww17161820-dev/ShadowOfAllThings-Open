package com.shadow.allthings.universal

import com.shadow.allthings.automation.ScreenSnapshot
import com.shadow.allthings.automation.UiElement
import org.json.JSONArray
import org.json.JSONObject

/**
 * 统一语义树解析器：
 * · Android 本机直接把 ScreenSnapshot 归一为 UniversalTree；
 * · Windows UIA / macOS AX / Linux AT-SPI 由桌面代理回传 JSON，本解析器兼容
 *   「统一 schema」与三种系统原生字段名，全部落到同一份 UniversalNode。
 */
object UniversalTreeParser {

    fun fromAndroidSnapshot(snapshot: ScreenSnapshot): UniversalTree {
        val nodes = snapshot.elements.mapIndexed { index, el ->
            val password = el.password || isPasswordRole(el.className) || isPasswordHint(el.text, el.desc, el.viewId)
            val safeLabel = if (password) "密码输入框" else el.text.trim().ifBlank { el.desc.trim() }
            val role = inferRole(el.className, el.text, el.desc, el.editable, el.clickable)
            UniversalNode(
                id = el.viewId.ifBlank { "android-$index" } + "#$index",
                role = role,
                label = safeLabel,
                value = if (el.editable && !password) el.text.trim() else "",
                description = if (password) "" else el.desc.trim(),
                packageName = snapshot.packageName,
                viewId = el.viewId,
                bounds = NodeBounds(el.left, el.top, el.right, el.bottom),
                clickable = el.clickable,
                editable = el.editable,
                focused = el.focused,
                enabled = el.enabled,
                password = password,
                platform = A11yPlatform.ANDROID
            )
        }
        return UniversalTree(
            platform = A11yPlatform.ANDROID,
            packageName = snapshot.packageName,
            windowTitle = snapshot.packageName,
            nodes = nodes,
            source = "android-a11y",
            capturedAt = snapshot.capturedAt
        )
    }

    fun fromAndroidElements(
        packageName: String,
        elements: List<UiElement>,
        capturedAt: Long = System.currentTimeMillis()
    ): UniversalTree = fromAndroidSnapshot(
        ScreenSnapshot(packageName, elements, fingerprint = "elements-${elements.size}", capturedAt = capturedAt)
    )

    fun parseRemote(platform: A11yPlatform, json: String): Result<UniversalTree> = runCatching {
        val root = JSONObject(json)
        val out = ArrayList<UniversalNode>()
        val nodesArray = root.optJSONArray("nodes")
            ?: root.optJSONArray("controls")
            ?: root.optJSONArray("elements")
            ?: root.optJSONArray("Controls")
            ?: root.optJSONArray("children")
            ?: root.optJSONArray("AXChildren")
        if (nodesArray != null) {
            for (i in 0 until nodesArray.length()) {
                val obj = nodesArray.optJSONObject(i) ?: continue
                parseNode(obj, null, platform, out)
            }
        } else {
            val single = root.optJSONObject("tree") ?: root.optJSONObject("root") ?: root
            parseNode(single, null, platform, out)
        }
        val pkg = root.optString("packageName").ifBlank {
            root.optString("process").ifBlank { root.optString("app").ifBlank { platform.label } }
        }
        val title = root.optString("windowTitle").ifBlank {
            root.optString("title").ifBlank {
                root.optString("windowName").ifBlank { pkg }
            }
        }
        UniversalTree(
            platform = platform,
            packageName = pkg,
            windowTitle = title,
            nodes = out,
            source = "remote-agent-${platform.name.lowercase()}"
        )
    }

    private fun parseNode(
        obj: JSONObject,
        parentId: String?,
        platform: A11yPlatform,
        out: MutableList<UniversalNode>
    ) {
        val id = obj.optString("id").ifBlank {
            obj.optString("AutomationId").ifBlank {
                obj.optString("AXIdentifier").ifBlank { "remote-${out.size}" }
            }
        }
        val rawRole = obj.optString("role").ifBlank {
            obj.optString("type").ifBlank {
                obj.optString("ControlType").ifBlank {
                    obj.optString("AXRole").ifBlank { obj.optString("roleName") }
                }
            }
        }
        val role = normalizeRole(rawRole)
        val rawLabel = firstNonBlank(
            obj.optString("label"),
            obj.optString("name"),
            obj.optString("Name"),
            obj.optString("title"),
            obj.optString("AXTitle"),
            obj.optString("text"),
            obj.optString("AXDescription")
        )
        val description = firstNonBlank(
            obj.optString("description"),
            obj.optString("desc"),
            obj.optString("AXDescription"),
            obj.optString("helpText")
        )
        val value = firstNonBlank(
            obj.optString("value"),
            obj.optString("Value"),
            obj.optString("AXValue")
        )
        val password = obj.optBoolean("password", false) ||
            obj.optBoolean("isPassword", false) ||
            role == A11yRole.INPUT && (rawRole.contains("secure", true) || rawRole.contains("password", true) || rawRole.contains("密码", true)) ||
            inferPasswordHint(rawLabel, description, rawRole)
        val bounds = parseBounds(obj)
        val clickable = (obj.optBoolean("clickable", false) ||
            obj.optBoolean("isClickable", false) ||
            obj.optBoolean("IsKeyboardFocusable", false) ||
            obj.optBoolean("IsInvokePatternAvailable", false) ||
            role in setOf(A11yRole.BUTTON, A11yRole.LINK, A11yRole.MENU_ITEM, A11yRole.TAB, A11yRole.CHECKBOX, A11yRole.SWITCH)) &&
            obj.optBoolean("enabled", obj.optBoolean("IsEnabled", true))
        val editable = obj.optBoolean("editable", false) ||
            obj.optBoolean("IsTextPatternAvailable", false) ||
            obj.optBoolean("IsValuePatternAvailable", false) ||
            role == A11yRole.INPUT
        val focused = obj.optBoolean("focused", false) ||
            obj.optBoolean("IsKeyboardFocusable", false) && obj.optBoolean("hasFocus", false) ||
            obj.optBoolean("HasKeyboardFocus", false) ||
            obj.optBoolean("AXFocused", false)
        val enabled = obj.optBoolean("enabled", obj.optBoolean("IsEnabled", true))
        val checked = when {
            obj.has("checked") -> obj.optBoolean("checked")
            obj.has("IsChecked") -> obj.optBoolean("IsChecked")
            obj.has("AXChecked") -> obj.optBoolean("AXChecked")
            else -> null
        }
        val safeLabel = if (password) "密码输入框" else rawLabel
        val safeDescription = if (password) "" else description
        val safeValue = if (password) "" else value
        val node = UniversalNode(
            id = id,
            parentId = parentId,
            role = role,
            label = safeLabel,
            value = safeValue,
            description = safeDescription,
            packageName = obj.optString("packageName"),
            viewId = obj.optString("viewId").ifBlank { obj.optString("AutomationId") },
            bounds = bounds,
            clickable = clickable,
            editable = editable,
            focused = focused,
            enabled = enabled,
            checked = checked,
            password = password,
            platform = platform
        )
        out.add(node)
        val children = obj.optJSONArray("children")
            ?: obj.optJSONArray("AXChildren")
            ?: obj.optJSONArray("controls")
        if (children != null) {
            for (i in 0 until children.length()) {
                val child = children.optJSONObject(i) ?: continue
                parseNode(child, node.id, platform, out)
            }
        }
    }

    private fun parseBounds(obj: JSONObject): NodeBounds {
        val b = obj.optJSONObject("bounds") ?: obj.optJSONObject("BoundingRectangle") ?: obj.optJSONObject("extents")
        if (b != null) {
            val left = intOf(b, "left", "Left", "x", "X")
            val top = intOf(b, "top", "Top", "y", "Y")
            val right = intOf(b, "right", "Right")
            val bottom = intOf(b, "bottom", "Bottom")
            val width = intOf(b, "width", "Width", "w")
            val height = intOf(b, "height", "Height", "h")
            return NodeBounds(
                left = left,
                top = top,
                right = if (right > 0) right else left + width,
                bottom = if (bottom > 0) bottom else top + height
            )
        }
        val arr = obj.optJSONArray("bounds")
        if (arr != null && arr.length() >= 4) {
            return NodeBounds(arr.optInt(0), arr.optInt(1), arr.optInt(2), arr.optInt(3))
        }
        val pos = obj.optJSONObject("AXPosition")
        val size = obj.optJSONObject("AXSize")
        if (pos != null && size != null) {
            val left = intOf(pos, "x", "X", "left")
            val top = intOf(pos, "y", "Y", "top")
            return NodeBounds(left, top, left + intOf(size, "width", "Width", "x"), top + intOf(size, "height", "Height", "y"))
        }
        return NodeBounds()
    }

    private fun intOf(obj: JSONObject, vararg keys: String): Int {
        for (k in keys) {
            if (obj.has(k)) {
                val v = obj.opt(k)
                if (v is Number) return v.toInt()
                v?.toString()?.toFloatOrNull()?.let { return it.toInt() }
            }
        }
        return 0
    }

    private fun firstNonBlank(vararg values: String): String = values.firstOrNull { it.isNotBlank() }.orEmpty().trim()

    fun normalizeRole(raw: String): A11yRole {
        val t = raw.lowercase()
        return when {
            t.isBlank() -> A11yRole.UNKNOWN
            t.contains("window") || t.contains("窗口") -> A11yRole.WINDOW
            t.contains("dialog") || t.contains("alert") || t.contains("弹窗") || t.contains("对话框") -> A11yRole.DIALOG
            t.contains("menuitem") || t.contains("menu item") || t.contains("菜单项") -> A11yRole.MENU_ITEM
            t.contains("menu") || t.contains("菜单") -> A11yRole.MENU
            t.contains("listitem") || t.contains("list item") || t.contains("列表项") -> A11yRole.LIST_ITEM
            t.contains("list") || t.contains("表格") || t.contains("列表") || t.contains("table") -> A11yRole.LIST
            t.contains("button") || t.contains("按钮") || t.contains("pushbutton") -> A11yRole.BUTTON
            t.contains("link") || t.contains("链接") || t.contains("hyperlink") -> A11yRole.LINK
            t.contains("textfield") || t.contains("edit") || t.contains("entry") || t.contains("input") || t.contains("输入") || t.contains("textbox") || t.contains("searchbox") -> A11yRole.INPUT
            t.contains("checkbox") || t.contains("复选") -> A11yRole.CHECKBOX
            t.contains("switch") || t.contains("toggle") || t.contains("开关") -> A11yRole.SWITCH
            t.contains("tab") || t.contains("标签") -> A11yRole.TAB
            t.contains("slider") || t.contains("滑块") -> A11yRole.SLIDER
            t.contains("image") || t.contains("图片") || t.contains("icon") -> A11yRole.IMAGE
            t.contains("text") || t.contains("文本") || t.contains("static") -> A11yRole.TEXT
            t.contains("pane") || t.contains("group") || t.contains("panel") || t.contains("容器") -> A11yRole.CONTAINER
            else -> A11yRole.UNKNOWN
        }
    }

    private fun inferRole(className: String, text: String, desc: String, editable: Boolean, clickable: Boolean): A11yRole {
        val c = className.lowercase()
        return when {
            c.contains("edittext") || editable -> A11yRole.INPUT
            c.contains("button") || c.contains("imagebutton") -> A11yRole.BUTTON
            c.contains("recyclerview") || c.contains("listview") || c.contains("gridview") -> A11yRole.LIST
            c.contains("checkbox") -> A11yRole.CHECKBOX
            c.contains("switch") -> A11yRole.SWITCH
            c.contains("textview") && !clickable -> A11yRole.TEXT
            c.contains("image") && !clickable -> A11yRole.IMAGE
            c.contains("dialog") -> A11yRole.DIALOG
            clickable && text.isNotBlank() -> A11yRole.BUTTON
            text.isNotBlank() || desc.isNotBlank() -> A11yRole.TEXT
            else -> A11yRole.UNKNOWN
        }
    }

    private fun isPasswordRole(className: String): Boolean {
        val c = className.lowercase()
        return c.contains("password") || c.contains("securetext")
    }

    private fun isPasswordHint(vararg values: String): Boolean {
        val t = values.joinToString(" ").lowercase()
        return t.contains("密码") || t.contains("password") || t.contains("passcode") || t.contains("口令")
    }

    private fun inferPasswordHint(label: String, desc: String, role: String): Boolean {
        val t = "$label $desc $role".lowercase()
        return t.contains("密码输入") || t.contains("securetextfield") || t.contains("passwordbox")
    }
}
