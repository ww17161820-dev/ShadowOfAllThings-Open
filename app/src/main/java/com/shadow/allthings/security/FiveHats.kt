package com.shadow.allthings.security

/**
 * 五客技术体系（白客 / 灰客 / 黑客 / 红客 / 极客）受控能力目录与统一铁律。
 *
 * 铁律（每一步都写审计）：
 *   明确授权范围 → 安全闸门 → 执行 → 独立结果校验 → 完整审计
 *
 * 硬约束：
 *  - 未提供授权范围、目标不一致、授权过期：一律阻断，不执行；
 *  - 黑客手段只允许在授权攻防演练（drill=true + 书面授权）下使用，未授权目标一律阻断；
 *  - 高危动作必须管理员指纹 / 密码二次确认（由界面调用 SecureGate 后传入 adminConfirmed）；
 *  - 执行成功但独立校验不通过时，结果只能是 NOT_VERIFIED，绝不伪装成成功。
 *
 * 本文件保持纯逻辑（无 Android 依赖），便于 JVM 单测锁死闸门行为。
 */
enum class HatKind(
    val key: String,
    val label: String,
    val focus: String,
    val risk: HatRisk,
    val oath: String
) {
    WHITE(
        "white", "白客", "授权漏洞挖掘 / 代码审计加固", HatRisk.LOW,
        "只在授权范围内做防御性审计，发现问题先修不先打。"
    ),
    GREY(
        "grey", "灰客", "灰盒风险排查（半知情）", HatRisk.MEDIUM,
        "只做可观测面风险体检，不越权读取隐私数据。"
    ),
    BLACK(
        "black", "黑客", "授权攻防演练 / 反向防御", HatRisk.CRITICAL,
        "仅限书面授权的攻防演练，未授权目标一律阻断。"
    ),
    RED(
        "red", "红客", "威胁溯源与攻击反制", HatRisk.HIGH,
        "溯源只做证据固定与画像，反制动作必须可回滚并留痕。"
    ),
    GEEK(
        "geek", "极客", "底层逆向与协议机制研究", HatRisk.MEDIUM,
        "研究对象必须是自有或已授权样本，不碰他人数据。"
    )
}

enum class HatRisk { LOW, MEDIUM, HIGH, CRITICAL }

/** 能力目录条目：界面与蛛网调度共读。 */
data class HatCapability(
    val kind: HatKind,
    val name: String,
    val actions: List<String>,
    val scopeRule: String,
    val banned: String
)

/** 明确授权范围：目标 + 授权人 + 有效期 + 书面确认，缺一不可。 */
data class AuthorizationScope(
    val target: String,
    val issuedBy: String,
    val issuedAt: Long,
    val expiresAt: Long,
    val writtenConsent: Boolean = true,
    val note: String = ""
) {
    fun validAt(now: Long): Boolean = now in issuedAt..expiresAt
}

data class HatRequest(
    val kind: HatKind,
    val target: String,
    val action: String,
    val scope: AuthorizationScope?,
    /** 是否处于授权攻防演练（仅黑客需要）。 */
    val drill: Boolean = false
)

data class HatResult(
    val ok: Boolean,
    val detail: String,
    /** 可供独立复核的原始证据（哈希 / 扫描命中 / HTTP 状态等）。 */
    val evidence: String = ""
)

enum class HatStatus { BLOCKED, NEEDS_ADMIN, VERIFIED, NOT_VERIFIED, FAILED }

data class HatOutcome(
    val status: HatStatus,
    val detail: String,
    val evidence: String,
    val trail: List<String>
)

object FiveHats {

    val CATALOG: List<HatCapability> = listOf(
        HatCapability(
            HatKind.WHITE, "白客 · 授权审计",
            listOf("代码静态审计", "加固建议", "漏洞复现验证"),
            "目标必须是自己或客户书面授权的代码 / 资产",
            "不得对未授权目标发起任何探测"
        ),
        HatCapability(
            HatKind.GREY, "灰客 · 灰盒排查",
            listOf("已安装应用权限体检", "暴露面清点", "配置风险扫描"),
            "目标必须是本机或已授权设备上的应用",
            "不得读取他人隐私数据或绕过系统权限"
        ),
        HatCapability(
            HatKind.BLACK, "黑客 · 授权演练",
            listOf("非破坏性连通性探测", "防御反向验证", "演练报告"),
            "必须开启演练模式 + 书面授权 + 有效期内",
            "未授权目标一律阻断；禁止破坏性动作"
        ),
        HatCapability(
            HatKind.RED, "红客 · 威胁溯源",
            listOf("IOC 解析与证据固定", "域名/IP 归属解析", "反制建议"),
            "只针对已确认的恶意 IOC 或授权事件",
            "不得对正常业务发起反制"
        ),
        HatCapability(
            HatKind.GEEK, "极客 · 机制研究",
            listOf("编码/协议片段解析", "样本指纹计算", "机制说明"),
            "研究对象必须是自有或已授权样本",
            "不得分析他人未授权样本或用于绕过防护"
        )
    )

    fun catalog(): List<HatCapability> = CATALOG

    data class Gate(val allowed: Boolean, val requiresAdmin: Boolean, val reason: String)

    /** 安全闸门：纯函数，任何不确定都按阻断处理。 */
    fun preflight(request: HatRequest, now: Long): Gate {
        val target = request.target.trim()
        if (target.isEmpty()) return Gate(false, false, "未指定目标，拒绝执行")
        val scope = request.scope ?: return Gate(false, false, "缺少明确授权范围，拒绝执行")
        if (scope.target.trim() != target) {
            return Gate(false, false, "授权目标（${scope.target}）与本次目标（$target）不一致，拒绝执行")
        }
        if (!scope.validAt(now)) return Gate(false, false, "授权已过期或尚未生效，拒绝执行")
        if (!scope.writtenConsent) return Gate(false, false, "缺少书面授权确认，拒绝执行")
        if (request.kind == HatKind.BLACK && !request.drill) {
            return Gate(false, false, "黑客手段仅限授权攻防演练，当前未开启演练模式，拒绝执行")
        }
        if (request.action.isBlank()) return Gate(false, false, "未指定动作，拒绝执行")
        val admin = request.kind.risk == HatRisk.HIGH || request.kind.risk == HatRisk.CRITICAL
        return Gate(
            true, admin,
            if (admin) "闸门通过：高危动作需管理员指纹/密码确认" else "闸门通过"
        )
    }

    /**
     * 全链路执行：闸门 → （高危）管理员确认 → 执行 → 独立校验 → 审计。
     * [audit] 形如 (stage, detail)，生产环境写加密审计表。
     */
    fun execute(
        request: HatRequest,
        now: Long,
        adminConfirmed: Boolean,
        executor: (HatRequest) -> HatResult,
        verifier: (HatRequest, HatResult) -> Boolean,
        audit: (String, String) -> Unit
    ): HatOutcome {
        val trail = ArrayList<String>()
        fun record(stage: String, detail: String) {
            val line = "$stage｜$detail"
            trail.add(line)
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FiveHats") { audit(stage, detail) }
        }

        val gate = preflight(request, now)
        record(
            "安全闸门",
            "${request.kind.label} → 目标=${request.target.trim()} 动作=${request.action.take(60)}｜${gate.reason}"
        )
        if (!gate.allowed) {
            return HatOutcome(HatStatus.BLOCKED, gate.reason, "", trail)
        }
        if (gate.requiresAdmin && !adminConfirmed) {
            record("管理员确认", "未通过（高危动作被拦截）")
            return HatOutcome(HatStatus.NEEDS_ADMIN, "高危操作需管理员指纹或密码确认", "", trail)
        }
        if (gate.requiresAdmin) record("管理员确认", "已通过（指纹/密码）")

        val result = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FiveHats") { executor(request) }.getOrElse {
            HatResult(false, "执行异常：${it.javaClass.simpleName}: ${it.message}")
        }
        record("执行", "${result.detail.take(160)}｜证据=${result.evidence.take(120)}")

        if (!result.ok) {
            record("独立校验", "执行失败，未做成功标记")
            return HatOutcome(HatStatus.FAILED, result.detail, result.evidence, trail)
        }
        val verified = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("FiveHats") { verifier(request, result) }.getOrDefault(false)
        val status = if (verified) HatStatus.VERIFIED else HatStatus.NOT_VERIFIED
        record(
            "独立校验",
            if (verified) "VERIFIED（证据自洽）" else "NOT_VERIFIED（未通过独立复核，如实留档）"
        )
        val detail = if (verified) result.detail
        else "${result.detail}（NOT_VERIFIED：结果未经独立复核，不作为成功结论）"
        return HatOutcome(status, detail, result.evidence, trail)
    }
}
