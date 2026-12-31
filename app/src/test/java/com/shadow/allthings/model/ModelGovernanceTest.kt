package com.shadow.allthings.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 白名单治理门禁：未登记模型、缺地址、缺哈希、超预算、重复常驻，全部必须 fail-closed。
 */
class ModelGovernanceTest {

    private val hash = "a".repeat(64)

    @Test
    fun `未登记模型一律拒绝`() {
        val decision = ModelGovernance.authorizeDownload("llama-70b", "https://example.com/w.gguf", hash)
        assertFalse(decision.allowed)
        assertEquals("MODEL_NOT_WHITELISTED", decision.code)
        assertFalse(ModelGovernance.authorizeLoad("llama-70b", true, 0).allowed)
    }

    @Test
    fun `缺地址或缺哈希拒绝下载`() {
        val noUrl = ModelGovernance.authorizeDownload(ModelGovernance.qwen06b.id, "", hash)
        assertEquals("URL_MISSING", noUrl.code)
        val noHash = ModelGovernance.authorizeDownload(ModelGovernance.qwen06b.id, "https://example.com/w.gguf", "")
        assertEquals("HASH_NOT_PINNED", noHash.code)
        val shortHash = ModelGovernance.authorizeDownload(ModelGovernance.qwen06b.id, "https://example.com/w.gguf", "abc123")
        assertEquals("HASH_NOT_PINNED", shortHash.code)
        val badUrl = ModelGovernance.authorizeDownload(ModelGovernance.qwen06b.id, "ftp://example.com/w.gguf", hash)
        assertEquals("URL_INVALID", badUrl.code)
    }

    @Test
    fun `白名单加地址加哈希才放行下载`() {
        val decision = ModelGovernance.authorizeDownload(ModelGovernance.qwen06b.id, "https://example.com/w.gguf", hash)
        assertTrue(decision.reason, decision.allowed)
        assertEquals(ModelGovernance.qwen06b.id, decision.spec?.id)
    }

    @Test
    fun `加载门禁覆盖权重缺失与重型模型重复常驻`() {
        assertEquals("WEIGHT_MISSING", ModelGovernance.authorizeLoad(ModelGovernance.qwen06b.id, false, 0).code)
        assertEquals("HEAVY_MODEL_BUSY", ModelGovernance.authorizeLoad(ModelGovernance.qwen06b.id, true, 620).code)
        assertTrue(ModelGovernance.authorizeLoad(ModelGovernance.qwen06b.id, true, 0).allowed)
    }

    @Test
    fun `白名单模型常驻内存都在单机预算内`() {
        assertTrue(ModelGovernance.allowlist.isNotEmpty())
        ModelGovernance.allowlist.forEach { spec ->
            assertTrue("${spec.id} 常驻 ${spec.residentMb}MB 超预算", spec.residentMb <= ModelGovernance.HEAVY_MODEL_RESIDENT_LIMIT_MB)
            assertTrue(spec.fileName.isNotBlank())
        }
        assertEquals("gguf", ModelGovernance.qwen06b.format)
        assertTrue(ModelGovernance.visionYoloNano.residentMb < 80)
    }

    @Test
    fun `推理门禁在未启用或未配置地址时回落`() {
        assertEquals("MODEL_DISABLED", ModelGovernance.authorizeInfer("http://127.0.0.1:8080", false).code)
        assertEquals("ENDPOINT_MISSING", ModelGovernance.authorizeInfer("", true).code)
        assertEquals("ENDPOINT_INVALID", ModelGovernance.authorizeInfer("127.0.0.1:8080", true).code)
        assertTrue(ModelGovernance.authorizeInfer("http://127.0.0.1:8080", true).allowed)
    }

    @Test
    fun `纯单机铁律 云端大模型端点一律拒绝`() {
        listOf(
            "https://api.openai.com/v1", "https://dashscope.aliyuncs.com/compatible-mode/v1",
            "https://generativelanguage.googleapis.com/v1beta", "http://192.168.1.9:8080",
            "https://my-llm.example.com/v1/chat/completions"
        ).forEach { url ->
            val d = ModelGovernance.authorizeInfer(url, true)
            assertFalse("$url 不应放行", d.allowed)
            assertEquals("CLOUD_MODEL_FORBIDDEN", d.code)
        }
        assertTrue(ModelGovernance.authorizeInfer("http://localhost:8080", true).allowed)
        assertTrue(ModelGovernance.authorizeInfer("http://[::1]:8080", true).allowed)
    }

    @Test
    fun `SHA256格式校验`() {
        assertTrue(ModelGovernance.isSha256(hash))
        assertTrue(ModelGovernance.isSha256("A1".repeat(32)))
        assertFalse(ModelGovernance.isSha256(""))
        assertFalse(ModelGovernance.isSha256("z".repeat(64)))
        assertFalse(ModelGovernance.isSha256("a".repeat(63)))
    }
}
