package com.shadow.allthings.core

/**
 * 批次 F4：纯文本压缩规则（原 FourStageQuest.heuristicCondense）。
 * 只做确定性句子筛选，不依赖 Android / 运行时；app 的 FourStageQuest 与 :feature:browser 共用同一实现。
 */
object TextCondense {

    /** 取前 4 个有效句（每句超过 8 字），无有效句时截前 600 字。 */
    fun heuristicCondense(text: String): String {
        val sentences = text.split('。', '！', '？', '\n', '.')
            .map { it.trim() }
            .filter { it.length > 8 }
        if (sentences.isEmpty()) return text.take(600)
        return sentences.take(4).joinToString("。") + "。"
    }
}
