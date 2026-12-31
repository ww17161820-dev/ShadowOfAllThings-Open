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
    fun `位置参数形态真的被校验而不是被跳过`() {
        val spec = ToolContracts.specOf("tap-point")!!
        assertTrue(ToolContracts.validateRaw(spec, "540,1200") is ToolContracts.Check.Pass)
        assertEquals("TYPE_MISMATCH",
            (ToolContracts.validateRaw(spec, "abc,1200") as ToolContracts.Check.Fail).code)
        assertEquals("OUT_OF_RANGE",
            (ToolContracts.validateRaw(spec, "99999,1200") as ToolContracts.Check.Fail).code)
        val missing = ToolContracts.validateRaw(spec, "540") as ToolContracts.Check.Fail
        assertEquals("MISSING_PARAM", missing.code)
        assertEquals("y", missing.param)
        assertTrue(ToolContracts.validateRaw(spec, "x=540,y=1200") is ToolContracts.Check.Pass)
    }

    @Test
    fun `硬件竖线分隔参数按位校验并给出可自愈提示`() {
        val modbus = ToolContracts.specOf("modbus-read")!!
        assertTrue(ToolContracts.validateRaw(modbus, "192.168.1.5:502|1|0|10") is ToolContracts.Check.Pass)
        val bad = ToolContracts.validateRaw(modbus, "192.168.1.5:502|x|0|10") as ToolContracts.Check.Fail
        assertEquals("TYPE_MISMATCH", bad.code)
        assertEquals("unitId", bad.param)
        assertTrue(bad.recovery().contains("整数"))
        val short = ToolContracts.validateRaw(modbus, "192.168.1.5:502|1") as ToolContracts.Check.Fail
        assertEquals("MISSING_PARAM", short.code)
    }

    @Test
    fun `全部结构化参数工具都有契约且自带默认参数零误伤`() {
        val structured = ToolContracts.structuredSpecs()
        assertTrue(structured.size >= 25)
        assertTrue(structured.all { it in ToolContracts.coveredSpecs() })
        val withDefault = ToolRegistry.tools.filter {
            it.arg.isNotBlank() && ToolContracts.specOf(it.spec) != null
        }
        assertTrue(withDefault.size >= 10)
        withDefault.forEach { t ->
            val check = ToolContracts.validateRaw(ToolContracts.specOf(t.spec)!!, t.arg)
            assertTrue("${t.name} 被契约误伤：$check", check is ToolContracts.Check.Pass)
        }
        // 自由文本不会被空格或中文内容误伤
        assertTrue(ToolContracts.validateRaw(ToolContracts.specOf("input")!!, "帮我发一条消息给张三")
            is ToolContracts.Check.Pass)
        assertTrue(ToolContracts.verify().isEmpty())
    }

    @Test
    fun `契约自检通过`() {
        assertTrue(ToolContracts.verify().isEmpty())
    }
}
