package com.shadow.allthings.care

data class BrainNotification(
    val pkg: String,
    val title: String,
    val text: String,
    val atMs: Long = System.currentTimeMillis()
)

enum class NotificationCategory(val label: String) {
    OTP("验证码"),
    TODO("待办提醒"),
    FUNDS("资金变动"),
    SOCIAL("社交消息"),
    MARKETING("营销推送"),
    SYSTEM("系统通知"),
    OTHER("其他")
}

/**
 * 通知栏大脑托管：自动分类、摘要与建议动作；资金类动作交回高危确认。
 */
class NotificationBrain {

    fun classify(n: BrainNotification): NotificationCategory {
        val text = normalizeForScan(n.title + " " + n.text)
        return when {
            Regex("(验证码|驗證碼|校验码|校驗碼|动态密码|動態密碼|动态码|登录码|登錄碼|verification code|login code|\\botp\\b|\\bpin\\b|code[:：]?\\s*\\d{4,8})").containsMatchIn(text) -> NotificationCategory.OTP
            Regex("(转账|轉帳|付款|收款|到账|到賬|消费|消費|扣款|退款|入账|入賬|余额|餘額|账单|帳單|payment|transfer)").containsMatchIn(text) -> NotificationCategory.FUNDS
            Regex("(会议|會議|提醒|待办|待辦|截止|日程|预约|預約|记得|記得|deadline|todo)").containsMatchIn(text) -> NotificationCategory.TODO
            Regex("(促销|促銷|优惠|優惠|折扣|限时|限時|秒杀|秒殺|领取|領取|活动|活動|会员日|會員日|广告|廣告)").containsMatchIn(text) -> NotificationCategory.MARKETING
            Regex("(消息|回复|回覆|评论|評論|点赞|點讚|私信|好友|群聊|群組)").containsMatchIn(text) -> NotificationCategory.SOCIAL
            Regex("(更新|升级|升級|电量|電量|内存|記憶體|网络|網路|系统|系統|安全)").containsMatchIn(text) -> NotificationCategory.SYSTEM
            else -> NotificationCategory.OTHER
        }
    }

    companion object {
        /**
         * 2.1.1 P1-16：分类/提取前的统一归一化——
         * NFKC 全角→半角、剥离零宽字符、去除多余空白并转小写。
         * 简体/繁体关键词在正则里并列覆盖（驗證碼 / 動態密碼 / 轉帳 …）。
         */
        fun normalizeForScan(raw: String): String {
            val nfkc = java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFKC)
            return nfkc.replace(Regex("[\\u200B-\\u200D\\uFEFF]"), "")
                .replace(Regex("[\\s\\u3000]+"), " ")
                .lowercase()
        }
    }

    fun suggestAction(n: BrainNotification): String = when (classify(n)) {
        NotificationCategory.OTP -> "提取验证码并暂存 60 秒，不写入永久库"
        NotificationCategory.TODO -> "写入今日待办并设置提醒"
        NotificationCategory.FUNDS -> "仅做摘要播报；涉及转账/支付时触发高危确认"
        NotificationCategory.SOCIAL -> "聚合到消息摘要，不打断当前任务"
        NotificationCategory.MARKETING -> "直接折叠进营销箱，不提醒"
        NotificationCategory.SYSTEM -> "检查是否需要更新或清理，低优先级处理"
        NotificationCategory.OTHER -> "静默归档"
    }

    fun summarize(list: List<BrainNotification>): String {
        if (list.isEmpty()) return "暂无通知"
        val grouped = list.groupBy { classify(it) }
        return grouped.entries.joinToString("；") { (cat, items) ->
            "${cat.label} ${items.size} 条"
        }
    }

    fun htmlToText(html: String): String = html.replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()
}
