package com.shadow.allthings.omni

/**
 * v5.1 阶段 7D：永恒强制回归门禁。
 *
 * 固化四项发布/技能上线前置条件：
 *  1) 全量单元测试 100% 通过；
 *  2) 100,000 题终极金标 100,000/100,000 通过、0 失败；
 *  3) WorldMesh 0 模型铁律扫描 0 违规；
 *  4) 全量数据零减少校验通过。
 *
 * 任一未满分通过，SkillReleaseGate 与 Gradle 发布任务均必须阻断出包或上线新技能。
 */
data class EternalGateEvidence(
    val unitTestsPassed: Boolean,
    val goldPassed: Int,
    val goldTotal: Int,
    val goldFailed: Int,
    val ironLawViolations: Int,
    val dataZeroReduction: Boolean,
    val source: String,
    val at: Long,
    /** v5.1 四同步铁律：UI/能力总线/金标规则/远端同步证据必须同时通过，缺一不可。 */
    val fourSyncPassed: Boolean = false
) {
    val goldOk: Boolean
        get() = goldTotal == OmniGold100kEngine.TOTAL_QUESTIONS &&
            goldPassed == OmniGold100kEngine.TOTAL_QUESTIONS && goldFailed == 0
    val allPassed: Boolean
        get() = unitTestsPassed && goldOk && ironLawViolations == 0 && dataZeroReduction && fourSyncPassed

    fun summary(): String = buildString {
        append("永恒门禁=").append(if (allPassed) "全绿" else "未通过")
        append("｜单测=").append(if (unitTestsPassed) "通过" else "未通过")
        append("｜十万金标=").append(goldPassed).append("/").append(goldTotal).append("（失败 ").append(goldFailed).append("）")
        append("｜0模型铁律违规=").append(ironLawViolations)
        append("｜数据零减少=").append(if (dataZeroReduction) "通过" else "未通过")
        append("｜四同步铁律=").append(if (fourSyncPassed) "通过" else "未通过")
        append("｜来源=").append(source)
    }
}

object EternalRegressionGate {

    @Volatile
    private var latestEvidence: EternalGateEvidence? = null

    fun record(evidence: EternalGateEvidence) {
        latestEvidence = evidence
    }

    fun recordFromReport(
        report: Gold100kReport,
        unitTestsPassed: Boolean,
        ironLawViolations: Int,
        dataZeroReduction: Boolean,
        source: String = "gradle",
        at: Long = System.currentTimeMillis(),
        fourSyncPassed: Boolean = FourSyncPolicy.latest()?.localPassed == true
    ): EternalGateEvidence {
        val evidence = EternalGateEvidence(
            unitTestsPassed = unitTestsPassed,
            goldPassed = report.passed,
            goldTotal = report.total,
            goldFailed = report.failed,
            ironLawViolations = ironLawViolations,
            dataZeroReduction = dataZeroReduction,
            source = source,
            at = at,
            fourSyncPassed = fourSyncPassed
        )
        record(evidence)
        return evidence
    }

    fun latest(): EternalGateEvidence? = latestEvidence

    fun resetForTest() {
        latestEvidence = null
    }

    fun summary(): String = latestEvidence?.summary() ?: "永恒回归门禁尚未记录证据"
}
