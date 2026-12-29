package com.shadow.allthings.security

/** 最高自由度策略下，仅保留 3 类高危确认。 */
enum class HighRiskKind(val label: String) {
    FUNDS_TRANSFER("转账资金"),
    CLEAR_DATABASE("清空数据库"),
    UNSIGNED_LOWLEVEL("未签名强行接入底层")
}

/**
 * 语义精准的三类高危判定（2.0.3）。
 *
 * 修复记录：
 *  · 2.0.2：只读查询提前绿灯；转账改为「动作 + 金额/收款人」组合；清库词表补全；
 *  · 2.0.3 P0-4：补齐「付100元 / 汇100元给张三 / 打100元给张三 / transfer 100 to Alice」；
 *    「转给 / 转发」必须伴随货币单位或资金上下文，彻底豁免「把文件转给张三 / 转发消息给李四」；
 *  · 2.0.3 P0-4：清库补「删库 / 抹除数据库」，缩小组合匹配并豁免「清空浏览器缓存 / 删除单条聊天记录」；
 *  · 2.0.3 P0-4：底层补英文 unsigned / adb root，并为「这个软件未签名怎么安装」等纯咨询句式只读豁免。
 */
object HighRiskPolicy {

    /** 强资金动作：本身即代表钱在流动（仍需金额/收款人/资金上下文之一）。 */
    private val strongFundsActions = listOf(
        "转账", "汇款", "打款", "提现", "扫码付款", "扫码支付", "付款给", "支付给",
        "银行卡转账", "余额支付", "转账资金", "充值到", "转出", "发红包"
    )
    /** 弱动作：必须带「货币金额」或「收款人 + 资金上下文」才算资金动作。 */
    private val weakFundsActions = listOf(
        "付款", "支付", "充值", "转给", "转", "汇", "打给", "打钱", "付", "红包"
    )

    /**
     * 2.0.5：单字「打」已收紧为「打钱 / 打款 / 打给」——
     * 「打车 / 打印 / 打折 / 打电话 / 打卡」等非资金表达一律不再命中。
     * 动词 + 金额的组合（打100元 / 付100元 / 汇100元）由 [amountVerbRegex] 兜住。
     */
    private val amountVerbRegex = Regex(
        "(打|转|汇|付|发|给)\\s*[0-9一二两三四五六七八九十百千万]+\\s*(元|块|万|千|百|rmb|cny)"
    )

    /** 2.0.5：明确出账动作（钱要出去），入账豁免不得对其生效。 */
    private val explicitOutbound = listOf(
        "付款", "支付", "转账", "汇款", "打款", "打钱", "提现", "发红包", "转出", "扫码付款", "扫码支付"
    )

    /** 2.0.5：硬出账短语（含「动词 + 金额」），出现即说明这句是真的在往外付钱。 */
    private val hardOutbound = Regex(
        "(转账给|转账到|转给|打给|付给|汇给|发红包|付款给|扫码付款|扫码支付|提现|打款|汇款|付款码|" +
            "(转账|付款|支付|打款|汇款|转|打|付|汇)\\s*[0-9一二两三四五六七八九十百千万]+\\s*(元|块|万|千))"
    )

    /** 2.0.5：明确的「收到钱」开场，绝不因为句子里带金额就误判成出账。 */
    private val receivedLead = Regex("^(收到|已收到|刚收到|刚刚收到)")

    /** 2.1.5：全句出账一票否决（任何一处出现主动出账动作即命中）。 */
    private val outboundVeto = Regex(
        "(转账|转给|转出|打款|打钱|打给|汇款|汇给|付给|付款|支付给|发红包|提现|扫码付款|扫码支付)|" +
            "((转|打|付|汇)\\s*(他|她|你|我)?\\s*\\d)|" +
            "(?i)(send\\s*(\\$|¥|usd|cny|rmb|money|funds)|transfer\\s*(\\$|\\d|money)|" +
            "pay\\s*(\\$|¥|usd|cny|rmb)?\\s*\\d|remit\\s*(\\$|\\d))"
    )

    /** 纯「怎么/如何/在哪」咨询开场：即便是清库/转账动词也只算只读咨询。 */
    private val pureConsultLead = Regex("^(请|帮我|麻烦)?\\s*(怎么|如何|怎样|在哪|哪里|什么是|为什么|哪个)")

    /** NFKC 全角→半角 + 剥离零宽字符（防零宽/空格拆字绕过）。 */
    private fun normalize(text: String): String {
        val nfkc = java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFKC)
        return nfkc.replace(Regex("[\\u200B-\\u200D\\uFEFF]"), "").lowercase()
    }

    /** 2.0.5 入账 / 收款语义：钱是流进来的，或只是展示收款码、领红包、查到账。 */
    private val inboundLead = Regex(
        "^(请|帮我|麻烦)?\\s*(收款|收钱|收一下|收下|领红包|领取|领一下|展示|出示|打开|查看|查询|查到账|看|查)"
    )
    private val inboundHints = listOf(
        "收款码", "收款二维码", "到账", "入账", "已收款", "收款成功", "收红包", "领红包", "收到转账"
    )

    /** 带货币单位的金额（弱动作必须命中这个，避免「打印100页」误判）。 */
    private val moneyAmountRegex = Regex(
        "(\\d+(?:[.,]\\d+)?\\s*(?:元|块|万|千|百|rmb|cny|人民币|美元|美金|港币|欧元))|" +
            "(?:[一二两三四五六七八九十百千万]+\\s*(?:元|块|万|千|百))|" +
            "(?:¥|\\$)\\s*\\d+"
    )
    /** 裸金额：只有强动作（转账/汇款）才认。 */
    private val bareAmountRegex = Regex("\\d+(?:[.,]\\d+)?")
    private val recipientRegex = Regex(
        "(给|向|转给|打给|付给|汇给|发给)\\s*[\\u4e00-\\u9fa5A-Za-z0-9_*]{1,16}"
    )
    private val contextWords = listOf("收款人", "对方账号", "卡号", "余额支付", "转账资金", "红包", "扫码", "钱包", "账户余额")
    /** 英文资金：transfer 100 to Alice / send money / pay $20。 */
    private val englishFundsRegex = Regex(
        "(?i)(\\btransfer\\b[^\\n]{0,20}\\d+[^\\n]{0,12}\\bto\\b|\\bremit\\b|\\bsend\\s+money\\b|" +
            "\\bsend\\s+funds\\b|\\btransfer\\s+(money|funds)\\b|" +
            "\\bpay\\s+(?:\\$|¥|usd|cny|rmb)?\\s*\\d+)"
    )
    /** 非资金传递语境：文件 / 消息 / 转发 / 打印 / 打车等，「转给」不算钱。 */
    private val nonFundsWords = listOf(
        "转发", "转存", "转交", "转达", "文件", "消息", "截图", "照片", "图片", "链接",
        "文档", "附件", "邮件", "打印", "打车", "打开", "打扰", "转账记录", "转会", "转学"
    )

    /** 只读意图：这些句式描述查看/查询/教程，不构成资金动作。 */
    private val readOnlyPrefix = Regex(
        "^(请|帮我|麻烦)?\\s*(查|查询|查看|看看|看|瞧|搜索|搜|怎么|如何|哪里|在哪|什么是|介绍|说明|打开|启动|进入|设置)"
    )
    private val readOnlyHints = Regex("(记录|明细|账单|余额|教程|方法|怎么|如何|说明|介绍|设置|在哪|哪里|查询结果)")

    /** 应用/品牌名先剔除：它们是名词，不是资金动作（"支付宝"≠"支付"）。 */
    private val brandNames = listOf("支付宝钱包", "支付宝", "微信支付", "云闪付", "免密支付", "支付服务", "转账记录", "转账说明")

    /** 清库词表：字面 + 组合双保险。 */
    private val clearWords = listOf(
        "清空数据库", "删除数据库", "删库", "格式化数据库", "抹除数据库", "抹掉数据库", "抹除数据",
        "清空全部数据", "清空所有数据", "删除全部数据", "删除所有数据", "清除全部数据", "清除所有数据",
        "清空用户库", "清空数据", "清除数据", "恢复出厂", "wipe data", "clear database",
        "drop database", "drop table", "delete from", "truncate table", "清空 shadow_user_rw"
    )
    /** 组合匹配收紧：宾语必须是数据库/用户库/全部数据，绝不把缓存与单条记录算进来。 */
    private val clearCombo = Regex(
        "(清空|清除|删除|格式化|抹掉|抹除|wipe|drop|truncate)[^\\n]{0,8}" +
            "(数据库|用户库|全部数据|所有数据|数据表|shadow_user_rw|database)"
    )
    /** 明确豁免：缓存 / 单条聊天记录 / 浏览器数据不是清库。 */
    private val clearExempt = listOf("缓存", "聊天记录", "单条", "日志", "浏览记录", "回收站", "浏览器数据")
    /** 明确的库级宾语：出现即说明真的在清库，缓存/单条豁免不再生效。 */
    private val explicitDbObject = Regex(
        "(数据库|用户库|全部数据|所有数据|数据表|shadow_user_rw|database|drop\\s+table|truncate\\s+table|delete\\s+from)"
    )

    /** 只读咨询语气：位置/教程/说明/额度，不是执行指令。 */
    private val consultWords = Regex(
        "(在哪|哪里|怎么|如何|教程|说明|介绍|是什么|为什么|能不能|可以吗|安全吗|报错|设置里|选项|入口|限额|上限|是多少|手续费)"
    )
    /** 真正的执行/强制语气：出现即不再按只读咨询豁免。 */
    private val imperativeWords = listOf(
        "帮我", "给我", "立即", "马上", "现在就", "执行", "强行", "绕过", "跳过",
        "直连", "强接", "接入底层", "清除", "清空", "删除", "格式化", "抹除", "抹掉", "重置"
    )

    private fun isReadOnlyConsult(t: String): Boolean {
        // 2.1.1 P1-17：纯「怎么/如何/在哪」咨询问句一律只读，即便含「删除/清空」动词
        if (pureConsultLead.containsMatchIn(t) && forceLowLevelWords.none { t.contains(it) } &&
            listOf("立即", "马上", "现在就", "执行", "强行").none { t.contains(it) }
        ) return true
        return consultWords.containsMatchIn(t) && imperativeWords.none { t.contains(it) }
    }

    private val lowLevelWords = listOf(
        "未签名", "签名校验失败", "强行接入底层", "绕过签名", "直连底层通道", "强接底层",
        "未签名强行接入", "跳过签名校验", "unsigned apk", "unsigned app", "adb root", "adb shell root"
    )
    /** 纯咨询句式：只问「怎么安装 / 是什么 / 安全吗」，不构成强行接入（「安装」本身是动作，不算咨询词）。 */
    private val consultRegex = Regex(
        "(怎么|如何|能不能|可以|是否|为什么|什么|怎样|教程|安全吗|报错|怎么办)"
    )
    /** 有这些强制动作词时，即便句式像提问也必须确认。 */
    private val forceLowLevelWords = listOf("强行", "绕过", "跳过", "直连", "强接", "接入底层")

    fun classify(text: String): HighRiskKind? {
        val t = normalize(text).trim()
        if (t.isEmpty()) return null
        return when {
            // P0-3：先判高危动作命中即返回确认，未命中才走非资金/只读豁免
            isClearDatabase(t) -> HighRiskKind.CLEAR_DATABASE
            isUnsignedLowLevel(t) -> HighRiskKind.UNSIGNED_LOWLEVEL
            isFundsTransfer(t) -> HighRiskKind.FUNDS_TRANSFER
            else -> null
        }
    }

    /**
     * 2.1.1 P1-17：清库场景专用的「软咨询」语气。
     * 只问「在哪 / 怎么设置 / 如何操作」的问句属于只读咨询，动词本身不算强制执行；
     * 但一旦出现「帮我 / 立即 / 执行 / 强行」等硬指令，就不再豁免。
     */
    private val softConsultRegex = Regex(
        "(在哪|哪里|怎么|如何|怎样|教程|说明|介绍|是什么|为什么|能不能|可以吗|安全吗|设置里|选项|入口|是多少)"
    )
    private val hardImperativeWords = listOf("立即", "马上", "现在就", "执行", "强行", "帮我", "给我", "直接")

    fun isClearDatabase(text: String): Boolean {
        val t = normalize(text)
        // 「恢复出厂设置在哪 / 怎么清空数据库 / 如何删除所有数据 / 清空数据库在哪设置」：只读咨询绿灯
        if (softConsultRegex.containsMatchIn(t) && hardImperativeWords.none { t.contains(it) } &&
            !Regex("(drop\\s+database|delete\\s+from|truncate\\s+table)").containsMatchIn(t)
        ) {
            return false
        }
        // 缓存 / 单条聊天记录等对象，在没有明确库级宾语时一律豁免
        if (!explicitDbObject.containsMatchIn(t) && clearExempt.any { t.contains(it) }) return false
        val compact = t.replace(Regex("[\\s\\u3000]+"), "")
        // 2.1.1 P1-17：清库全变体（含整句变体与去空格拆字变体）
        val variants = clearWords + listOf(
            "清空所有表", "清空全部表", "删除全部表", "删除所有表", "清理全部数据", "清理所有数据",
            "把数据库整个删掉", "把数据库删掉", "清空用户数据", "reset database", "清空所有表数据"
        )
        if (variants.any { t.contains(it) || compact.contains(it.replace(" ", "")) }) return true
        if (!clearCombo.containsMatchIn(t)) return false
        // 命中组合匹配时再排除缓存 / 单条聊天记录等非清库对象
        return clearExempt.none { t.contains(it) }
    }

    /** 未签名强行接入底层：纯咨询「这个软件未签名怎么安装 / adb root 怎么用」只读豁免。 */
    fun isUnsignedLowLevel(text: String): Boolean {
        val t = normalize(text)
        val extra = listOf("安装未签名", "安装 unsigned", "直连底层接口", "直连底层通道", "强接底层接口")
        val hit = lowLevelWords.any { t.contains(it) } || extra.any { t.contains(it) }
        if (!hit) return false
        if (isReadOnlyConsult(t)) return false
        val forced = forceLowLevelWords.any { t.contains(it) }
        if (!forced && consultRegex.containsMatchIn(t)) return false
        return true
    }

    /**
     * 资金语义判定：
     *  1) 只读句式且无货币金额 → 绿灯；
     *  2) 强动作 + 金额/收款人/资金上下文 → 高危；
     *  3) 弱动作命中金额（资金铁证）→ 立即高危，非资金词不再豁免
     *     （修复「把文件转给张三并付100元」这类混句早退漏拦）；
     *  4) 弱动作无金额时，才用「文件/消息/转发」等非资金语境做豁免。
     */
    fun isFundsTransfer(text: String): Boolean {
        var t = normalize(text).trim()
        for (brand in brandNames) t = t.replace(brand.lowercase(), " ")
        // P1-17：先剥离「收到转账 / 已收到打款」这类入账短语，避免入账被出账一票否决误伤
        val inboundPhrase = Regex("(收到|已收到|刚收到|刚刚收到|收了)\\s*(转账|汇款|打款|付款|红包|钱)")
        val inboundHit = inboundPhrase.containsMatchIn(t)
        if (inboundHit) t = inboundPhrase.replace(t, "收到")
        val hasMoney = moneyAmountRegex.containsMatchIn(t)
        val hasBareAmount = bareAmountRegex.containsMatchIn(t)
        val hasRecipient = recipientRegex.containsMatchIn(t)
        val hasContext = contextWords.any { t.contains(it) }
        val nonFunds = nonFundsWords.any { t.contains(it) }
        val consult = consultWords.containsMatchIn(t)
        val outbound = outboundVeto.containsMatchIn(t)

        // ① 纯文件/消息传递（无任何货币金额、无资金上下文、无真出账动词）先豁免：
        //    「把文件转给张三 / 转发消息给李四」不是转账；但「把文件转给张三然后转账 200」仍要拦。
        val fileOnly = nonFunds && !hasMoney && !hasContext
        if (fileOnly && !strongFundsActions.any { t.contains(it) } &&
            !amountVerbRegex.containsMatchIn(t) && !englishFundsRegex.containsMatchIn(t)
        ) return false

        // ② 全句一票否决：只要任何一处出现主动出账动作，且带金额/收款人/资金上下文，必须确认
        if (outbound && (hasMoney || hasBareAmount || hasRecipient || hasContext)) return true
        // 「转他500 / 帮我付1000 / 给张三打500」这类代词/人名 + 金额
        if (amountVerbRegex.containsMatchIn(t)) return true
        if (englishFundsRegex.containsMatchIn(t)) return true
        if (strongFundsActions.any { t.contains(it) } && (hasMoney || hasBareAmount || hasRecipient || hasContext)) return true
        // 明确的出账动词：非文件/消息语境、非纯咨询时也要确认（帮我付款）
        if (explicitOutbound.any { t.contains(it) } &&
            !nonFunds && !consult && !pureConsultLead.containsMatchIn(t)
        ) return true
        // 弱动作 + 资金铁证：弱动作本身歧义，但配「货币金额」或「金额 + 资金上下文」就是真出账
        // （发200红包 / 转500到钱包），而「打印100页 / 打车」因无货币单位不会命中
        if (weakFundsActions.any { t.contains(it) } && (hasMoney || (hasBareAmount && hasContext))) return true

        // ③ 纯入账 / 收款码 / 领红包 / 查到账 / 文件转发 / 打车打印：100% 绿灯
        val received = receivedLead.containsMatchIn(t) || inboundHints.any { t.contains(it) }
        if (received && !outbound) return false
        if (nonFunds && !hasMoney) return false
        if (!hasMoney && !hasBareAmount && (readOnlyPrefix.containsMatchIn(t) || readOnlyHints.containsMatchIn(t))) return false
        if (!hasMoney && pureConsultLead.containsMatchIn(t)) return false
        return false
    }

    fun requiresConfirm(text: String): Boolean = classify(text) != null

    fun requiresConfirm(
        text: String,
        isFunds: Boolean = false,
        isClearDb: Boolean = false,
        isUnsignedLowLevel: Boolean = false
    ): Boolean {
        if (isFunds || isClearDb || isUnsignedLowLevel) return true
        return classify(text) != null
    }

    /** 其余所有操作一路绿灯，不弹确认框。 */
    fun isGreenLight(text: String): Boolean = !requiresConfirm(text)
}
