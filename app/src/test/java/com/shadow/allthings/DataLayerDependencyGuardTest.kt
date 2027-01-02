package com.shadow.allthings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 批次 F4：data 层已下沉为独立模块 `:core:data`（20 个源文件，包名保持 com.shadow.allthings.data）。
 * 守卫三件事：
 * 1) 物理归属 core:data，不得回流 app 模块；
 * 2) 源码只允许引用 core 层公共类（core:common / core:model），不得反向引用 app 层任何类或 AppGraph；
 * 3) 数据层与 app 的契约（能力卡、数据库口令、版本号、自愈回调、战绩/晋升信号）全部走依赖倒置信号。
 */
class DataLayerDependencyGuardTest {

    private fun repoRoot(): File {
        var d = File("").absoluteFile
        while (!File(d, "settings.gradle.kts").isFile && d.parentFile != null) d = d.parentFile!!
        return d
    }

    private fun read(rel: String): String = File(repoRoot(), rel).readText(Charsets.UTF_8)

    private fun dataDir(): File = File(repoRoot(), "core/data/src/main/kotlin/com/shadow/allthings/data")

    private fun dataFile(name: String): String =
        read("core/data/src/main/kotlin/com/shadow/allthings/data/$name")

    /** core 层公共类白名单（物理位于 core:common / core:model / core:data 自身）。 */
    private val allowedCoreRefs = listOf(
        "com.shadow.allthings.data",
        "com.shadow.allthings.core.CapabilityGate",
        "com.shadow.allthings.core.EphemeralScratchpad",
        "com.shadow.allthings.core.HeavyWork",
        "com.shadow.allthings.core.StoragePolicy",
        "com.shadow.allthings.core.StoreKind",
        "com.shadow.allthings.core.StoreDecision",
        "com.shadow.allthings.diagnostics.ErrorCenter",
        "com.shadow.allthings.diagnostics.TraceLog",
        "com.shadow.allthings.security.LanOnlyPolicy",
        "com.shadow.allthings.security.SkillScanner",
        "com.shadow.allthings.automation.ActionCodec",
    )

    @Test
    fun `core data 模块已注册且只依赖 core 层模块`() {
        val settings = read("settings.gradle.kts")
        assertTrue("必须注册 :core:data", settings.contains("include(\":core:data\")"))
        val app = read("app/build.gradle.kts")
        assertTrue("app 必须依赖 :core:data", app.contains("implementation(project(\":core:data\"))"))
        val data = read("core/data/build.gradle.kts")
        assertTrue("core:data 必须走 shadow.android.library.nocompose", data.contains("id(\"shadow.android.library.nocompose\")"))
        assertFalse("core:data 不得反向依赖 app", data.contains("project(\":app\")"))
        assertFalse("core:data 不得依赖 feature", data.contains("project(\":feature:"))
        val projects = Regex("project\\(\"(:[^\"]+)\"\\)").findAll(data).map { it.groupValues[1] }.toSet()
        assertTrue(
            "core:data 只允许依赖 :core:model / :core:common，实际 $projects",
            projects.isNotEmpty() && projects.all { it == ":core:model" || it == ":core:common" }
        )
        assertTrue("core:data 必须依赖 :core:model", projects.contains(":core:model"))
    }

    @Test
    fun `data 源文件物理归属 core data 且不得回流 app`() {
        val root = repoRoot()
        val appData = File(root, "app/src/main/java/com/shadow/allthings/data")
        val leaked = appData.listFiles { f -> f.extension == "kt" }.orEmpty().map { it.name }
        assertTrue("以下 data 源文件仍回流在 app 模块：$leaked", leaked.isEmpty())
        for (f in listOf(
            "ShadowDb.kt", "SkillDex.kt", "KnowledgeRepository.kt", "SeedSkills.kt",
            "SystemMirror.kt", "ChatbookRepository.kt", "SkillWebFetcher.kt", "PromotedHit.kt"
        )) {
            assertTrue("$f 必须物理位于 core:data", File(dataDir(), f).isFile)
        }
    }

    @Test
    fun `core data 源码不得引用 AppGraph`() {
        val offenders = dataDir().listFiles { f -> f.extension == "kt" }
            .orEmpty()
            .filter { it.readText(Charsets.UTF_8).contains("AppGraph") }
            .map { it.name }
        assertTrue("以下 core:data 源文件仍反向引用 AppGraph：$offenders", offenders.isEmpty())
    }

    @Test
    fun `core data 源码只允许引用 core 层公共类`() {
        val pattern = Regex("com\\.shadow\\.allthings\\.[A-Za-z0-9_.]*")
        val offenders = mutableListOf<String>()
        dataDir().listFiles { f -> f.extension == "kt" }.orEmpty().forEach { f ->
            pattern.findAll(f.readText(Charsets.UTF_8)).forEach { m ->
                val ref = m.value.trimEnd('.')
                if (ref == "com.shadow.allthings") return@forEach
                val allowed = allowedCoreRefs.any { ref == it || ref.startsWith("$it.") }
                if (!allowed) offenders += "${f.name}: $ref"
            }
        }
        assertTrue("core:data 引用了 app 层类（必须走 core 层或依赖倒置信号）：$offenders", offenders.isEmpty())
    }

    @Test
    fun `数据库自愈改为装配层回调注入`() {
        val db = dataFile("ShadowDb.kt")
        assertTrue("必须接收关旧句柄回调", db.contains("closeCurrent: (() -> Unit)? = null"))
        assertTrue("必须接收回填回调", db.contains("onReopened: ((ShadowDb) -> Unit)? = null"))
        assertTrue("必须真正调用关旧句柄回调", db.contains("runCatching { closeCurrent?.invoke() }"))
        assertTrue("必须调用回填回调", db.contains("onReopened?.invoke(fresh)"))
        val call = read("app/src/main/java/com/shadow/allthings/diagnostics/SelfAuditAndHealEngine.kt")
        val closeLine = "closeCurrent = { runCatching { " + "runtime.db.close() } }"
        assertTrue("调用点必须传入关旧句柄回调", call.contains(closeLine))
        assertTrue("调用点必须传入回填回调", call.contains("onReopened = { runtime.replaceDb(it) }"))
    }

    @Test
    fun `数据库口令走 DbVault 契约而非 app 的 KeystoreVault`() {
        val db = dataFile("ShadowDb.kt")
        assertTrue("ShadowDb 必须接收 DbVault 契约", db.contains("vault: DbVault"))
        assertFalse("ShadowDb 不得再引用 KeystoreVault", db.contains("KeystoreVault"))
        val vault = dataFile("DbVault.kt")
        assertTrue("必须定义 DbVault 接口", vault.contains("interface DbVault"))
        assertTrue("DbVault 必须提供口令读取", vault.contains("fun dbPassphrase(): String"))
        assertTrue("DbVault 必须提供口令重置", vault.contains("fun resetDbPassphrase()"))
        val appVault = read("app/src/main/java/com/shadow/allthings/core/KeystoreVault.kt")
        assertTrue("app 的 KeystoreVault 必须实现 DbVault", appVault.contains(": com.shadow.allthings.data.DbVault"))
        assertTrue("KeystoreVault 必须覆写数据库口令方法", appVault.contains("override fun dbPassphrase()"))
        assertTrue("KeystoreVault 必须覆写口令重置方法", appVault.contains("override fun resetDbPassphrase()"))
    }

    @Test
    fun `版本号与能力卡走依赖倒置信号而非 app 静态类`() {
        val mirror = dataFile("SystemMirror.kt")
        assertFalse("SystemMirror 不得再读 app BuildConfig", mirror.contains("com.shadow.allthings.BuildConfig"))
        assertTrue("SystemMirror 必须读 DataEnv.versionCode", mirror.contains("DataEnv.versionCode"))
        val env = dataFile("DataEnv.kt")
        assertTrue("必须定义 DataEnv 版本号信号", env.contains("var versionCode: Int"))
        val app = read("app/src/main/java/com/shadow/allthings/core/ShadowApp.kt") +
            read("app/src/main/java/com/shadow/allthings/core/ShadowRuntime.kt")
        assertTrue(
            "装配层必须在启动最早阶段注入 DataEnv.versionCode",
            app.contains("com.shadow.allthings.data.DataEnv.versionCode = com.shadow.allthings.BuildConfig.VERSION_CODE")
        )
        assertTrue("数据层必须通过 CapabilityGate 判能力卡", dataFile("SkillDex.kt").contains("CapabilityGate.isOn"))
        assertTrue("SkillWebFetcher 必须通过 CapabilityGate 判能力卡", dataFile("SkillWebFetcher.kt").contains("CapabilityGate.isOn"))
        assertTrue(
            "装配层必须把 CapabilityGate 接回 CapabilityGuard",
            app.contains("CapabilityGate.check = { id, defaultOn -> CapabilityGuard.isOn(id, defaultOn) }")
        )
        val gate = read("core/common/src/main/kotlin/com/shadow/allthings/core/CapabilityGate.kt")
        assertTrue("core:common 必须定义 CapabilityGate 信号", gate.contains("object CapabilityGate") && gate.contains("var check:"))
    }

    @Test
    fun `预置技能包版本存储走 SeedVersionStore 接口`() {
        val seed = dataFile("SeedSkills.kt")
        assertTrue("SeedSkills 不得再依赖 app 的 SettingsStore", !seed.contains("SettingsStore"))
        assertTrue("必须定义 SeedVersionStore 接口", seed.contains("interface SeedVersionStore"))
        assertTrue("SeedSkills 必须消费 SeedVersionStore", seed.contains("settings: SeedVersionStore"))
        val settings = read("app/src/main/java/com/shadow/allthings/core/SettingsStore.kt")
        assertTrue("SettingsStore 必须实现 SeedVersionStore", settings.contains("SeedVersionStore"))
        assertTrue("seedSkillsVersion 必须为接口实现", settings.contains("override var seedSkillsVersion: Int"))
        val chatbook = dataFile("ChatbookRepository.kt")
        assertFalse("ChatbookRepository 不得依赖 SettingsStore", chatbook.contains("SettingsStore"))
    }

    @Test
    fun `技能战绩与晋升知识检索改为依赖倒置信号`() {
        val dex = dataFile("SkillDex.kt")
        assertTrue("SkillDex 必须定义战绩信号接口", dex.contains("interface DexRankSignal"))
        assertTrue("SkillDex 必须暴露可注入信号", dex.contains("var rankSignal: DexRankSignal? = null"))
        val kb = dataFile("KnowledgeRepository.kt")
        assertTrue("KnowledgeRepository 必须暴露可注入晋升源", kb.contains("var promotedSource: ((String, Int) -> List<PromotedHit>)? = null"))
        val fetcher = dataFile("SkillWebFetcher.kt")
        assertTrue("SkillWebFetcher 必须暴露可注入私有模式开关", fetcher.contains("var privateMode: () -> Boolean = { false }"))
        val hit = dataFile("PromotedHit.kt")
        assertTrue("PromotedHit 必须是不可变 data class", hit.contains("data class PromotedHit("))
    }

    @Test
    fun `装配层必须完成 data 层信号注入`() {
        val app = read("app/src/main/java/com/shadow/allthings/core/ShadowApp.kt") +
            read("app/src/main/java/com/shadow/allthings/core/ShadowRuntime.kt")
        assertTrue("必须注入 SkillDex 战绩信号", app.contains("dex.rankSignal = object : com.shadow.allthings.data.SkillDex.DexRankSignal"))
        assertTrue("必须注入晋升检索源", app.contains("knowledge.promotedSource = { q: String, lim: Int ->"))
        assertTrue("必须注入私有模式开关", app.contains("com.shadow.allthings.data.SkillWebFetcher.privateMode = { ready && settings.privateMode }"))
    }
}
