package com.shadow.allthings.dialog

/**
 * 语音识别同音纠错：中文识别常把"微信"听成"威信"、"截屏"听成"接屏"，
 * 不纠正的话规则命中了错字，用户会觉得"它听不懂"。
 * 只做高置信度的固定替换，不动其它字——宁可少改，不能改错。
 */
object SpeechFixups {

    private val MAP = listOf(
        "威信" to "微信", "维信" to "微信", "违信" to "微信",
        "支付保" to "支付宝", "支付包" to "支付宝",
        "逗音" to "抖音", "都音" to "抖音",
        "射置" to "设置", "设制" to "设置",
        "接屏" to "截屏", "截频" to "截屏",
        "通知兰" to "通知栏", "通知拦" to "通知栏",
        "回桌棉" to "回桌面", "回卓面" to "回桌面",
        "桌棉" to "桌面", "桌免" to "桌面",
        "上化" to "上滑", "下化" to "下滑",
        "权现" to "权限", "全限" to "权限",
        "之识库" to "知识库", "知识裤" to "知识库",
        "技能够" to "技能卡", "技能咔" to "技能卡",
        "风云之影" to "影子意识", "万悟之影" to "影子意识"
    )

    fun fix(text: String): String {
        var out = text
        MAP.forEach { (wrong, right) ->
            if (out.contains(wrong)) out = out.replace(wrong, right)
        }
        return out
    }
}
