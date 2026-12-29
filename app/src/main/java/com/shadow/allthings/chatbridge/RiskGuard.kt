package com.shadow.allthings.chatbridge

/**
 * 代聊风险刹车：命中资金 / 凭证 / 身份类关键词一律不自动回复，只提醒本人处理。
 * 纯函数，便于单测锁定。
 *
 * 2.1.1 P2-25：先做 NFKC 归一化 + 简繁统一 + 去空白，再匹配 24 类高危变体，
 * 「轉 帳」「刷　單」「驗證碼」这类整形变体不再漏检。
 */
object RiskGuard {

    /** 高频繁体 → 简体映射（只覆盖风险词用到的字，避免引入整表依赖）。 */
    private val t2s = mapOf(
        '轉' to '转', '帳' to '账', '賬' to '账', '匯' to '汇', '紅' to '红', '貸' to '贷',
        '還' to '还', '錢' to '钱', '證' to '证', '碼' to '码', '銀' to '银',
        '單' to '单', '凍' to '冻', '獎' to '奖', '寶' to '宝', '險' to '险', '體' to '体',
        '資' to '资', '費' to '费', '騙' to '骗', '詐' to '诈', '彈' to '弹', '員' to '员'
    )

    /** 24 类高危变体词表（资金 / 凭证 / 身份 / 诈骗）。 */
    private val HIGH_RISK = listOf(
        "转账", "汇款", "红包", "付款", "收款", "借钱", "贷款", "还款",
        "密码", "验证码", "银行卡", "身份证", "刷单", "保证金", "解冻",
        "二维码", "收款码", "中奖", "客服",
        "打款", "提现", "扫码", "返利", "冻结", "垫付", "代付", "信用卡", "网银"
    )

    /** 归一化：NFKC 半角化 + 繁转简 + 去掉所有空白与零宽字符。 */
    private fun normalize(raw: String): String {
        val nfkc = java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFKC)
        val sb = StringBuilder(nfkc.length)
        for (ch in nfkc) {
            if (ch.isWhitespace() || ch == '\u200B' || ch == '\u200C' || ch == '\u200D' || ch == '\uFEFF') continue
            sb.append(t2s[ch] ?: ch)
        }
        return sb.toString().lowercase()
    }

    /** 返回命中的高危词；未命中返回 null。 */
    fun check(text: String): String? {
        val t = normalize(text)
        if (t.isEmpty()) return null
        return HIGH_RISK.firstOrNull { t.contains(it) }
    }

    /** 半自动建议回复：只在低风险时生成短句，不做任何承诺或金额表述。 */
    fun suggest(text: String): String {
        val t = normalize(text)
        return when {
            t.contains("在吗") || t.contains("在么") -> "在的，稍等我一下。"
            t.contains("?") || t.contains("？") -> "我看到了，等我确认一下再回你。"
            else -> "收到，我稍后回复你。"
        }
    }
}
