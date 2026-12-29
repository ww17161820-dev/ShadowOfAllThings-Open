package com.shadow.allthings.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Smart-Crop 判定策略：宁可多遮一块，也不能漏掉敏感区。 */
class SmartCropPolicyTest {

    private fun field(
        label: String = "",
        hint: String = "",
        editable: Boolean = false,
        password: Boolean = false,
        l: Int = 0,
        t: Int = 0,
        r: Int = 100,
        b: Int = 40
    ) = FieldHint(label, hint, editable, password, l, t, r, b)

    @Test
    fun `系统密码框一定打码`() {
        assertTrue(SmartCropPolicy.isSensitive(field(label = "输入内容", password = true)))
        assertEquals(1, SmartCropPolicy.maskBoxes(listOf(field(password = true)), 1080, 1920).size)
    }

    @Test
    fun `普通可编辑输入框不打码`() {
        assertFalse(SmartCropPolicy.isSensitive(field(label = "搜索", hint = "输入关键词", editable = true)))
        assertTrue(SmartCropPolicy.maskBoxes(listOf(field(editable = true, label = "搜索")), 1080, 1920).isEmpty())
    }

    @Test
    fun `支付密码与验证码整行都打码`() {
        assertTrue(SmartCropPolicy.isSensitive(field(label = "支付密码", editable = true)))
        assertTrue(SmartCropPolicy.isSensitive(field(label = "验证码 123456")))
        assertTrue(SmartCropPolicy.isSensitive(field(label = "银行卡号", editable = true)))
    }

    @Test
    fun `打码框外扩且不出屏`() {
        val boxes = SmartCropPolicy.maskBoxes(
            listOf(field(password = true, l = 0, t = 0, r = 50, b = 30)), 1080, 1920, pad = 6
        )
        assertEquals(0, boxes.first().left)
        assertEquals(56, boxes.first().right)
        assertEquals(36, boxes.first().bottom)
    }

    @Test
    fun `局部裁剪会裁到屏幕范围内`() {
        val box = SmartCropPolicy.cropAround(CropBox(10, 10, 60, 40), 1080, 1920, pad = 48)
        assertEquals(0, box.left)
        assertEquals(0, box.top)
        val right = SmartCropPolicy.cropAround(CropBox(1000, 1900, 1070, 1910), 1080, 1920, pad = 48)
        assertEquals(1080, right.right)
        assertEquals(1920, right.bottom)
    }

    @Test
    fun `小区域放大两倍 超大区域按上限缩回`() {
        assertEquals(2f, SmartCropPolicy.scaleFor(CropBox(0, 0, 200, 100), 1280))
        assertEquals(1f, SmartCropPolicy.scaleFor(CropBox(0, 0, 900, 600), 1280))
        val big = SmartCropPolicy.scaleFor(CropBox(0, 0, 2560, 1440), 1280)
        assertTrue(big < 1f)
        assertEquals(0.5f, big, 0.001f)
    }
}
