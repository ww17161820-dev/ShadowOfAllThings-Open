package com.shadow.allthings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 批次 F3/F4 前置：data 层不得反向依赖全局装配单例 `AppGraph`。
 *
 * data 包是 `:core:data` 模块的候选（4,903 行，只依赖 core:*），
 * 所有对上层服务（晋升库、锦标赛战绩、私有模式开关、数据库回填）的依赖
 * 一律改为依赖倒置回调，由 `AppGraph.init` 在装配阶段注入。
 */
class DataLayerDependencyGuardTest {

    private fun repoRoot(): File {
        var d = File("").absoluteFile
        while (!File(d, "settings.gradle.kts").isFile && d.parentFile != null) d = d.parentFile!!
        return d
    }

    private fun read(rel: String): String = File(repoRoot(), rel).readText(Charsets.UTF_8)

    private fun dataDir(): File = File(repoRoot(), "app/src/main/java/com/shadow/allthings/data")

    @Test
    fun `data 包所有源文件不得引用 AppGraph`() {
        val offenders = dataDir().listFiles { f -> f.extension == "kt" }
            .orEmpty()
            .filter { it.readText(Charsets.UTF_8).contains("AppGraph") }
            .map { it.name }
        assertTrue("以下 data 源文件仍反向引用 AppGraph：$offenders", offenders.isEmpty())
    }

    @Test
    fun `数据库自愈改为装配层回调注入`() {
        val db = read("app/src/main/java/com/shadow/allthings/data/ShadowDb.kt")
        assertTrue("必须接收关旧句柄回调", db.contains("closeCurrent: (() -> Unit)? = null"))
        assertTrue("必须接收回填回调", db.contains("onReopened: ((ShadowDb) -> Unit)? = null"))
        assertTrue("必须真正调用关旧句柄回调", db.contains("runCatching { closeCurrent?.invoke() }"))
        assertTrue("必须调用回填回调", db.contains("onReopened?.invoke(fresh)"))
        val call = read("app/src/main/java/com/shadow/allthings/diagnostics/SelfAuditAndHealEngine.kt")
        assertTrue("调用点必须传入关旧句柄回调", call.contains("closeCurrent = { runCatching { AppGraph.db.close() } }"))
        assertTrue("调用点必须传入回填回调", call.contains("onReopened = { AppGraph.db = it }"))
    }

    @Test
    fun `技能战绩与晋升知识检索改为依赖倒置信号`() {
        val dex = read("app/src/main/java/com/shadow/allthings/data/SkillDex.kt")
        assertTrue("SkillDex 必须定义战绩信号接口", dex.contains("interface DexRankSignal"))
        assertTrue("SkillDex 必须暴露可注入信号", dex.contains("var rankSignal: DexRankSignal? = null"))
        val kb = read("app/src/main/java/com/shadow/allthings/data/KnowledgeRepository.kt")
        assertTrue("KnowledgeRepository 必须暴露可注入晋升源", kb.contains("var promotedSource: ((String, Int) -> List<PromotedHit>)? = null"))
        val fetcher = read("app/src/main/java/com/shadow/allthings/data/SkillWebFetcher.kt")
        assertTrue("SkillWebFetcher 必须暴露可注入私有模式开关", fetcher.contains("var privateMode: () -> Boolean = { false }"))
        val hit = read("app/src/main/java/com/shadow/allthings/data/PromotedHit.kt")
        assertTrue("PromotedHit 必须是不可变 data class", hit.contains("data class PromotedHit("))
    }

    @Test
    fun `装配层必须完成 data 层信号注入`() {
        val app = read("app/src/main/java/com/shadow/allthings/core/ShadowApp.kt")
        assertTrue("必须注入 SkillDex 战绩信号", app.contains("dex.rankSignal = object : com.shadow.allthings.data.SkillDex.DexRankSignal"))
        assertTrue("必须注入晋升检索源", app.contains("knowledge.promotedSource = { q: String, lim: Int ->"))
        assertTrue("必须注入私有模式开关", app.contains("com.shadow.allthings.data.SkillWebFetcher.privateMode = { ready && settings.privateMode }"))
    }
}
