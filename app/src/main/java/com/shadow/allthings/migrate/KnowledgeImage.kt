package com.shadow.allthings.migrate

import com.shadow.allthings.core.Redactor
import com.shadow.allthings.data.AuthorityPolicy
import com.shadow.allthings.data.KnowledgeEntry
import com.shadow.allthings.data.KnowledgeLibrary
import com.shadow.allthings.data.KnowledgeStage
import com.shadow.allthings.data.OecdTaxonomy
import com.shadow.allthings.data.SkillCard
import com.shadow.allthings.security.SkillScanner
import org.json.JSONArray
import org.json.JSONObject

/**
 * 便携知识镜像（Knowledge Image）：把精选技能卡 + 知识库子集打成一个带摘要签名的加密包。
 *
 * 与 SoulMigrator 的区别：SoulMigrator 搬的是"整个灵魂"（全库），
 * 这里搬的是"一个技能包"，可以只挑 20 张卡发给别人，体积小、可校验、可离线。
 *
 * 2.1.1 加固（P1-15 / P2-20）：
 *  · 解包时先校验 header 的 VERSION，版本不符直接拒绝；
 *  · 每条技能入库前强制过 [SkillScanner]（BLOCK 级直接丢弃，绝不进技能库）；
 *  · 每条知识入库前强制过 [Redactor] 脱敏 + [AuthorityPolicy] 权威白名单硬校验；
 *  · stage / source / verified / authorityChecked / subTags / avgMs 等元数据完整保留；
 *  · 非法 library 显式报错（不再静默回落到 PROGRAMMING）。
 */
object KnowledgeImage {

    private const val MAGIC = "SHADOW_IMAGE1"
    const val VERSION = 1

    data class Manifest(
        val version: Int,
        val createdAt: Long,
        val skillCount: Int,
        val knowledgeCount: Int,
        val digest: String
    )

    data class Payload(val manifest: Manifest, val skills: List<SkillCard>, val knowledge: List<KnowledgeEntry>)

    /** 组装明文 JSON（便于先给用户看内容再加密）。 */
    fun build(skills: List<SkillCard>, knowledge: List<KnowledgeEntry>): String {
        val root = JSONObject()
        root.put("version", VERSION)
        root.put("createdAt", System.currentTimeMillis())
        val s = JSONArray()
        skills.forEach { card ->
            s.put(
                JSONObject()
                    .put("name", card.name)
                    .put("goal", card.goal)
                    .put("keywords", JSONArray(card.keywords))
                    .put("steps", card.steps)
                    .put("success", card.successCount)
                    .put("fail", card.failCount)
                    .put("avgMs", card.avgMs)
            )
        }
        val k = JSONArray()
        knowledge.forEach { e ->
            k.put(
                JSONObject()
                    .put("library", e.library.name)
                    .put("title", e.title)
                    .put("stage", e.stage.index)
                    .put("body", e.content)
                    .put("tags", e.tags.joinToString(","))
                    .put("subTags", e.subTags.joinToString(","))
                    .put("source", e.source)
                    .put("verified", e.verified)
                    .put("authorityChecked", e.authorityChecked)
            )
        }
        root.put("skills", s)
        root.put("knowledge", k)
        return root.toString()
    }

    /** 加密 + 摘要。口令派生密钥，换设备也能解。 */
    fun seal(plain: String, passphrase: String): ByteArray {
        val body = SoulMigrator.seal(plain, passphrase)
        val digest = SoulMigrator.digest(plain.toByteArray())
        val header = "$MAGIC|$VERSION|$digest|".toByteArray()
        return header + body
    }

    /**
     * 解开并校验摘要；任何不符返回 null（不抛异常，调用方据 null 提示"包损坏或被改过"）。
     * 2.1.1：header VERSION 不符同样返回 null，防止旧版本包绕过新校验。
     */
    fun open(bytes: ByteArray, passphrase: String): Payload? = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("KnowledgeImage") {
        val text = String(bytes, Charsets.ISO_8859_1)
        val parts = text.split('|', limit = 4)
        if (parts.size < 4 || parts[0] != MAGIC) return null
        // P2-20：header 版本硬校验
        val headerVersion = parts[1].toIntOrNull() ?: return null
        if (headerVersion != VERSION) {
            com.shadow.allthings.diagnostics.ErrorCenter.recordMessage(
                "KnowledgeImage", "open", "镜像版本不兼容：$headerVersion != $VERSION"
            )
            return null
        }
        val digest = parts[2]
        val bodyStart = (parts[0].length + parts[1].length + parts[2].length + 3)
        val body = bytes.copyOfRange(bodyStart, bytes.size)
        val plain = SoulMigrator.open(body, passphrase)
        if (SoulMigrator.digest(plain.toByteArray()) != digest) return null
        parse(plain, digest)
    }.getOrNull()

    private fun parse(plain: String, digest: String): Payload {
        val root = JSONObject(plain)
        val declared = root.optInt("version", VERSION)
        if (declared != VERSION) {
            throw IllegalArgumentException("镜像内版本号不兼容：$declared != $VERSION")
        }
        val skills = ArrayList<SkillCard>()
        val s = root.optJSONArray("skills") ?: JSONArray()
        for (i in 0 until s.length()) {
            val o = s.getJSONObject(i)
            val kw = o.optJSONArray("keywords")
            val keywords = ArrayList<String>()
            if (kw != null) for (j in 0 until kw.length()) keywords.add(kw.getString(j))
            val name = o.optString("name")
            val goal = o.optString("goal")
            val steps = o.optString("steps")
            // P1-15：解包即扫描，BLOCK 级技能直接丢弃，不进技能库
            if (SkillScanner.scan(name, goal, steps).blocked) continue
            skills.add(
                SkillCard(
                    id = 0L,
                    name = name,
                    goal = goal,
                    keywords = keywords,
                    steps = steps,
                    successCount = o.optInt("success"),
                    failCount = o.optInt("fail"),
                    avgMs = o.optLong("avgMs"),
                    createdAt = System.currentTimeMillis(),
                    lastUsed = 0L
                )
            )
        }
        val knowledge = ArrayList<KnowledgeEntry>()
        val k = root.optJSONArray("knowledge") ?: JSONArray()
        for (i in 0 until k.length()) {
            val o = k.getJSONObject(i)
            // P2-20：非法 library 显式报错，绝不静默回落
            val library = KnowledgeLibrary.valueOf(o.optString("library"))
            val subTags = o.optString("subTags").split(',').filter { it.isNotBlank() }
            val source = o.optString("source")
            // P1-15：正文脱敏 + 权威白名单硬校验（高敏条目非官方来源一律降级为不可信）
            val body = Redactor.redact(o.optString("body"))
            val sensitive = OecdTaxonomy.needsAuthority(library, subTags)
            val authorityOk = !sensitive || AuthorityPolicy.isOfficialSource(source)
            knowledge.add(
                KnowledgeEntry(
                    id = 0L,
                    library = library,
                    title = Redactor.redact(o.optString("title")),
                    stage = KnowledgeStage.of(o.optInt("stage", 1)),
                    tags = o.optString("tags").split(',').filter { it.isNotBlank() },
                    content = body,
                    subTags = subTags,
                    source = source,
                    verified = o.optBoolean("verified") && !AuthorityPolicy.isNonAuthoritativeCorpus(source),
                    authorityChecked = authorityOk && o.optBoolean("authorityChecked")
                )
            )
        }
        return Payload(
            Manifest(
                version = declared,
                createdAt = root.optLong("createdAt"),
                skillCount = skills.size,
                knowledgeCount = knowledge.size,
                digest = digest
            ),
            skills, knowledge
        )
    }
}
