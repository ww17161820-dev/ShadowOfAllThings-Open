package com.shadow.allthings

import com.shadow.allthings.automation.MobileCommandTranspiler
import com.shadow.allthings.automation.SkillEngine
import com.shadow.allthings.automation.SkillRunEngine
import com.shadow.allthings.automation.SkillRunPlan
import com.shadow.allthings.automation.VirtualLinuxSandbox
import com.shadow.allthings.life.LifeMemoryStore
import com.shadow.allthings.life.MemoryLayer
import com.shadow.allthings.omni.DurableRunJournal
import com.shadow.allthings.omni.JournalRunStatus
import com.shadow.allthings.omni.JournalStep
import com.shadow.allthings.omni.JournalStepStatus
import com.shadow.allthings.omni.MemoryControl
import com.shadow.allthings.omni.MemoryLifecycle
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import java.nio.file.Files

/**
 * v5.1.3（50103）纯 JVM 回归：
 * 本地虚拟 Linux 工作区真实执行 / 多引擎执行计划 / 记忆 TTL 真实写入 / 断点续跑账本。
 * 全部不依赖 Android 运行时，可在任何 JDK 17 上直接跑。
 */
class Ultimate5130Test {

    private lateinit var root: java.io.File
    private lateinit var sandbox: VirtualLinuxSandbox

    @Before
    fun setUp() {
        root = Files.createTempDirectory("shadow-vlinux-").toFile()
        sandbox = VirtualLinuxSandbox(root)
        MemoryControl.resetForTest()
        DurableRunJournal.resetForTest()
        MemoryLifecycle.resetForTest()
    }

    @After
    fun tearDown() {
        DurableRunJournal.resetForTest()
        MemoryControl.resetForTest()
        root.deleteRecursively()
    }

    // ---------------- 1. 本地虚拟 Linux 工作区 ----------------

    @Test
    fun `沙箱预置示例文件并真实列出目录`() {
        val prepared = sandbox.prepare()
        assertTrue(prepared.contains("示例文件"))
        assertTrue(java.io.File(root, "notes.txt").isFile)
        assertTrue(java.io.File(root, "sample.json").isFile)
        val ls = sandbox.run("ls -l")
        assertTrue(ls.ok)
        assertTrue(ls.output.contains("notes.txt"))
        assertTrue(ls.output.contains("data.csv"))
    }

    @Test
    fun `重定向与管道真实生效`() {
        val echo = sandbox.run("echo hello-shadow > out.txt")
        assertTrue(echo.ok)
        assertTrue(java.io.File(root, "out.txt").readText().contains("hello-shadow"))
        val piped = sandbox.run("cat out.txt | wc -l")
        assertTrue(piped.ok)
        assertEquals("1", piped.output.trim())
    }

    @Test
    fun `文本三件套 grep sed awk 真实处理文件`() {
        val grep = sandbox.run("grep 你好 notes.txt")
        assertTrue(grep.ok)
        assertTrue(grep.output.contains("你好"))
        val sed = sandbox.run("sed s/你好/您好/g notes.txt")
        assertTrue(sed.ok)
        assertTrue(sed.output.contains("您好"))
        val awk = sandbox.run("awk -F, {print \$1} data.csv")
        assertTrue(awk.ok)
        assertTrue(awk.output.contains("alpha"))
    }

    @Test
    fun `排序去重统计与哈希都是真算的`() {
        val sort = sandbox.run("sort -r data.csv | head -n 2")
        assertTrue(sort.ok)
        assertTrue(sort.output.contains("gamma") || sort.output.contains("beta"))
        val uniq = sandbox.run("uniq -c data.csv")
        assertTrue(uniq.ok)
        val sha = sandbox.run("sha256sum notes.txt")
        assertTrue(sha.ok)
        assertTrue(sha.output.contains("notes.txt"))
        // 与 JDK 自己算的哈希逐字符对账，杜绝“假回显”
        val expected = java.security.MessageDigest.getInstance("SHA-256")
            .digest(java.io.File(root, "notes.txt").readBytes())
            .joinToString("") { "%02x".format(it) }
        assertTrue(sha.output.contains(expected))
        val b64 = sandbox.run("base64 notes.txt")
        assertTrue(b64.ok)
        val decoded = sandbox.run("base64 -d notes.txt")
        assertTrue(decoded.ok)
    }

    @Test
    fun `tar 与 zip 归档可创建并解包`() {
        val tar = sandbox.run("tar -cf notes.tar notes.txt")
        assertTrue(tar.ok)
        assertTrue(java.io.File(root, "notes.tar").length() > 0)
        java.io.File(root, "notes.txt").delete()
        val untar = sandbox.run("tar -xf notes.tar")
        assertTrue(untar.ok)
        assertTrue(java.io.File(root, "notes.txt").isFile)
        val zip = sandbox.run("zip pack.zip notes.txt data.csv")
        assertTrue(zip.ok)
        java.io.File(root, "notes.txt").delete()
        val unzip = sandbox.run("unzip pack.zip")
        assertTrue(unzip.ok)
        assertTrue(java.io.File(root, "notes.txt").isFile)
    }

    @Test
    fun `绝对路径与目录逃逸被沙箱拒绝`() {
        val escape = sandbox.run("cat /etc/hostname")
        assertFalse(escape.ok)
        assertTrue(escape.output.contains("沙箱拒绝"))
        val dots = sandbox.run("cat ../../secret.txt")
        assertFalse(dots.ok)
        assertTrue(dots.output.contains("沙箱拒绝"))
        val unknown = sandbox.run("nmap 127.0.0.1")
        assertFalse(unknown.ok)
        assertTrue(unknown.output.contains("未在本地沙箱实现"))
    }

    // ---------------- 2. 多引擎执行计划 ----------------

    @Test
    fun `技能卡按引擎分类不再只有网址白名单`() {
        val shell = MobileCommandTranspiler.plan("先用 ls -l 看目录，再 grep 你好 notes.txt")
        assertTrue(shell is SkillRunPlan.Shell)
        assertEquals("转译实跑", shell.label)

        val python = MobileCommandTranspiler.plan("import math\nprint(math.sqrt(9))")
        assertTrue(python is SkillRunPlan.Python)

        val js = MobileCommandTranspiler.plan("```javascript\nconsole.log(1 + 2)\n```")
        assertTrue(js is SkillRunPlan.Js)

        val http = MobileCommandTranspiler.plan("requests.get('https://api.crossref.org/works?query=a')")
        assertTrue(http is SkillRunPlan.Http)

        val danger = MobileCommandTranspiler.plan("sudo rm -rf /system && echo done")
        assertTrue(danger is SkillRunPlan.Material)
        assertEquals("资料", danger.label)
    }

    @Test
    fun `多引擎分类覆盖率远超单网址白名单`() {
        val cards = listOf(
            "卡1" to "ls -l && grep 你好 notes.txt",
            "卡2" to "print(sum([1,2,3]))",
            "卡3" to "```js\nconsole.log('hi')\n```",
            "卡4" to "requests.get('https://api.github.com/repos/x/y')",
            "卡5" to "sudo rm -rf /"
        )
        val stats = MobileCommandTranspiler.classify(cards)
        assertEquals(5, stats.total)
        assertEquals(4, stats.runnable)
        assertEquals(1, stats.material)
        assertTrue(stats.byEngine.size >= 3)
    }

    @Test
    fun `沙箱执行器返回真实回执而非假成功`() {
        val ok = SkillRunEngine.runShell("echo shadow", sandbox)
        assertTrue(ok.ok)
        assertEquals(SkillEngine.SHELL, ok.engine)
        assertTrue(ok.output.contains("shadow"))
        val bad = SkillRunEngine.runShell("cat 不存在的文件.txt", sandbox)
        assertFalse(bad.ok)
        assertTrue(bad.output.contains("沙箱拒绝") || bad.output.contains("不存在"))
    }

    // ---------------- 3. 记忆 TTL 真实写入路径 ----------------

    @Test
    fun `未验证候选写入即登记 TTL 而身份记忆永不过期`() {
        val store = LifeMemoryStore()
        val working = store.remember(MemoryLayer.WORKING, "临时上下文：正在查天气", source = "user", verified = false)
        assertNotNull(working)
        assertNotNull(MemoryControl.ttlOf("life:${working!!.id}"))

        val identity = store.remember(MemoryLayer.IDENTITY, "我是李鸿，只用这一部手机", source = "user", verified = true)
        assertNotNull(identity)
        assertNull(MemoryControl.ttlOf("life:${identity!!.id}"))

        val verifiedWorking = store.remember(MemoryLayer.WORKING, "已确认：明天九点开会", source = "user", verified = true)
        assertNotNull(verifiedWorking)
        assertNull(MemoryControl.ttlOf("life:${verifiedWorking!!.id}"))
    }

    @Test
    fun `TTL 到期后生命周期清扫真实删除并清掉登记`() {
        val store = LifeMemoryStore()
        val rec = store.remember(
            MemoryLayer.WORKING, "候选记忆：待验证", source = "screen", verified = false,
            now = 1_000L, ttlMillis = 5_000L
        )
        assertNotNull(rec)
        val report = MemoryLifecycle.sweep(store, now = 10_000L)
        assertEquals(1, report.purged)
        assertTrue(store.all().isEmpty())
        assertNull(MemoryControl.ttlOf("life:${rec!!.id}"))
    }

    @Test
    fun `记忆面板可查来源置信度最后使用并支持一键遗忘与删改`() {
        val store = LifeMemoryStore()
        val rec = store.remember(MemoryLayer.EPISODIC, "明天提醒我交电费", source = "user", verified = true)!!
        val line = store.all().first().panelLine()
        assertTrue(line.contains("来源=user"))
        assertTrue(line.contains("置信度="))
        assertTrue(line.contains("最后使用="))

        assertTrue(store.updateContent(rec.id, "明天提醒我交水费"))
        assertEquals("明天提醒我交水费", store.all().first().content)

        assertTrue(MemoryLifecycle.forget(store, rec.id))
        assertTrue(store.all().isEmpty())
    }

    // ---------------- 4. 断点续跑账本 ----------------

    @Test
    fun `运行账本保存步骤正文并给出续跑下标`() {
        val steps = """
            [{"type":"TAP_TEXT","target":"WLAN"},{"type":"TAP_TEXT","target":"保存"}]
        """.trimIndent()
        val record = DurableRunJournal.start(goal = "打开 WLAN 并保存", source = "action_chain", payload = steps)
        assertEquals(steps, record.payload)

        DurableRunJournal.recordStep(
            record.runId,
            JournalStep(index = 0, title = "TAP_TEXT WLAN", status = JournalStepStatus.DONE, accepted = true)
        )
        DurableRunJournal.recordStep(
            record.runId,
            JournalStep(index = 1, title = "TAP_TEXT 保存", status = JournalStepStatus.RUNNING)
        )
        assertEquals(setOf(0), DurableRunJournal.resumeIndexes(record.runId))
        val active = DurableRunJournal.active().filter { it.payload.isNotBlank() }
        assertEquals(1, active.size)

        DurableRunJournal.updateStatus(record.runId, JournalRunStatus.FAILED, error = "进程被杀")
        val reloaded = DurableRunJournal.get(record.runId)
        assertEquals(JournalRunStatus.FAILED, reloaded?.status)
        assertEquals(steps, reloaded?.payload)
    }

    @Test
    fun `生命周期默认 TTL 策略只对未验证候选生效`() {
        assertNull(MemoryLifecycle.defaultTtlFor(MemoryLayer.IDENTITY, false))
        assertNull(MemoryLifecycle.defaultTtlFor(MemoryLayer.SEMANTIC, true))
        assertNotNull(MemoryLifecycle.defaultTtlFor(MemoryLayer.WORKING, false))
        assertNotNull(MemoryLifecycle.defaultTtlFor(MemoryLayer.EPISODIC, false))
    }
}
