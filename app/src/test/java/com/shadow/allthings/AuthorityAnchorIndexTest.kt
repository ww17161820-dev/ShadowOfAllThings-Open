package com.shadow.allthings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 国内 + 国际（联合国体系）官方分类锚点的接线与口径不变量。 */
class AuthorityAnchorIndexTest {

    private fun repoRoot(): File {
        var d = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (d.parentFile != null) {
            if (File(d, "app/src/main/assets/disciplines/universal_disciplines.json").exists()) return d
            d = d.parentFile
        }
        return File(".").absoluteFile
    }

    private fun indexSource(): String =
        TestSources.resolve("app/src/main/java/com/shadow/allthings/data/AuthorityAnchorIndex.kt").readText()

    @Test
    fun `国内与国际两套官方体系都接入只读锚点索引`() {
        val s = indexSource()
        listOf(
            "CN-DADIAN-2022", "CN-GBT13745-2009",
            "UN-ISCO-08", "UN-ISCED-2011", "UN-ISCED-F-2013",
            "US-ONET-31.1", "EU-ESCO-1.2"
        ).forEach { assertTrue("缺少体系 $it", s.contains(it)) }
        assertTrue(s.contains("authority_anchor"))
        assertTrue(s.contains("authority_map"))
        assertTrue(s.contains("duplicate_group"))
    }

    @Test
    fun `教育等级覆盖幼儿园到博士且不写死任何单一学段`() {
        val s = indexSource()
        assertTrue(s.contains("UN-ISCED-2011"))
        assertTrue(s.contains("eduStages()"))
        assertTrue(s.contains("0-8"))
        assertFalse("不得把学段写死为某一级", s.contains("LIMIT 1"))
    }

    @Test
    fun `锚点索引由应用启动挂载且失败静默降级`() {
        val app = File(repoRoot(), "app/src/main/java/com/shadow/allthings/core/ShadowApp.kt").readText()
        assertTrue(app.contains("AuthorityAnchorIndex.attach"))
        assertTrue(app.contains("ErrorCenter.runCatching(\"ShadowApp\")"))
        val s = indexSource()
        assertTrue(s.contains("getOrDefault(emptyList())"))
        assertTrue(s.contains("SystemMirror.open"))
    }

    @Test
    fun `锚点归类不删除真实知识只做去重标记`() {
        val s = indexSource()
        assertTrue(s.contains("不删除真实内容"))
        assertTrue(s.contains("duplicateCount"))
        assertFalse("只读锚点索引不得执行写操作", s.contains("INSERT ") || s.contains("DELETE "))
    }

    @Test
    fun `镜像清单登记官方锚点整合统计`() {
        val m = File(repoRoot(), "app/src/main/assets/system_mirror_manifest.json").readText()
        listOf("authority_systems", "authority_anchors", "authority_tasks", "authority_maps", "duplicate_marked")
            .forEach { assertTrue("manifest 缺少 $it", m.contains(it)) }
        assertEquals(7, Regex("\"authority_systems\":\\s*(\\d+)").find(m)?.groupValues?.get(1)?.toInt())
    }
}
