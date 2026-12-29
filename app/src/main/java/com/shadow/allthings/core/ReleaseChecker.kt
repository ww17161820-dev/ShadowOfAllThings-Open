package com.shadow.allthings.core

import org.json.JSONObject

/**
 * GitHub 私人仓库 Release 版本检测器（纯解析逻辑 + 可选 Token 拉取）。
 * 默认检查 https://api.github.com/repos/ww17161820-dev/ShadowOfAllThings-Open/releases/latest ；
 * 私有仓库可传入只读 Token；无网络/无权限时返回可读降级提示，绝不阻塞主流程。
 */
object ReleaseChecker {

    const val REPO = "ww17161820-dev/ShadowOfAllThings-Open"
    const val API_LATEST = "https://api.github.com/repos/$REPO/releases/latest"

    data class Asset(val name: String, val size: Long, val digest: String, val url: String)

    data class Release(
        val tag: String,
        val name: String,
        val htmlUrl: String,
        val publishedAt: String,
        val prerelease: Boolean,
        val body: String,
        val assets: List<Asset>
    )

    data class CheckResult(
        val hasUpdate: Boolean,
        val latestTag: String,
        val current: String,
        val summary: String,
        val release: Release? = null
    )

    fun parseRelease(json: String): Release? = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ReleaseChecker") {
        val obj = JSONObject(json)
        val assets = ArrayList<Asset>()
        val arr = obj.optJSONArray("assets")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val a = arr.optJSONObject(i) ?: continue
                assets.add(
                    Asset(
                        name = a.optString("name"),
                        size = a.optLong("size", 0L),
                        digest = a.optString("digest"),
                        url = a.optString("browser_download_url")
                    )
                )
            }
        }
        Release(
            tag = obj.optString("tag_name"),
            name = obj.optString("name").ifBlank { obj.optString("tag_name") },
            htmlUrl = obj.optString("html_url"),
            publishedAt = obj.optString("published_at"),
            prerelease = obj.optBoolean("prerelease", false),
            body = obj.optString("body"),
            assets = assets
        )
    }.getOrNull()

    /** 提取版本数字序列：v1.16.9-ultra / 1.16.9-ultra → [1,16,9]。 */
    fun versionParts(tag: String): List<Int> =
        Regex("\\d+").findAll(tag).map { it.value.toIntOrNull() ?: 0 }.take(3).toList()

    /** 版本比较：>0 表示 a 比 b 新。 */
    fun compare(a: String, b: String): Int {
        val pa = versionParts(a)
        val pb = versionParts(b)
        val size = maxOf(pa.size, pb.size, 1)
        for (i in 0 until size) {
            val x = pa.getOrElse(i) { 0 }
            val y = pb.getOrElse(i) { 0 }
            if (x != y) return x.compareTo(y)
        }
        return 0
    }

    fun isNewer(latestTag: String, current: String): Boolean =
        latestTag.isNotBlank() && compare(latestTag, current) > 0

    fun evaluate(release: Release, current: String): CheckResult {
        val newer = isNewer(release.tag, current)
        val apk = release.assets.firstOrNull { it.name.endsWith(".apk", ignoreCase = true) }
        val assetText = if (apk != null) {
            val digestPart = if (apk.digest.isNotBlank()) "，${apk.digest}" else ""
            "；资产：${apk.name}（${apk.size} 字节$digestPart）"
        } else ""
        val summary = if (newer) {
            "发现新版本 ${release.tag}（当前 $current）$assetText"
        } else {
            "已是最新版本（当前 $current / 远端 ${release.tag}）"
        }
        return CheckResult(newer, release.tag, current, summary, release)
    }

    /** 拉取最新 Release JSON；失败返回 null 与原因。网络调用只应在 IO 线程执行。 */
    fun fetchLatestJson(token: String = "", timeoutMs: Int = 8000): Pair<String?, String> {
        return com.shadow.allthings.diagnostics.ErrorCenter.runCatching("ReleaseChecker") {
            val conn = com.shadow.allthings.security.LanOnlyPolicy.openValidated(API_LATEST, "GET", timeoutMs).apply {
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "ShadowOfAllThings-UpdateChecker")
                if (token.isNotBlank()) setRequestProperty("Authorization", "Bearer $token")
            }
            try {
                val code = conn.responseCode
                if (code == 200) {
                    val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    text to "ok"
                } else if (code == 404) {
                    null to "未找到 Release（仓库为私有或无公开发布）：HTTP 404"
                } else if (code == 401 || code == 403) {
                    null to "GitHub API 鉴权失败或限流：HTTP $code（私有仓库需提供只读 Token）"
                } else {
                    null to "GitHub API 返回 HTTP $code"
                }
            } finally {
                conn.disconnect()
            }
        }.getOrElse { null to "版本检测失败：${it.message ?: it.javaClass.simpleName}" }
    }
}
