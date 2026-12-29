package com.shadow.allthings.automation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 89 项工具箱（原 66 + 23 项全链路硬件闭环）的注册表完整性：编号连续、无重名、每项都有可派发引擎与参数说明。 */
class ToolRegistryTest {

    @Test
    fun `工具总数为 89 且编号连续`() {
        assertEquals(89, ToolRegistry.tools.size)
        assertEquals((1..89).toList(), ToolRegistry.tools.map { it.id }.sorted())
    }

    @Test
    fun `工具名不重复且归属明确`() {
        val names = ToolRegistry.tools.map { it.name }
        assertEquals(names.size, names.distinct().size)
        ToolRegistry.tools.forEach {
            assertTrue(it.domain.isNotBlank())
            assertTrue(it.spec.isNotBlank())
        }
    }

    @Test
    fun `覆盖六大引擎与六个以上领域`() {
        val kinds = ToolRegistry.tools.map { it.kind }.toSet()
        assertEquals(ShadowTool.Kind.entries.size, kinds.size)
        assertTrue(ToolRegistry.byDomain().size >= 6)
    }

    @Test
    fun `特权工具全部打上授权标记`() {
        ToolRegistry.tools.filter { it.kind == ShadowTool.Kind.PRIVILEGE && it.spec != "status" }
            .forEach { assertTrue("${it.name} 未标授权", it.needsPrivilege) }
    }

    @Test
    fun `需要参数的工具都写了提示`() {
        listOf(2, 3, 14, 18, 19, 22, 26, 40, 47, 50, 56).forEach { id ->
            val tool = ToolRegistry.tools.first { it.id == id }
            assertTrue("${tool.name} 缺参数提示", tool.hint.isNotBlank() || tool.arg.isNotBlank())
        }
    }
}
