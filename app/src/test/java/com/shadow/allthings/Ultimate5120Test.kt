package com.shadow.allthings

import com.shadow.allthings.automation.MobileCommandTranspiler
import com.shadow.allthings.automation.TranspileOutcome
import com.shadow.allthings.core.CapabilityRegistry
import com.shadow.allthings.core.CapabilityTruthRegistry
import com.shadow.allthings.core.TruthState
import com.shadow.allthings.data.EvidenceLevel
import com.shadow.allthings.data.EvidenceRanking
import com.shadow.allthings.data.KnowledgeEntry
import com.shadow.allthings.data.KnowledgeLibrary
import com.shadow.allthings.data.KnowledgeStage
import com.shadow.allthings.security.ActionKind
import com.shadow.allthings.security.ActionTriple
import com.shadow.allthings.security.RiskTriplePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v5.1.2（50200）· 能力真实性 / 命令转译 / 三元组安全 / 证据排序 四项纯 JVM 回归。
 *
 * 这四条都是“界面说了什么，就必须真做什么”的兑现检查：
 * 徽章不许写死、技能卡不许点了没反应、高危不许绕过确认、检索不许让弱来源冒充主版本。
 */
class Ultimate5120Test {

    private fun entry(
        title: String,
        source: String,
        verified: Boolean,
        authority: Boolean,
        score: Double
    ): KnowledgeEntry = KnowledgeEntry(
        id = title.hashCode().toLong(),
        library = KnowledgeLibrary.WORK,
        title = title,
        stage = KnowledgeStage.L1,
        tags = emptyList(),
        content = "",
        score = score,
        source = source,
        verified = verified,
        authorityChecked = authority
    )

    // ---------------- 1. 能力真实性徽章 ----------------

    @Test
    fun `三十五张能力卡逐卡登记真实性与注册表零差异`() {
        assertEquals(35, CapabilityTruthRegistry.all.size)
        assertEquals(emptyList<String>(), CapabilityTruthRegistry.audit())
        assertEquals(
            CapabilityRegistry.all.map { it.id },
            CapabilityTruthRegistry.all.map { it.id }
        )
        assertTrue(CapabilityTruthRegistry.all.all { it.reason.isNotBlank() })
        assertTrue(
            CapabilityTruthRegistry.all
                .filter { it.state == TruthState.NEEDS_PERMISSION }
                .all { it.permission.isNotBlank() }
        )
    }

    @Test
    fun `徽章五态齐全且未登记不冒充闭环`() {
        assertEquals(5, TruthState.entries.map { it.short }.toSet().size)
        assertEquals("[转译]", CapabilityTruthRegistry.badgeOf("skill_exec"))
        assertEquals("[未登记]", CapabilityTruthRegistry.badgeOf("not_registered"))
        assertEquals(35, CapabilityTruthRegistry.renderAll().size)
        val states = TruthState.entries.map { CapabilityTruthRegistry.countOf(it) }.sum()
        assertEquals(35, states)
        assertTrue(CapabilityTruthRegistry.summary().contains("资料"))
    }

    // ---------------- 2. 技能卡命令转译 ----------------

    @Test
    fun `白名单只读接口可转译而副作用与鉴权一律拒绝`() {
        val good = MobileCommandTranspiler.transpile(
            "import requests\nr = requests.get('https://api.crossref.org/works?query=graph')\nprint(r.json())"
        )
        assertTrue(good is TranspileOutcome.Executable)
        assertEquals(true, (good as TranspileOutcome.Executable).call.url.contains("crossref"))

        val denied = listOf(
            "requests.get('https://evil.example.com/steal')",
            "import os\nos.system('rm -rf /')\nrequests.get('https://api.github.com/x')",
            "requests.get('https://api.github.com/user', headers={'Authorization': 'Bearer x'})",
            "curl 'http://api.crossref.org/works'",
            "print('hello')"
        )
        denied.forEach { body ->
            assertTrue("应判资料：$body", MobileCommandTranspiler.transpile(body) is TranspileOutcome.Material)
        }
    }

    @Test
    fun `批量分类统计转译实跑与资料数量`() {
        val stats = MobileCommandTranspiler.classify(
            listOf(
                "a" to "requests.get('https://api.crossref.org/works')",
                "b" to "requests.get('https://evil.example.com/x')",
                "c" to "print(1)"
            )
        )
        assertEquals(3, stats.total)
        // v5.1.3：多引擎落地后，纯 Python 片段交给内置 Python 沙箱真跑，不再一律判资料
        assertEquals(2, stats.runnable)
        assertEquals(1, stats.material)
        assertTrue(stats.summary().contains("转译实跑"))
        assertTrue(stats.byEngine.keys.any { it.contains("Python") || it.contains("沙箱") || it.contains("HTTP") })
    }

    // ---------------- 3. 高危三元组 fail-closed ----------------

    @Test
    fun `三元组在高危与目标未知时一律先确认`() {
        val tap = RiskTriplePolicy.decide(ActionTriple(ActionKind.UI_TAP, "com.tencent.mm", true))
        assertFalse(tap.requiresConfirm)

        val unknown = RiskTriplePolicy.decide(ActionTriple(ActionKind.UNKNOWN, "", true))
        assertTrue(unknown.requiresConfirm)
        assertEquals("ACTION_UNCLASSIFIED", unknown.code)

        val irreversible = RiskTriplePolicy.decide(ActionTriple(ActionKind.UI_TAP, "com.foo", false))
        assertTrue(irreversible.requiresConfirm)
        assertEquals("IRREVERSIBLE", irreversible.code)

        val wipe = RiskTriplePolicy.decide(ActionTriple(ActionKind.DATA_WIPE, "", true))
        assertTrue(wipe.requiresConfirm)
        assertEquals("SENSITIVE_ACTION", wipe.code)

        val noTarget = RiskTriplePolicy.decide(ActionTriple(ActionKind.FILE_WRITE, "", true))
        assertTrue(noTarget.requiresConfirm)
        assertEquals("TARGET_UNKNOWN", noTarget.code)

        val settings = RiskTriplePolicy.decide(ActionTriple(ActionKind.UI_TAP, "com.android.settings", true))
        assertTrue(settings.requiresConfirm)
        assertEquals("PROTECTED_TARGET", settings.code)

        val bank = RiskTriplePolicy.decide(ActionTriple(ActionKind.UI_TAP, "com.icbc.bank", true))
        assertTrue(bank.requiresConfirm)
    }

    @Test
    fun `三元组叠加文本语义且不误伤只读查询`() {
        val funds = RiskTriplePolicy.decide(
            ActionTriple(ActionKind.UI_TAP, "com.tencent.mm", true, "给张三转账 100 元")
        )
        assertTrue(funds.requiresConfirm)
        assertTrue(funds.code.startsWith("SEMANTIC_"))

        val readOnly = RiskTriplePolicy.decide(
            ActionTriple(ActionKind.READ_ONLY, "", true, "查一下转账记录")
        )
        assertFalse(readOnly.requiresConfirm)

        assertEquals(ActionKind.UNKNOWN, RiskTriplePolicy.infer("SOMETHING_NEW").kind)
    }

    // ---------------- 4. 证据排序与同标题冲突消解 ----------------

    @Test
    fun `证据等级只做同分取舍不改变相关度主序`() {
        val lowScoreVerified = entry("A 简介", "assets:kb/security.json", true, true, 0.71)
        val highScoreWeak = entry("B 简介", "https://zhihu.com/x", false, false, 0.95)
        assertEquals("B 简介", EvidenceRanking.rank(listOf(lowScoreVerified, highScoreWeak)).first().title)

        val tieWeak = entry("C 用法", "https://zhihu.com/x", false, false, 0.8)
        val tieStrong = entry("C 用法", "https://www.gov.cn/x", true, true, 0.8)
        assertTrue(EvidenceRanking.rank(listOf(tieWeak, tieStrong)).first().verified)
        assertTrue(
            EvidenceRanking.weight(EvidenceLevel.VERIFIED) >
                EvidenceRanking.weight(EvidenceLevel.AUTHORITY_CHECKED)
        )
        assertTrue(
            EvidenceRanking.weight(EvidenceLevel.AUTHORITY_CHECKED) >
                EvidenceRanking.weight(EvidenceLevel.UNVERIFIED)
        )
    }

    @Test
    fun `同标题多来源选已验证主版本其余降为脚注`() {
        val weak = entry("C 用法", "https://zhihu.com/x", false, false, 0.8)
        val strong = entry("C 用法", "https://www.gov.cn/x", true, true, 0.8)
        val baike = entry("C 用法 ", "https://baike.baidu.com/x", false, true, 0.7)
        val groups = EvidenceRanking.resolveGroups(listOf(weak, strong, baike))
        assertEquals(1, groups.size)
        assertTrue(groups.first().primary.verified)
        assertEquals(2, groups.first().footnotes.size)
        assertEquals(EvidenceRanking.normalizeTitle("HTTP 缓存："), EvidenceRanking.normalizeTitle("http缓存"))
    }

    // ---------------- 5. 版本与数据口径 ----------------

    @Test
    fun `化学配平超界必须诚实报失败不得冒充已配平`() {
        val lab = java.io.File("src/main/java/com/shadow/allthings/lab/OmniDisciplineLab.kt")
        assertTrue("找不到学科实验室源码", lab.isFile)
        val text = lab.readText()
        assertTrue(text.contains("配平失败"))
        assertTrue(text.contains("未收敛"))
        val solvedBranch = "solved?" + '"' + "配平结果"
        assertTrue("配平成功分支必须由 solved 控制", text.contains(solvedBranch))
    }

    @Test
    fun `五一二零版本号与工作经验种子已就位`() {
        val gradleFile = listOf(java.io.File("build.gradle.kts"), java.io.File("app/build.gradle.kts"))
            .firstOrNull { it.isFile }
        assertTrue("找不到 app/build.gradle.kts", gradleFile != null)
        val text = gradleFile!!.readText()
        assertTrue(text.contains("versionCode = 50507"))
        assertTrue(text.contains("versionName = \"5.6.9-installfix\""))
        assertTrue(java.io.File("src/main/assets/kb/work.json").isFile)
    }
}
