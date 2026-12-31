package com.shadow.allthings.automation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 工具参数契约：执行前确定性校验 + 结构化恢复提示。 */
class ToolContractsTest {

    @Test
    fun `缺失必填参数给出可自愈提示`() {
        val spec = ToolContracts.specOf("tap-point")!!
        val check = ToolContracts.validate(spec, mapOf("x" to "100"))
        assertTrue(check is ToolContracts.Check.Fail)
        val fail = check as ToolContracts.Check.Fail
        assertEquals("MISSING_PARAM", fail.code)
        assertEquals("y", fail.param)
        assertTrue(fail.recovery().contains("必须提供 y"))
    }

    @Test
    fun `类型错误与越界分别给不同错误码`() {
        val spec = ToolContracts.specOf("tap-point")!!
        val badType = ToolContracts.validate(spec, mapOf("x" to "abc", "y" to "10"))
        assertTrue(badType is ToolContracts.Check.Fail)
        assertEquals("TYPE_MISMATCH", (badType as ToolContracts.Check.Fail).code)
        val badRange = ToolContracts.validate(spec, mapOf("x" to "99999", "y" to "10"))
        assertEquals("OUT_OF_RANGE", (badRange as ToolContracts.Check.Fail).code)
    }

    @Test
    fun `枚举与布尔校验`() {
        val spec = ToolContracts.specOf("scroll")!!
        assertTrue(ToolContracts.validate(spec, mapOf("direction" to "up")) is ToolContracts.Check.Pass)
        assertEquals("UNKNOWN_ENUM",
            (ToolContracts.validate(spec, mapOf("direction" to "diagonal")) as ToolContracts.Check.Fail).code)
    }

    @Test
    fun `自由文本参数不被误伤`() {
        assertTrue(ToolContracts.parseArgs("540,1200").isEmpty())
        assertEquals(mapOf("x" to "540", "y" to "1200"), ToolContracts.parseArgs("x=540,y=1200"))
        assertTrue(ToolContracts.validate(ToolContracts.Spec("free"), emptyMap()) is ToolContracts.Check.Pass)
    }

    @Test
    fun `契约自检通过`() {
        assertTrue(ToolContracts.verify().isEmpty())
    }
}
