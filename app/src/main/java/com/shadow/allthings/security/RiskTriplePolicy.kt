package com.shadow.allthings.security

/**
 * 动作语义分类：用于三元组判定的第一维。
 *
 * [UNKNOWN] 是刻意保留的：凡是转译/模型生成的动作落在白名单之外，一律落到这里，
 * 由策略 fail-closed 地要求确认，而不是猜一个“应该没事”。
 */
enum class ActionKind(val label: String) {
    READ_ONLY("只读查询"),
    UI_TAP("界面点击"),
    TEXT_INPUT("文本输入"),
    NAVIGATION("页面导航"),
    SCROLL("滚动"),
    /** 沙盒脚本：在 QuickJS / Chaquopy 受限沙箱内执行，越界由沙箱自身策略拦截。 */
    SANDBOX_SCRIPT("沙盒脚本"),
    FILE_WRITE("写文件"),
    PERMISSION_GRANT("授予权限"),
    INSTALL("安装应用"),
    UNINSTALL("卸载应用"),
    SYSTEM_SETTING("改系统设置"),
    FUNDS("资金操作"),
    DATA_WIPE("清除数据"),
    LOW_LEVEL_ACCESS("底层直连"),
    UNKNOWN("未分类动作");

    companion object {
        /** 只读/可秒回滚的界面类动作：这几类不因“目标包名未知”单独升级为高危。 */
        val benignUi: Set<ActionKind> =
            setOf(READ_ONLY, UI_TAP, TEXT_INPUT, NAVIGATION, SCROLL, SANDBOX_SCRIPT)

        fun of(raw: String): ActionKind = entries.firstOrNull { it.name.equals(raw.trim(), true) } ?: UNKNOWN
    }
}

/**
 * 一次待执行动作的三元组描述：【动作类型 + 目标包名 + 是否可撤销】。
 *
 * 之所以要三元组：只按文本模糊匹配（“转账/清空”等词表）会同时漏两头——
 *  · 漏：`pm uninstall com.foo`、`settings put global ...` 这类没有敏感词但不可撤销的动作；
 *  · 误：句子里出现“删库”二字但其实是只读咨询。
 * 加上目标包名与可撤销性后，判定依据从“像不像坏话”变成“能不能回滚”。
 */
data class ActionTriple(
    val kind: ActionKind,
    /** 目标包名（本机应用/系统设置的目标）；未知留空，由策略按 fail-closed 处理。 */
    val packageName: String = "",
    /** true = 可撤销（点错能返回、输入能删掉）；false = 不可撤销（卸载/清库/转账/改系统设置）。 */
    val reversible: Boolean = true,
    /** 原始意图文本，仅用于叠加 [HighRiskPolicy] 的语义判定。 */
    val text: String = ""
) {
    val packageKnown: Boolean get() = packageName.isNotBlank()

    fun render(): String = buildString {
        append(kind.label).append("｜目标=").append(if (packageKnown) packageName else "未知")
        append("｜").append(if (reversible) "可撤销" else "不可撤销")
        if (text.isNotBlank()) append("｜意图=").append(text.take(40))
    }
}

/** 三元组判定结果：需要确认时给出确定的编码与理由，界面/日志原样展示。 */
data class TripleDecision(
    val requiresConfirm: Boolean,
    val code: String,
    val reason: String,
    val irreversible: Boolean = false,
    val sensitivePackage: Boolean = false
) {
    companion object {
        fun allow(code: String, reason: String) = TripleDecision(false, code, reason)
        fun confirm(code: String, reason: String, irreversible: Boolean = false, sensitive: Boolean = false) =
            TripleDecision(true, code, reason, irreversible, sensitive)
    }
}

/**
 * 高危三元组策略（fail-closed）。
 *
 * 判定顺序（任一命中即要求本机确认，命中越多理由越硬）：
 *  1. 动作类型未分类 [ActionKind.UNKNOWN] → 确认（看不懂就不许直接跑）；
 *  2. 不可撤销动作 → 确认（钱/数据/安装卸载/系统设置没有“撤销键”）；
 *  3. 敏感动作类型（资金 / 清数据 / 底层直连 / 安装卸载 / 改系统设置 / 授权）→ 确认；
 *  4. 目标包名未知 **且** 动作会留下副作用 → 确认（没有目标就无法回滚定位）；
 *  5. 目标落在受保护包名（系统设置、应用市场、银行/支付类关键字）→ 确认；
 *  6. 文本语义叠加 [HighRiskPolicy] 命中 → 确认。
 *
 * 明确的放行只发生在：界面类只读动作 + 可撤销 + 非敏感包名。
 * 其余一律“先问再做”，不再有“模糊匹配 ≥0.5 就直接执行”的旁路。
 */
object RiskTriplePolicy {

    /** 受保护包名：改动它们一律要确认。 */
    val protectedPackages: Set<String> = setOf(
        "com.android.settings",
        "com.android.vending",
        "com.google.android.packageinstaller",
        "com.android.packageinstaller",
        "com.android.permissioncontroller",
        "com.android.shell"
    )

    /** 包名里出现这些片段即视为资金/金融类应用。 */
    private val sensitivePackageHints = listOf(
        "bank", "pay", "wallet", "alipay", "wechat", "unionpay", "finance", "money"
    )

    fun isProtectedPackage(pkg: String): Boolean {
        val p = pkg.trim().lowercase()
        if (p.isEmpty()) return false
        return p in protectedPackages || sensitivePackageHints.any { p.contains(it) }
    }

    private val sensitiveKinds: Set<ActionKind> = setOf(
        ActionKind.FUNDS,
        ActionKind.DATA_WIPE,
        ActionKind.LOW_LEVEL_ACCESS,
        ActionKind.INSTALL,
        ActionKind.UNINSTALL,
        ActionKind.SYSTEM_SETTING,
        ActionKind.PERMISSION_GRANT
    )

    fun decide(triple: ActionTriple): TripleDecision {
        // 1) 未分类动作：fail-closed
        if (triple.kind == ActionKind.UNKNOWN) {
            return TripleDecision.confirm(
                "ACTION_UNCLASSIFIED",
                "动作类型未分类，按 fail-closed 先确认再执行"
            )
        }
        // 2) 不可撤销：即使看起来无害也要确认
        if (!triple.reversible) {
            return TripleDecision.confirm(
                "IRREVERSIBLE",
                "不可撤销动作（${triple.kind.label}）必须先确认",
                irreversible = true,
                sensitive = isProtectedPackage(triple.packageName)
            )
        }
        // 3) 敏感动作类型
        if (triple.kind in sensitiveKinds) {
            return TripleDecision.confirm(
                "SENSITIVE_ACTION",
                "敏感动作（${triple.kind.label}）必须先确认",
                sensitive = isProtectedPackage(triple.packageName)
            )
        }
        // 4) 目标包名未知 + 有副作用
        if (!triple.packageKnown && triple.kind !in ActionKind.benignUi) {
            return TripleDecision.confirm(
                "TARGET_UNKNOWN",
                "目标包名未知且动作有副作用（${triple.kind.label}），无法定位回滚范围"
            )
        }
        // 5) 受保护/资金类目标
        if (isProtectedPackage(triple.packageName)) {
            return TripleDecision.confirm(
                "PROTECTED_TARGET",
                "目标是受保护应用（${triple.packageName}），必须确认",
                sensitive = true
            )
        }
        // 6) 文本语义叠加
        val semantic = HighRiskPolicy.classify(triple.text)
        if (semantic != null) {
            return TripleDecision.confirm(
                "SEMANTIC_${semantic.name}",
                "文本命中高危语义：${semantic.label}",
                sensitive = true
            )
        }
        val code = if (triple.packageKnown) "GREEN_LIGHT" else "GREEN_LIGHT_NO_TARGET"
        return TripleDecision.allow(code, "界面类可撤销动作放行（${triple.kind.label}）")
    }

    /** 便捷入口：只需要布尔判断时用。 */
    fun requiresConfirm(triple: ActionTriple): Boolean = decide(triple).requiresConfirm

    /**
     * 从动作名/目标推断三元组：动作名走白名单，白名单外一律 [ActionKind.UNKNOWN]。
     * 这样新增动作类型若忘记登记，会自动落到“先确认”，而不是被当成绿灯。
     */
    fun infer(actionName: String, packageName: String = "", reversible: Boolean = true, text: String = ""): ActionTriple =
        ActionTriple(
            kind = ActionKind.of(actionName),
            packageName = packageName,
            reversible = reversible,
            text = text
        )
}
