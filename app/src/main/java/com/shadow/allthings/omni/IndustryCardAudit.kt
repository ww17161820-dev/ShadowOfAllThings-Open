package com.shadow.allthings.omni

import android.content.Context
import com.shadow.allthings.data.IndustryCardRepository
import com.shadow.allthings.script.PythonRuntime

/**
 * 97 张行业卡脚本全量实跑（F4 强制门禁）。
 *
 * 真实读取 assets/industry/industry_cards.pack，把每一张卡的 Python 脚本交给
 * Chaquopy 沙箱（shadow_runtime，白名单模块 + 步数/时间双上限）逐张执行，
 * 校验每张卡都打印「行业卡执行回执 <代码>」。任何一张失败都如实计入 failures，
 * 绝不用静态条数背书。
 */
object IndustryCardAudit {

    data class Result(
        val passed: Int,
        val total: Int,
        val failures: List<String>,
        val message: String
    )

    suspend fun run(context: Context, onProgress: ((Int, Int) -> Unit)? = null): Result {
        val cards = IndustryCardRepository(context).all()
        if (cards.size != 97) {
            return Result(0, cards.size, listOf("行业卡资产不是 97 张：${cards.size}"),
                "行业卡脚本全量实跑失败：资产不是 97 张（实际 ${cards.size}）")
        }
        if (!PythonRuntime.ensureStarted(context)) {
            val reason = PythonRuntime.unavailableReason(context)
            return Result(0, cards.size, listOf(reason), "行业卡脚本全量实跑未执行：$reason")
        }
        val failures = ArrayList<String>()
        var passed = 0
        cards.forEachIndexed { index, card ->
            val out = PythonRuntime.run(context, card.script, 6000)
            val receipt = "行业卡执行回执 ${card.code}"
            if (out.ok && out.output.contains(receipt)) {
                passed++
            } else {
                val err = out.error.ifBlank { out.output }.replace('\n', ' ').take(90)
                failures.add("${card.code} ${card.name}：$err")
            }
            onProgress?.invoke(index + 1, cards.size)
        }
        val ok = failures.isEmpty() && passed == 97
        val message = buildString {
            append("行业卡脚本全量实跑：").append(if (ok) "97/97 全绿" else "$passed/97")
            append("（真实 Chaquopy 沙箱逐张执行，每张输出「行业卡执行回执」）")
            if (!ok) append("\n未通过：").append(failures.take(6).joinToString("；"))
        }
        return Result(passed, cards.size, failures, message)
    }
}
