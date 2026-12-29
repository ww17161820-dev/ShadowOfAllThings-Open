package com.shadow.allthings.ui.controllers

import com.shadow.allthings.BuildConfig
import com.shadow.allthings.core.ReleaseChecker
import com.shadow.allthings.diagnostics.ErrorCenter

/**
 * GitHub 私人仓库 Release 版本检测控制器（委托 [ReleaseChecker] 做解析与比较）。
 */
object UpdateController {

    fun check(token: String = ""): ReleaseChecker.CheckResult {
        val (json, error) = ReleaseChecker.fetchLatestJson(token)
        if (json.isNullOrBlank()) {
            return ReleaseChecker.CheckResult(
                hasUpdate = false,
                latestTag = "",
                current = BuildConfig.VERSION_NAME,
                summary = "版本检测未获取到远端信息：$error（不影响本地使用）"
            )
        }
        val release = ReleaseChecker.parseRelease(json)
            ?: return ReleaseChecker.CheckResult(
                hasUpdate = false,
                latestTag = "",
                current = BuildConfig.VERSION_NAME,
                summary = "远端 Release 数据解析失败"
            )
        val result = ReleaseChecker.evaluate(release, BuildConfig.VERSION_NAME)
        ErrorCenter.runCatching("UpdateController") {
            com.shadow.allthings.runtime.AuditFlow.record("update", "检查版本", result.summary)
        }
        return result
    }
}
