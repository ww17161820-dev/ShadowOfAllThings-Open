package com.shadow.allthings.automation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ElementIndexTest {

    private fun el(
        text: String,
        left: Int,
        top: Int,
        clickable: Boolean = true,
        editable: Boolean = false,
        enabled: Boolean = true
    ) = UiElement(
        text = text,
        desc = "",
        viewId = "id/$text",
        className = "android.widget.Button",
        clickable = clickable,
        editable = editable,
        focused = false,
        enabled = enabled,
        left = left,
        top = top,
        right = left + 100,
        bottom = top + 60,
        depth = 3
    )

    private fun snapshot(vararg items: UiElement) = ScreenSnapshot(
        packageName = "com.demo",
        elements = items.toList(),
        fingerprint = "fp"
    )

    @Test
    fun 只给可交互且有文字的元素编号() {
        val items = ElementIndex.build(
            snapshot(
                el("搜索", 0, 10),
                el("说明文字", 0, 100, clickable = false),
                el("输入框", 0, 200, clickable = false, editable = true),
                el("禁用按钮", 0, 300, enabled = false)
            )
        )
        assertEquals(listOf("搜索", "输入框"), items.map { it.element.text })
        assertEquals(listOf(1, 2), items.map { it.index })
    }

    @Test
    fun 同一格的父子节点不会重复编号() {
        val items = ElementIndex.build(
            snapshot(
                el("开始游戏", 10, 10),
                el("开始游戏", 11, 11),
                el("返回", 10, 400)
            )
        )
        assertEquals(2, items.size)
    }

    @Test
    fun 按从上到下从左到右排序() {
        val items = ElementIndex.build(
            snapshot(
                el("下", 0, 500),
                el("右", 300, 20),
                el("左", 10, 20)
            )
        )
        assertEquals(listOf("左", "右", "下"), items.map { it.element.text })
    }

    @Test
    fun 清单渲染带编号与角色() {
        val items = ElementIndex.build(
            snapshot(el("搜索", 0, 0), el("输入框", 0, 200, clickable = false, editable = true))
        )
        val text = ElementIndex.render(items)
        assertTrue(text.contains("[1] 搜索（按钮）"))
        assertTrue(text.contains("[2] 输入框（输入框）"))
    }

    @Test
    fun 解析编号支持井号与纯数字() {
        assertEquals(3, ElementIndex.parseIndex("#3"))
        assertEquals(3, ElementIndex.parseIndex("3"))
        assertEquals(12, ElementIndex.parseIndex(" #12 "))
    }

    @Test
    fun 普通文字不会被误判成编号() {
        assertNull(ElementIndex.parseIndex("开始游戏"))
        assertNull(ElementIndex.parseIndex(""))
        assertNull(ElementIndex.parseIndex("第3个"))
    }
}
