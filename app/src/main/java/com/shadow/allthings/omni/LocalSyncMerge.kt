package com.shadow.allthings.omni

import com.shadow.allthings.living.SoulCipher
import com.shadow.allthings.living.SoulSyncNode
import java.util.Base64

enum class SyncRecordKind(val label: String) {
    MEMORY("记忆"),
    SKILL("技能"),
    PREFERENCE("偏好"),
    SETTING("设置"),
    CUSTOM("自定义")
}

enum class SyncConflictPolicy(val label: String) {
    LAST_WRITER_WINS("时钟后写覆盖"),
    LOCAL_FIRST("本地优先"),
    REMOTE_FIRST("远端优先")
}

data class LocalSyncRecord(
    val key: String,
    val value: String,
    val kind: SyncRecordKind = SyncRecordKind.CUSTOM,
    val clock: Long = 0L,
    val deviceId: String = "local",
    val updatedAt: Long = 0L,
    val deleted: Boolean = false
) {
    fun sameContent(other: LocalSyncRecord): Boolean =
        deleted == other.deleted && (deleted || value == other.value)

    fun summary(): String = buildString {
        append(key).append(" [").append(kind.label).append("]")
        if (deleted) append(" (墓碑)") else append(" = ").append(value.take(40))
        append("｜时钟 ").append(clock).append("｜设备 ").append(deviceId)
    }
}

data class SyncConflict(
    val key: String,
    val localClock: Long,
    val remoteClock: Long,
    val localDevice: String,
    val remoteDevice: String,
    val winner: String,
    val resolution: String,
    val at: Long
) {
    fun summary(): String =
        "冲突 $key：本地($localDevice@$localClock) vs 远端($remoteDevice@$remoteClock) → $winner（$resolution）"
}

data class SyncMergeReport(
    val deviceId: String,
    val policy: SyncConflictPolicy,
    val applied: Int,
    val ignored: Int,
    val added: Int,
    val remoteWins: Int,
    val localWins: Int,
    val tombstones: Int,
    val prunedTombstones: Int,
    val conflicts: List<SyncConflict>,
    val mergedKeys: List<String>,
    val at: Long
) {
    fun summary(): String = buildString {
        append("本地合并[").append(deviceId).append("] ")
        append("应用 ").append(applied).append("｜忽略 ").append(ignored)
        append("｜新增 ").append(added)
        append("｜远端胜 ").append(remoteWins).append("｜本地胜 ").append(localWins)
        append("｜墓碑 ").append(tombstones)
        if (prunedTombstones > 0) append("｜清理墓碑 ").append(prunedTombstones)
        if (conflicts.isNotEmpty()) append("｜冲突 ").append(conflicts.size)
    }
}

data class LocalSyncSnapshot(
    val deviceId: String,
    val clock: Long,
    val records: List<LocalSyncRecord>
)

/**
 * v5.1 阶段 5：本地同步合并。
 *
 * 纯本地 Lamport 时钟 + 设备 ID 破平 + 删除墓碑的确定性合并；
 * 支持按策略处理冲突、记录冲突日志、旧墓碑清理、AES-GCM 加密增量交换与双层回环同步，
 * 并可把既有 SoulSyncNode 条目并入同一套合并账本。不依赖任何云服务。
 */
class LocalSyncMerge(
    val deviceId: String = "local",
    val policy: SyncConflictPolicy = SyncConflictPolicy.LAST_WRITER_WINS,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val tombstoneTtlMs: Long = 30L * 24 * 3600_000L
) {
    private val lock = Any()
    private val records = LinkedHashMap<String, LocalSyncRecord>()
    private val conflicts = ArrayDeque<SyncConflict>()
    private var lamport = 0L

    companion object {
        private const val MAX_CONFLICTS = 200
        private const val FIELD_SEP = "\t"
        private const val LINE_SEP = "\n"
        const val FORMAT_HEADER = "#shadow-local-sync-v1"
    }

    // ------------------------------------------------------------------ 本地写入

    fun put(
        key: String,
        value: String,
        kind: SyncRecordKind = SyncRecordKind.CUSTOM,
        at: Long = clock()
    ): LocalSyncRecord? = synchronized(lock) {
        val k = key.trim()
        if (k.isBlank()) return null
        val old = records[k]
        lamport = maxOf(lamport, old?.clock ?: 0L) + 1L
        val rec = LocalSyncRecord(
            key = k,
            value = value,
            kind = kind,
            clock = lamport,
            deviceId = deviceId,
            updatedAt = at,
            deleted = false
        )
        records[k] = rec
        rec
    }

    fun delete(key: String, at: Long = clock()): LocalSyncRecord? = synchronized(lock) {
        val k = key.trim()
        val old = records[k] ?: return null
        lamport = maxOf(lamport, old.clock) + 1L
        val tomb = LocalSyncRecord(
            key = k,
            value = "",
            kind = old.kind,
            clock = lamport,
            deviceId = deviceId,
            updatedAt = at,
            deleted = true
        )
        records[k] = tomb
        tomb
    }

    fun get(key: String): LocalSyncRecord? = synchronized(lock) {
        records[key.trim()]?.takeIf { !it.deleted }
    }

    fun value(key: String): String? = get(key)?.value

    fun records(includeTombstones: Boolean = false): List<LocalSyncRecord> = synchronized(lock) {
        records.values.filter { includeTombstones || !it.deleted }.sortedBy { it.key }
    }

    fun size(): Int = synchronized(lock) { records.values.count { !it.deleted } }

    fun tombstoneCount(): Int = synchronized(lock) { records.values.count { it.deleted } }

    fun currentClock(): Long = synchronized(lock) { lamport }

    fun conflictLog(): List<SyncConflict> = synchronized(lock) { conflicts.toList() }

    // ------------------------------------------------------------------ 合并

    private fun precedenceWins(remote: LocalSyncRecord, local: LocalSyncRecord): Boolean = when (policy) {
        SyncConflictPolicy.LOCAL_FIRST -> false
        SyncConflictPolicy.REMOTE_FIRST -> true
        SyncConflictPolicy.LAST_WRITER_WINS -> when {
            remote.clock != local.clock -> remote.clock > local.clock
            remote.deviceId != local.deviceId -> remote.deviceId > local.deviceId
            else -> remote.updatedAt > local.updatedAt
        }
    }

    fun exportDelta(sinceClock: Long = 0L, includeTombstones: Boolean = true): List<LocalSyncRecord> =
        synchronized(lock) {
            records.values
                .filter { it.clock > sinceClock && (includeTombstones || !it.deleted) }
                .sortedWith(compareBy<LocalSyncRecord> { it.clock }.thenBy { it.key })
        }

    fun merge(remote: List<LocalSyncRecord>, now: Long = clock()): SyncMergeReport = synchronized(lock) {
        // 同批远端条目同 key 去重：保留优先级最高的一条
        val collapsed = LinkedHashMap<String, LocalSyncRecord>()
        remote.forEach { r ->
            val k = r.key.trim()
            if (k.isBlank()) return@forEach
            val normalized = r.copy(key = k, clock = r.clock.coerceAtLeast(0L))
            val prev = collapsed[k]
            if (prev == null || precedenceWins(normalized, prev) ||
                (normalized.clock == prev.clock && normalized.deviceId == prev.deviceId &&
                    normalized.updatedAt > prev.updatedAt)
            ) {
                collapsed[k] = normalized
            }
        }
        var applied = 0
        var ignored = 0
        var added = 0
        var remoteWins = 0
        var localWins = 0
        val mergedKeys = ArrayList<String>()
        val mergeConflicts = ArrayList<SyncConflict>()
        collapsed.values.forEach { r ->
            val local = records[r.key]
            if (local == null) {
                records[r.key] = r
                lamport = maxOf(lamport, r.clock)
                applied++
                if (!r.deleted) added++
                mergedKeys.add(r.key)
                return@forEach
            }
            if (local.sameContent(r)) {
                if (r.clock > local.clock || (r.clock == local.clock && r.deviceId > local.deviceId)) {
                    records[r.key] = r.copy(kind = if (r.kind == SyncRecordKind.CUSTOM) local.kind else r.kind)
                    applied++
                    mergedKeys.add(r.key)
                } else {
                    ignored++
                }
                lamport = maxOf(lamport, r.clock)
                return@forEach
            }
            val remoteWinsThis = precedenceWins(r, local)
            val winner = if (remoteWinsThis) "remote" else "local"
            val resolution = policy.label + (if (local.deleted || r.deleted) "（墓碑参与）" else "")
            val conflict = SyncConflict(
                key = r.key,
                localClock = local.clock,
                remoteClock = r.clock,
                localDevice = local.deviceId,
                remoteDevice = r.deviceId,
                winner = winner,
                resolution = resolution,
                at = now
            )
            conflicts.addLast(conflict)
            mergeConflicts.add(conflict)
            while (conflicts.size > MAX_CONFLICTS) conflicts.removeFirst()
            if (remoteWinsThis) {
                records[r.key] = r.copy(kind = if (r.kind == SyncRecordKind.CUSTOM) local.kind else r.kind)
                applied++
                remoteWins++
                if (!r.deleted && local.deleted) added++
                mergedKeys.add(r.key)
            } else {
                ignored++
                localWins++
            }
            lamport = maxOf(lamport, r.clock)
        }
        val pruned = pruneTombstonesLocked(now)
        SyncMergeReport(
            deviceId = deviceId,
            policy = policy,
            applied = applied,
            ignored = ignored,
            added = added,
            remoteWins = remoteWins,
            localWins = localWins,
            tombstones = records.values.count { it.deleted },
            prunedTombstones = pruned,
            conflicts = mergeConflicts,
            mergedKeys = mergedKeys.distinct(),
            at = now
        )
    }

    /** 清理超过保留期的墓碑，防止无限增长；清理后重放旧删除可能复活，故默认保留 30 天。 */
    fun pruneTombstones(now: Long = clock(), ttlMs: Long = tombstoneTtlMs): Int = synchronized(lock) {
        pruneTombstonesLocked(now, ttlMs)
    }

    private fun pruneTombstonesLocked(now: Long, ttlMs: Long = tombstoneTtlMs): Int {
        val expired = records.values.filter { it.deleted && now - it.updatedAt > ttlMs }.map { it.key }
        expired.forEach { records.remove(it) }
        return expired.size
    }

    // ------------------------------------------------------------------ 加密增量与回环同步

    fun encodeDelta(passphrase: String, sinceClock: Long = 0L): ByteArray {
        val lines = exportDelta(sinceClock).joinToString(LINE_SEP) { encodeRecord(it) }
        val text = if (lines.isBlank()) FORMAT_HEADER else FORMAT_HEADER + LINE_SEP + lines
        return SoulCipher.encrypt(text.toByteArray(Charsets.UTF_8), passphrase)
    }

    fun applyEncrypted(blob: ByteArray, passphrase: String, now: Long = clock()): SyncMergeReport {
        val text = String(SoulCipher.decrypt(blob, passphrase), Charsets.UTF_8)
        val list = text.split(LINE_SEP)
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .mapNotNull { decodeRecord(it) }
        return merge(list, now)
    }

    /** 双端交换增量并收敛；两端先各自取增量再应用，避免同一次同步反复回声。 */
    fun syncWith(peer: LocalSyncMerge, passphrase: String, now: Long = clock()): Pair<SyncMergeReport, SyncMergeReport> {
        val peerDelta = peer.encodeDelta(passphrase)
        val selfDelta = encodeDelta(passphrase)
        val fromPeer = applyEncrypted(peerDelta, passphrase, now)
        val toPeer = peer.applyEncrypted(selfDelta, passphrase, now)
        return fromPeer to toPeer
    }

    /** 把既有 SoulSyncNode 的条目并入本地合并账本。 */
    fun mergeFromSoul(soul: SoulSyncNode, now: Long = clock()): SyncMergeReport {
        val list = soul.entries().map { e ->
            LocalSyncRecord(
                key = e.key,
                value = e.value,
                kind = SyncRecordKind.MEMORY,
                clock = e.lamport,
                deviceId = e.deviceId,
                updatedAt = e.at,
                deleted = e.deleted
            )
        }
        return merge(list, now)
    }

    fun snapshot(): LocalSyncSnapshot = synchronized(lock) {
        LocalSyncSnapshot(deviceId, lamport, records.values.toList())
    }

    fun restore(snapshot: LocalSyncSnapshot) {
        synchronized(lock) {
            records.clear()
            snapshot.records.forEach { r ->
                if (r.key.isNotBlank()) records[r.key] = r
            }
            lamport = maxOf(
                snapshot.clock,
                snapshot.records.maxOfOrNull { it.clock } ?: 0L,
                lamport
            )
        }
    }

    fun summary(): String = synchronized(lock) {
        "本地同步合并[$deviceId]：记录 ${records.values.count { !it.deleted }} 条｜墓碑 ${records.values.count { it.deleted }}｜时钟 $lamport｜策略 ${policy.label}"
    }

    private fun encodeRecord(r: LocalSyncRecord): String {
        val enc = Base64.getUrlEncoder().withoutPadding()
        return listOf(
            enc.encodeToString(r.key.toByteArray(Charsets.UTF_8)),
            enc.encodeToString(r.value.toByteArray(Charsets.UTF_8)),
            r.kind.name,
            r.clock.toString(),
            enc.encodeToString(r.deviceId.toByteArray(Charsets.UTF_8)),
            r.updatedAt.toString(),
            if (r.deleted) "1" else "0"
        ).joinToString(FIELD_SEP)
    }

    private fun decodeRecord(line: String): LocalSyncRecord? {
        val p = line.split(FIELD_SEP)
        if (p.size != 7) return null
        return runCatching {
            val dec = Base64.getUrlDecoder()
            LocalSyncRecord(
                key = String(dec.decode(p[0]), Charsets.UTF_8),
                value = String(dec.decode(p[1]), Charsets.UTF_8),
                kind = runCatching { SyncRecordKind.valueOf(p[2]) }.getOrDefault(SyncRecordKind.CUSTOM),
                clock = p[3].toLong(),
                deviceId = String(dec.decode(p[4]), Charsets.UTF_8),
                updatedAt = p[5].toLong(),
                deleted = p[6] == "1"
            )
        }.getOrNull()
    }
}
