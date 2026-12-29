package com.shadow.allthings.omni

import com.shadow.allthings.life.LifeMemoryStore
import com.shadow.allthings.life.MemoryLayer
import com.shadow.allthings.life.MemoryRecord

enum class LifecycleAction(val label: String) {
    KEEP("保留"),
    CONSOLIDATE("沉淀"),
    ARCHIVE("归档"),
    PURGE("清理")
}

enum class LifecycleStage(val label: String) {
    ACTIVE("活跃"),
    CONSOLIDATED("已沉淀"),
    ARCHIVED("已归档"),
    EXPIRED("已过期")
}

/**
 * 记忆生命周期策略：全部为确定性时间与晋升规则，不依赖外部服务。
 */
data class LifecyclePolicy(
    val workingRetentionMs: Long = 6L * 3600_000L,
    val unverifiedCandidateTtlMs: Long = 24L * 3600_000L,
    val consolidateAfterMs: Long = 7L * 24 * 3600_000L,
    val semanticRetentionMs: Long = 180L * 24 * 3600_000L
) {
    fun summary(): String =
        "工作记忆保留 ${workingRetentionMs / 3600_000L}h｜未验证候选 ${unverifiedCandidateTtlMs / 3600_000L}h 过期" +
            "｜沉淀阈值 ${consolidateAfterMs / 86_400_000L}d｜语义归档 ${semanticRetentionMs / 86_400_000L}d"
}

data class LifecycleAssessment(
    val recordId: Long,
    val layer: MemoryLayer,
    val action: LifecycleAction,
    val stage: LifecycleStage,
    val targetLayer: MemoryLayer? = null,
    val reason: String = ""
) {
    fun summary(): String =
        "记录#$recordId [${layer.label}] ${action.label}" +
            (targetLayer?.let { "→${it.label}" } ?: "") + "：$reason"
}

data class LifecyclePlan(
    val at: Long,
    val scanned: Int,
    val assessments: List<LifecycleAssessment>
) {
    val purgeCount: Int get() = assessments.count { it.action == LifecycleAction.PURGE }
    val consolidateCount: Int get() = assessments.count { it.action == LifecycleAction.CONSOLIDATE }
    val archiveCount: Int get() = assessments.count { it.action == LifecycleAction.ARCHIVE }
    val keepCount: Int get() = assessments.count { it.action == LifecycleAction.KEEP }

    fun summary(): String =
        "生命周期计划：扫描 $scanned 条｜沉淀 $consolidateCount｜归档 $archiveCount｜清理 $purgeCount｜保留 $keepCount"
}

data class LifecycleReport(
    val at: Long,
    val scanned: Int,
    val purged: Int,
    val consolidated: Int,
    val archived: Int,
    val kept: Int,
    val expired: Int,
    val applied: List<String> = emptyList()
) {
    fun summary(): String = buildString {
        append("记忆生命周期：扫描 ").append(scanned).append(" 条")
        append("｜清理 ").append(purged)
        append("｜沉淀 ").append(consolidated)
        append("｜归档 ").append(archived)
        append("｜保留 ").append(kept)
        if (expired > 0) append("｜含 TTL 到期 ").append(expired)
        if (applied.isNotEmpty()) append("｜").append(applied.take(3).joinToString("；"))
    }
}

/**
 * v5.1 阶段 5：记忆生命周期。
 *
 * 规则链路：TTL 到期 → 清理；身份记忆永不自动清理；
 * 未验证候选超时 → 清理；工作记忆超时 → 已验证沉淀为情景；情景记忆超期 → 沉淀为语义；
 * 语义记忆超期 → 只归档不再默认注入；程序记忆长期保留。
 */
object MemoryLifecycle {

    private val lock = Any()
    private var lastReport: LifecycleReport? = null

    fun defaultPolicy(): LifecyclePolicy = LifecyclePolicy()

    /**
     * 写入路径的默认 TTL：只有「未验证候选」会被硬过期（TTL 衰减），
     * 已验证记忆一律交给 [sweep] 做沉淀/归档，绝不被 TTL 直接删掉；身份记忆永不过期。
     */
    fun defaultTtlFor(
        layer: MemoryLayer,
        verified: Boolean,
        policy: LifecyclePolicy = defaultPolicy()
    ): Long? = when {
        layer == MemoryLayer.IDENTITY -> null
        verified -> null
        layer == MemoryLayer.WORKING -> policy.workingRetentionMs
        else -> policy.unverifiedCandidateTtlMs
    }

    /** 面板一键遗忘：删除记录并同步清掉它的 TTL 登记，避免留下孤儿条目。 */
    fun forget(store: LifeMemoryStore, recordId: Long): Boolean {
        val removed = store.forget(recordId)
        MemoryControl.clearTtl("life:$recordId")
        return removed
    }

    fun resetForTest() {
        synchronized(lock) { lastReport = null }
    }

    fun lastReport(): LifecycleReport? = synchronized(lock) { lastReport }

    fun summary(): String {
        val r = synchronized(lock) { lastReport }
            ?: return "生命周期：尚未整理"
        return r.summary()
    }

    fun plan(
        records: List<MemoryRecord>,
        now: Long,
        policy: LifecyclePolicy = defaultPolicy(),
        ttlOf: (Long) -> Long? = { MemoryControl.ttlOf("life:$it") }
    ): LifecyclePlan {
        val assessments = ArrayList<LifecycleAssessment>(records.size)
        records.sortedBy { it.id }.forEach { rec ->
            val age = (now - rec.createdAt).coerceAtLeast(0L)
            val ttlExpires = ttlOf(rec.id)
            val assessment: LifecycleAssessment = when {
                ttlExpires != null && ttlExpires <= now -> LifecycleAssessment(
                    rec.id, rec.layer, LifecycleAction.PURGE, LifecycleStage.EXPIRED,
                    reason = "TTL 到期（$ttlExpires）"
                )
                rec.layer == MemoryLayer.IDENTITY -> LifecycleAssessment(
                    rec.id, rec.layer, LifecycleAction.KEEP, LifecycleStage.ACTIVE,
                    reason = "身份记忆永不自动清理"
                )
                !rec.verified && rec.layer != MemoryLayer.WORKING && age > policy.unverifiedCandidateTtlMs ->
                    LifecycleAssessment(
                        rec.id, rec.layer, LifecycleAction.PURGE, LifecycleStage.EXPIRED,
                        reason = "未验证候选超过 ${policy.unverifiedCandidateTtlMs / 3600_000L}h 未晋升"
                    )
                rec.layer == MemoryLayer.WORKING && age > policy.workingRetentionMs -> when {
                    rec.verified -> LifecycleAssessment(
                        rec.id, rec.layer, LifecycleAction.CONSOLIDATE, LifecycleStage.CONSOLIDATED,
                        targetLayer = MemoryLayer.EPISODIC,
                        reason = "工作记忆超时，已验证内容沉淀为情景记忆"
                    )
                    else -> LifecycleAssessment(
                        rec.id, rec.layer, LifecycleAction.PURGE, LifecycleStage.EXPIRED,
                        reason = "工作记忆超时且未验证"
                    )
                }
                rec.layer == MemoryLayer.EPISODIC && age > policy.consolidateAfterMs -> when {
                    rec.verified -> LifecycleAssessment(
                        rec.id, rec.layer, LifecycleAction.CONSOLIDATE, LifecycleStage.CONSOLIDATED,
                        targetLayer = MemoryLayer.SEMANTIC,
                        reason = "情景记忆超过 ${policy.consolidateAfterMs / 86_400_000L}d，沉淀为语义记忆"
                    )
                    else -> LifecycleAssessment(
                        rec.id, rec.layer, LifecycleAction.PURGE, LifecycleStage.EXPIRED,
                        reason = "未验证情景记忆超过 ${policy.consolidateAfterMs / 86_400_000L}d"
                    )
                }
                rec.layer == MemoryLayer.SEMANTIC && age > policy.semanticRetentionMs ->
                    LifecycleAssessment(
                        rec.id, rec.layer, LifecycleAction.ARCHIVE, LifecycleStage.ARCHIVED,
                        reason = "语义记忆超过 ${policy.semanticRetentionMs / 86_400_000L}d，归档不再默认注入"
                    )
                else -> LifecycleAssessment(
                    rec.id, rec.layer, LifecycleAction.KEEP, LifecycleStage.ACTIVE,
                    reason = "活跃期内保留"
                )
            }
            assessments.add(assessment)
        }
        return LifecyclePlan(now, records.size, assessments)
    }

    fun planStore(
        store: LifeMemoryStore,
        now: Long = System.currentTimeMillis(),
        policy: LifecyclePolicy = defaultPolicy()
    ): LifecyclePlan = plan(store.all(), now, policy)

    /** 执行整理：清理过期/未验证候选、沉淀已验证记忆；归档仅统计不删除。 */
    fun sweep(
        store: LifeMemoryStore,
        now: Long = System.currentTimeMillis(),
        policy: LifecyclePolicy = defaultPolicy()
    ): LifecycleReport {
        val plan = planStore(store, now, policy)
        var purged = 0
        var consolidated = 0
        var expired = 0
        val applied = ArrayList<String>()
        plan.assessments.forEach { a ->
            when (a.action) {
                LifecycleAction.PURGE -> {
                    if (store.forget(a.recordId)) {
                        purged++
                        MemoryControl.clearTtl("life:${a.recordId}")
                        if (a.reason.contains("TTL")) expired++
                        applied.add("清理#${a.recordId}（${a.reason}）")
                    }
                }
                LifecycleAction.CONSOLIDATE -> {
                    val target = a.targetLayer
                    if (target != null && store.moveToLayer(a.recordId, target)) {
                        consolidated++
                        applied.add("沉淀#${a.recordId}→${target.label}")
                    }
                }
                else -> {}
            }
        }
        val report = LifecycleReport(
            at = now,
            scanned = plan.scanned,
            purged = purged,
            consolidated = consolidated,
            archived = plan.archiveCount,
            kept = plan.keepCount,
            expired = expired,
            applied = applied
        )
        synchronized(lock) { lastReport = report }
        return report
    }
}
