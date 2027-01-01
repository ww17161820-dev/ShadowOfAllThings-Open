package com.shadow.allthings.living

import com.shadow.allthings.life.LifeMemoryStore
import com.shadow.allthings.life.MemoryLayer
import com.shadow.allthings.life.MemoryRecord
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * v3.0.1 灵魂落盘：纯 JDK 二进制编解码（无第三方依赖、无外部模型），
 * 完整保存人格身份、四层记忆、生命时间线、同意账本、关怀开关与最近情绪。
 * 原子写入（临时文件 + rename），读取失败返回 null，不破坏旧文件。
 */
object SoulCodec {
    private const val MAGIC = "SHADOWSOUL3"
    private const val VERSION = 1
    private const val MAX_LIST = 100_000
    private const val MAX_STRING = 200_000

    fun encode(snapshot: SoulSnapshot): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        DataOutputStream(BufferedOutputStream(out)).use { d ->
            d.writeUTF(MAGIC)
            d.writeInt(VERSION)
            val id = snapshot.identity
            d.writeUTF(id.name); d.writeUTF(id.appName); d.writeUTF(id.role)
            d.writeUTF(id.education); d.writeUTF(id.style)
            writeList(d, id.values); d.writeLong(id.createdAt)

            val mem = snapshot.memory
            val records = mem.records
            d.writeInt(records.size)
            for (r in records) {
                d.writeLong(r.id)
                d.writeUTF(r.layer.name)
                d.writeUTF(r.content)
                d.writeUTF(r.source)
                d.writeBoolean(r.verified)
                d.writeLong(r.createdAt)
                writeList(d, r.tags.toList())
            }
            d.writeLong(mem.nextId)

            d.writeInt(snapshot.timeline.size)
            for (e in snapshot.timeline) {
                d.writeLong(e.id); d.writeLong(e.at)
                d.writeUTF(e.organ?.name ?: "")
                d.writeUTF(e.kind); d.writeUTF(e.summary); d.writeUTF(e.source)
                d.writeBoolean(e.verified)
                d.writeInt(e.payload.size)
                e.payload.forEach { (k, v) -> d.writeUTF(k); d.writeUTF(v) }
            }
            d.writeInt(snapshot.consents.size)
            for (c in snapshot.consents) {
                d.writeUTF(c.scope); d.writeBoolean(c.granted); d.writeLong(c.at); d.writeUTF(c.note)
            }
            d.writeLong(snapshot.nextEventId)
            d.writeBoolean(snapshot.careEnabled)
            d.writeLong(snapshot.lastCareAt)
            val em = snapshot.emotion
            d.writeBoolean(em != null)
            if (em != null) {
                d.writeUTF(em.label); d.writeFloat(em.valence); d.writeFloat(em.arousal)
                d.writeFloat(em.confidence); d.writeUTF(em.careHint ?: "")
            }
            d.flush()
        }
        return out.toByteArray()
    }

    fun decode(bytes: ByteArray): SoulSnapshot {
        DataInputStream(BufferedInputStream(bytes.inputStream())).use { d ->
            val magic = d.readUTF()
            require(magic == MAGIC) { "灵魂文件标识不匹配" }
            val version = d.readInt()
            require(version == VERSION) { "灵魂文件版本不支持：$version" }
            val identity = SoulIdentity(
                name = readStr(d), appName = readStr(d), role = readStr(d),
                education = readStr(d), style = readStr(d),
                values = readList(d).take(64), createdAt = d.readLong()
            )
            val count = readCount(d)
            val records = ArrayList<MemoryRecord>(count)
            repeat(count) {
                val id = d.readLong()
                val layerName = readStr(d)
                val layer = MemoryLayer.entries.firstOrNull { it.name == layerName } ?: MemoryLayer.WORKING
                val content = readStr(d)
                val source = readStr(d)
                val verified = d.readBoolean()
                val createdAt = d.readLong()
                val tags = readList(d).toSet()
                records.add(MemoryRecord(id, layer, content, source, verified, createdAt, tags))
            }
            val nextId = d.readLong()
            val tl = readCount(d)
            val timeline = ArrayList<LifeEvent>(tl)
            repeat(tl) {
                val id = d.readLong(); val at = d.readLong()
                val organName = readStr(d)
                val organ = if (organName.isBlank()) null else WorldOrgan.entries.firstOrNull { it.name == organName }
                val kind = readStr(d); val summary = readStr(d); val source = readStr(d)
                val verified = d.readBoolean()
                val pc = readCount(d)
                val payload = LinkedHashMap<String, String>(pc)
                repeat(pc) { payload[readStr(d)] = readStr(d) }
                timeline.add(LifeEvent(id, at, organ, kind, summary, source, verified, payload))
            }
            val cc = readCount(d)
            val consents = ArrayList<ConsentRecord>(cc)
            repeat(cc) {
                consents.add(ConsentRecord(readStr(d), d.readBoolean(), d.readLong(), readStr(d)))
            }
            val nextEventId = d.readLong()
            val careEnabled = d.readBoolean()
            val lastCareAt = d.readLong()
            val hasEmotion = d.readBoolean()
            val emotion = if (hasEmotion) {
                EmotionEstimate(
                    readStr(d), d.readFloat(), d.readFloat(), d.readFloat(),
                    readStr(d).ifBlank { null }
                )
            } else null
            return SoulSnapshot(
                identity = identity,
                memory = LifeMemoryStore.Snapshot(records, nextId),
                timeline = timeline,
                consents = consents,
                nextEventId = nextEventId,
                careEnabled = careEnabled,
                lastCareAt = lastCareAt,
                emotion = emotion
            )
        }
    }

    private fun writeList(d: DataOutputStream, list: List<String>) {
        d.writeInt(list.size)
        for (s in list) d.writeUTF(s)
    }

    private fun readList(d: DataInputStream): List<String> = List(readCount(d)) { readStr(d) }

    private fun readStr(d: DataInputStream): String = d.readUTF().take(MAX_STRING)

    private fun readCount(d: DataInputStream): Int {
        val n = d.readInt()
        require(n in 0..MAX_LIST) { "列表长度非法：$n" }
        return n
    }
}

/**
 * v3.1.1 自造技能卡落盘编解码：完整保存步骤/审批状态/签名/时间，
 * 重启后恢复已审批且签名有效的技能卡；签名非法卡片不会恢复为可执行状态。
 */
object SkillCodec {
    private const val MAGIC = "SHADOWSKILL3"
    private const val VERSION = 1
    private const val MAX_SKILLS = 2000
    private const val MAX_STEPS = 256

    fun encode(skills: List<SkillDraft>): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        DataOutputStream(BufferedOutputStream(out)).use { d ->
            d.writeUTF(MAGIC)
            d.writeInt(VERSION)
            val list = skills.take(MAX_SKILLS)
            d.writeInt(list.size)
            for (s in list) {
                d.writeUTF(s.id)
                d.writeUTF(s.name)
                d.writeUTF(s.description)
                d.writeUTF(s.status.name)
                d.writeUTF(s.signature)
                d.writeLong(s.createdAt)
                d.writeBoolean(s.approvedAt != null)
                if (s.approvedAt != null) d.writeLong(s.approvedAt)
                d.writeUTF(s.rejection)
                val steps = s.steps.take(MAX_STEPS)
                d.writeInt(steps.size)
                for (step in steps) {
                    d.writeUTF(step.capabilityId)
                    d.writeInt(step.params.size)
                    step.params.forEach { (k, v) -> d.writeUTF(k); d.writeUTF(v) }
                }
            }
            d.flush()
        }
        return out.toByteArray()
    }

    fun decode(bytes: ByteArray): List<SkillDraft> {
        DataInputStream(BufferedInputStream(bytes.inputStream())).use { d ->
            val magic = d.readUTF()
            require(magic == MAGIC) { "技能卡文件标识不匹配" }
            val version = d.readInt()
            require(version == VERSION) { "技能卡文件版本不支持：$version" }
            val count = d.readInt()
            require(count in 0..MAX_SKILLS) { "技能卡数量非法：$count" }
            val out = ArrayList<SkillDraft>(count)
            repeat(count) {
                val id = d.readUTF()
                val name = d.readUTF()
                val desc = d.readUTF()
                val statusName = d.readUTF()
                val status = SkillStatus.entries.firstOrNull { it.name == statusName } ?: SkillStatus.ROLLED_BACK
                val signature = d.readUTF()
                val createdAt = d.readLong()
                val hasApproved = d.readBoolean()
                val approvedAt = if (hasApproved) d.readLong() else null
                val rejection = d.readUTF()
                val stepCount = d.readInt()
                require(stepCount in 0..MAX_STEPS) { "技能步骤数量非法：$stepCount" }
                val steps = ArrayList<SkillStep>(stepCount)
                repeat(stepCount) {
                    val cap = d.readUTF()
                    val pc = d.readInt()
                    require(pc in 0..128) { "技能参数数量非法：$pc" }
                    val params = LinkedHashMap<String, String>(pc)
                    repeat(pc) { params[d.readUTF()] = d.readUTF() }
                    steps.add(SkillStep(cap, params))
                }
                out.add(
                    SkillDraft(
                        id = id, name = name, description = desc, steps = steps,
                        status = status, signature = signature, createdAt = createdAt,
                        approvedAt = approvedAt, rejection = rejection
                    )
                )
            }
            return out
        }
    }
}

/**
 * 灵魂持久化仓库：真实文件落盘 + 启动恢复 + 原子替换。
 * 默认单线程异步写入避免阻塞主线程；flush() 可同步等待落盘完成。
 * v3.1.1 起同时承载 SkillWeaver 自造技能卡（sibling 文件原子落盘与恢复）。
 */
class LivingSoulStore(
    private val file: File,
    private val async: Boolean = true
) {
    private val skillsFile = File(file.parentFile, "${file.name}.skills")
    private val exec = Executors.newSingleThreadExecutor { r ->
        Thread(r, "shadow-soul-store").apply { isDaemon = true }
    }
    @Volatile
    private var lastSavedAt = 0L
    @Volatile
    private var lastError: String? = null
    private var pending: SoulSnapshot? = null
    private var pendingSkills: List<SkillDraft>? = null

    fun load(): SoulSnapshot? {
        if (!file.isFile) return null
        return runCatching {
            val bytes = file.inputStream().use { it.readBytes() }
            SoulCodec.decode(bytes)
        }.onFailure { lastError = it.message }.getOrNull()
    }

    @Synchronized
    fun save(snapshot: SoulSnapshot): Boolean {
        return runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            FileOutputStream(tmp).use { out ->
                out.write(SoulCodec.encode(snapshot))
                out.flush()
                runCatching { out.fd.sync() }
            }
            if (file.exists()) file.delete()
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
            lastSavedAt = System.currentTimeMillis()
            lastError = null
            true
        }.onFailure { lastError = it.message }.getOrDefault(false)
    }

    fun schedule(snapshot: SoulSnapshot) {
        if (!async) { save(snapshot); return }
        synchronized(this) { pending = snapshot }
        exec.execute {
            val snap = synchronized(this) { pending.also { pending = null } } ?: return@execute
            save(snap)
        }
    }

    /** 读取已落盘的自造技能卡；文件缺失或损坏返回空列表。 */
    fun loadSkills(): List<SkillDraft> {
        if (!skillsFile.isFile) return emptyList()
        return runCatching {
            SkillCodec.decode(skillsFile.inputStream().use { it.readBytes() })
        }.onFailure { lastError = it.message }.getOrDefault(emptyList())
    }

    @Synchronized
    fun saveSkills(skills: List<SkillDraft>): Boolean {
        return runCatching {
            skillsFile.parentFile?.mkdirs()
            val tmp = File(skillsFile.parentFile, "${skillsFile.name}.tmp")
            FileOutputStream(tmp).use { out ->
                out.write(SkillCodec.encode(skills))
                out.flush()
                runCatching { out.fd.sync() }
            }
            if (skillsFile.exists()) skillsFile.delete()
            if (!tmp.renameTo(skillsFile)) {
                tmp.copyTo(skillsFile, overwrite = true)
                tmp.delete()
            }
            lastError = null
            true
        }.onFailure { lastError = it.message }.getOrDefault(false)
    }

    fun scheduleSkills(skills: List<SkillDraft>) {
        if (!async) { saveSkills(skills); return }
        synchronized(this) { pendingSkills = skills }
        exec.execute {
            val list = synchronized(this) { pendingSkills.also { pendingSkills = null } } ?: return@execute
            saveSkills(list)
        }
    }

    fun skillsPath(): String = skillsFile.absolutePath

    fun flush(timeoutMs: Long = 3000L) {
        if (!async) return
        runCatching {
            val future = exec.submit {
                val snap = synchronized(this) { pending.also { pending = null } }
                if (snap != null) save(snap)
                val skills = synchronized(this) { pendingSkills.also { pendingSkills = null } }
                if (skills != null) saveSkills(skills)
            }
            future.get(timeoutMs, TimeUnit.MILLISECONDS)
        }
    }

    fun lastSavedAt(): Long = lastSavedAt
    fun lastError(): String? = lastError
    fun path(): String = file.absolutePath
    fun close() {
        flush()
        exec.shutdown()
    }
}
