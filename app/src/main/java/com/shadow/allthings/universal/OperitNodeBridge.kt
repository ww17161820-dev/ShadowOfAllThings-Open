package com.shadow.allthings.universal

import com.shadow.allthings.vision.BezierGesture
import com.shadow.allthings.vision.GesturePoint
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.xml.sax.InputSource

/**
 * 可跨进程传递的屏幕节点（借鉴 Operit `OperitNodeInfo`）：
 * 覆盖 text / content-desc / resource-id / bounds / clickable / visible / checked，
 * 并把 `uiautomator dump` 的 bounds 字符串解析成可直接落手的中心坐标。
 */
data class OperitNode(
    val className: String? = null,
    val packageName: String? = null,
    val text: String? = null,
    val contentDescription: String? = null,
    val resourceId: String? = null,
    val bounds: String? = null,
    val clickable: Boolean = false,
    val visible: Boolean = true,
    val focused: Boolean = false,
    val checked: Boolean = false,
    val children: List<OperitNode> = emptyList()
) {
    val label: String
        get() = listOfNotNull(text, contentDescription, resourceId)
            .firstOrNull { it.isNotBlank() }?.trim().orEmpty()

    fun rect(): IntArray? {
        val b = bounds ?: return null
        val nums = Regex("-?\\d+").findAll(b).map { it.value.toIntOrNull() }.filterNotNull().toList()
        if (nums.size != 4) return null
        val (l, t, r, bot) = nums
        return if (r <= l || bot <= t) null else intArrayOf(l, t, r, bot)
    }

    fun center(): Pair<Float, Float>? {
        val r = rect() ?: return null
        return ((r[0] + r[2]) / 2f) to ((r[1] + r[3]) / 2f)
    }

    fun flatten(): List<OperitNode> = buildList {
        fun visit(n: OperitNode) {
            add(n)
            n.children.forEach(::visit)
        }
        visit(this@OperitNode)
    }
}

/** 类人手势落手计划：终点来自节点真实 bounds 中心，轨迹来自 [BezierGesture]。 */
data class OperitTapPlan(
    val node: OperitNode,
    val targetX: Float,
    val targetY: Float,
    val points: List<GesturePoint>,
    val displayInstance: String?
)

/**
 * 屏幕节点解析与无障碍执行桥（借鉴 Operit `AccessibilityUITools` 的 XML 重试/简化布局）。
 * 与《万物之影》现有 [BezierGesture] 类人曲线及 [MultiDisplayController] 隐藏虚拟屏真实打通：
 *  · 解析 `uiautomator dump` XML 为 [OperitNode] 树；
 *  · 按文字/描述/资源 ID 定位目标节点，绝不写死坐标；
 *  · 默认屏把中心坐标交给贝塞尔手势生成轨迹，隐藏屏由 MultiDisplayController 注入。
 */
object OperitNodeBridge {

    fun parseXml(xml: String): Result<List<OperitNode>> = runCatching {
        require(xml.isNotBlank()) { "UI 层级 XML 为空" }
        val factory = DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setFeature("http://xml.org/sax/features/external-general-entities", false)
            setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            isExpandEntityReferences = false
        }
        val builder = factory.newDocumentBuilder()
        val doc = builder.parse(InputSource(StringReader(xml)))
        val root = doc.documentElement ?: throw IllegalArgumentException("XML 缺少根元素")
        fun read(el: Element): OperitNode {
            val kids = ArrayList<OperitNode>()
            val list = el.childNodes
            for (i in 0 until list.length) {
                val item = list.item(i)
                if (item is Element && item.tagName.equals("node", true)) kids.add(read(item))
            }
            return OperitNode(
                className = el.getAttribute("class").ifBlank { null },
                packageName = el.getAttribute("package").ifBlank { null },
                text = el.getAttribute("text").ifBlank { null },
                contentDescription = el.getAttribute("content-desc").ifBlank { null },
                resourceId = el.getAttribute("resource-id").ifBlank { null },
                bounds = el.getAttribute("bounds").ifBlank { null },
                clickable = el.getAttribute("clickable").equals("true", true),
                visible = !el.getAttribute("visible").equals("false", true),
                focused = el.getAttribute("focused").equals("true", true),
                checked = el.getAttribute("checked").equals("true", true),
                children = kids
            )
        }
        val top = read(root)
        if (root.tagName.equals("node", true)) listOf(top) else top.children.ifEmpty { listOf(top) }
    }

    /** 精准 text / content-desc / resource-id 优先，再按包含匹配；只返回可见节点。 */
    fun find(nodes: List<OperitNode>, query: String): OperitNode? {
        val q = query.trim()
        if (q.isEmpty()) return null
        val all = nodes.flatMap { it.flatten() }.filter { it.visible && it.center() != null }
        return all.firstOrNull { it.text.equals(q, true) || it.contentDescription.equals(q, true) || it.resourceId?.endsWith("/$q", true) == true }
            ?: all.firstOrNull { it.clickable && (it.text?.contains(q, true) == true || it.contentDescription?.contains(q, true) == true) }
            ?: all.firstOrNull { it.text?.contains(q, true) == true || it.contentDescription?.contains(q, true) == true }
    }

    /** 简化布局：仅保留可交互或有语义文字的节点，供大模型读屏与任务规划。 */
    fun simplify(nodes: List<OperitNode>, limit: Int = 80): String = buildString {
        val items = nodes.flatMap { it.flatten() }
            .filter { it.visible && (it.clickable || it.label.isNotBlank()) }
            .take(limit)
        for (n in items) {
            val c = n.center()
            val coord = if (c != null) "@(${c.first.toInt()},${c.second.toInt()})" else ""
            appendLine(buildString {
                append(if (n.clickable) "[可点击]" else "[信息]")
                append(' ').append(n.label.ifBlank { n.className.orEmpty() })
                append(' ').append(coord)
                if (n.checked) append(" [已选中]")
            })
        }
    }.trimEnd()

    /** 生成一条随机扰动的类人贝塞尔轨迹（起于当前点或略偏移，落于节点中心）。 */
    fun tapPlan(
        node: OperitNode,
        displayInstance: String? = null,
        fromX: Float? = null,
        fromY: Float? = null,
        seed: Long = BezierGesture.freshSeed()
    ): OperitTapPlan? {
        val target = node.center() ?: return null
        val x0 = fromX ?: (target.first + 18f)
        val y0 = fromY ?: (target.second + 26f)
        return OperitTapPlan(
            node = node,
            targetX = target.first,
            targetY = target.second,
            points = BezierGesture.cubic(x0, y0, target.first, target.second, steps = 18, seed = seed),
            displayInstance = displayInstance
        )
    }

    /** 默认屏按文字点击：直接走现有无障碍节点执行链，不写死坐标。 */
    fun tapText(text: String): String {
        val q = text.trim()
        if (q.isEmpty()) return "FAIL：缺少目标文字"
        val ok = runCatching {
            com.shadow.allthings.assistant.AssistantAccessibilityService.clickNodeByText(q)
        }.getOrDefault(false)
        return if (ok) "已通过无障碍点击「$q」" else "FAIL：未找到可点击节点「$q」或无障碍服务未授权"
    }

    /** 隐藏虚拟屏落手：真实调用 MultiDisplayController；默认屏由上层无障碍手势执行。 */
    fun executeOnVirtualDisplay(plan: OperitTapPlan): com.shadow.allthings.game.MultiDisplayController.Result {
        val name = plan.displayInstance
            ?: return com.shadow.allthings.game.MultiDisplayController.Result(false, "未指定隐藏虚拟屏实例")
        return com.shadow.allthings.game.MultiDisplayController.tapOnDisplay(name, plan.targetX, plan.targetY)
    }
}
