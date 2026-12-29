package com.shadow.allthings.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 安装器门禁：哈希校验、临时文件状态、未固定哈希不发网络请求。 */
class ModelInstallerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun installer(): ModelInstaller = ModelInstaller(tmp.newFolder("models"))

    @Test
    fun `SHA256与标准向量一致`() {
        val file = tmp.newFile("abc.txt")
        file.writeText("abc")
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            installer().sha256(file)
        )
    }

    @Test
    fun `状态机区分未安装与半成品`() {
        val inst = installer()
        val spec = ModelGovernance.qwen06b
        assertEquals(ModelInstaller.State.NOT_INSTALLED, inst.state(spec))
        inst.partFor(spec).writeText("partial")
        assertEquals(ModelInstaller.State.PARTIAL, inst.state(spec))
        assertEquals(0L, inst.installedBytes(spec))
        inst.partFor(spec).delete()
        inst.fileFor(spec).writeText("weights")
        assertEquals(ModelInstaller.State.READY, inst.state(spec))
        assertEquals(7L, inst.installedBytes(spec))
    }

    @Test
    fun `未固定哈希时拒绝下载且不产生文件`() {
        val inst = installer()
        val outcome = inst.download(ModelGovernance.qwen06b, "https://example.com/w.gguf", "")
        assertFalse(outcome.ok)
        assertEquals("HASH_NOT_PINNED", outcome.code)
        assertFalse(inst.fileFor(ModelGovernance.qwen06b).exists())
        assertFalse(inst.partFor(ModelGovernance.qwen06b).exists())
    }

    @Test
    fun `未登记模型拒绝下载`() {
        val outcome = installer().download(
            ModelSpec("unknown", "未知", "1B", "Q4", 100, "x.gguf", "gguf", "unknown"),
            "https://example.com/x.gguf",
            "a".repeat(64)
        )
        assertFalse(outcome.ok)
        assertEquals("MODEL_NOT_WHITELISTED", outcome.code)
    }

    @Test
    fun `事后复检能识别被篡改的权重`() {
        val inst = installer()
        val spec = ModelGovernance.qwen06b
        val file: File = inst.fileFor(spec)
        file.parentFile?.mkdirs()
        file.writeText("abc")
        val good = inst.sha256(file)
        assertTrue(inst.verify(spec, good))
        assertFalse(inst.verify(spec, "b".repeat(64)))
        assertFalse(inst.verify(spec, ""))
        assertTrue(inst.delete(spec))
        assertFalse(file.exists())
    }
}
