package com.shadow.allthings.data

import com.shadow.allthings.core.CapabilityGuard
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class FetchedSkill(
    val name: String,
    val summary: String,
    val body: String,
    val url: String,
    val source: String
)

/**
 * 运行期全网技能补给：按需真实检索 GitHub 仓库与 ClawSkills/ClawHub 的 SKILL.md，
 * 抓取后写入用户加密库 skilldex 并参与检索。
 */
object SkillWebFetcher {

    /**
     * 私有模式闸门（依赖倒置）：由装配层注入，默认关闭；data 层不反向依赖全局装配单例。
     */
    @Volatile
    var privateMode: () -> Boolean = { false }

    private const val UA = "ShadowOfAllThings/1.16.4 (Android; skill-supplement)"

    fun fetch(query: String, limit: Int = 6): Result<List<FetchedSkill>> {
        if (!CapabilityGuard.isOn("web_skills")) return Result.failure(IllegalStateException("全网技能库能力卡已关闭"))
        if (runCatching { privateMode() }.getOrDefault(false)) {
            return Result.failure(IllegalStateException("私有模式已开启，禁止联网"))
        }
        val q = query.trim().ifBlank { "skills" }
        val out = ArrayList<FetchedSkill>()
        val errors = ArrayList<String>()
        // 1) GitHub 仓库检索 + README 正文
        runCatching {
            val url = "https://api.github.com/search/repositories?q=" +
                URLEncoder.encode(q, "UTF-8") + "&per_page=" + limit.coerceIn(1, 10).toString()
            val json = get(url, "application/vnd.github+json")
            val items = JSONObject(json).optJSONArray("items")
            if (items != null) {
                for (i in 0 until items.length()) {
                    val repo = items.optJSONObject(i) ?: continue
                    val full = repo.optString("full_name")
                    if (full.isBlank()) continue
                    val desc = repo.optString("description").ifBlank { repo.optString("html_url") }
                    val branch = repo.optString("default_branch", "main").ifBlank { "main" }
                    val readme = runCatching {
                        get("https://raw.githubusercontent.com/$full/$branch/README.md", "text/plain")
                    }.getOrNull()?.takeIf { it.length > 60 }
                    out.add(
                        FetchedSkill(
                            name = full.substringAfter('/').replace('-', ' ').replace('_', ' '),
                            summary = desc.take(160),
                            body = (readme ?: "# $full\n$desc").take(1200),
                            url = "https://github.com/$full",
                            source = "github"
                        )
                    )
                }
            }
        }.onFailure { errors.add("github:${it.message ?: it.javaClass.simpleName}") }

        // 2) ClawHub 搜索 + ClawSkills SKILL.md 镜像
        runCatching {
            val html = get("https://clawhub.ai/search?q=" + URLEncoder.encode(q, "UTF-8"), "text/html")
            val regex = Regex("href=\"/+([A-Za-z0-9._-]+)/([A-Za-z0-9._-]+)\"")
            val seen = HashSet<String>()
            regex.findAll(html).map { it.groupValues[1] to it.groupValues[2] }
                .filter { (a, b) -> a !in setOf("search", "skills", "docs", "login", "about") && b.isNotBlank() }
                .take(limit)
                .forEach { (owner, name) ->
                    val key = "$owner/$name"
                    if (!seen.add(key)) return@forEach
                    val md = runCatching {
                        get("https://clawskills.sh/skills-markdown/$owner/$name.md", "text/markdown")
                    }.getOrNull()?.takeIf { it.length > 40 } ?: return@forEach
                    out.add(
                        FetchedSkill(
                            name = name.replace('-', ' '),
                            summary = md.lines().firstOrNull { it.startsWith("# ") }
                                ?.removePrefix("# ")?.trim() ?: name,
                            body = md.take(1200),
                            url = "https://clawhub.ai/$owner/$name",
                            source = "clawhub"
                        )
                    )
                }
        }.onFailure { errors.add("clawhub:${it.message ?: it.javaClass.simpleName}") }

        // 3) MCP Registry：拉取新技能与设备协议适配脚本
        runCatching {
            val json = get(
                "https://registry.modelcontextprotocol.io/v0/servers?search=" +
                    URLEncoder.encode(q, "UTF-8"),
                "application/json"
            )
            val root = JSONObject(json)
            val arr = root.optJSONArray("servers") ?: root.optJSONArray("data")
            if (arr != null) {
                for (i in 0 until minOf(arr.length(), limit)) {
                    val wrapper = arr.optJSONObject(i) ?: continue
                    val s = wrapper.optJSONObject("server") ?: wrapper
                    val fullName = s.optString("name")
                    if (fullName.isBlank()) continue
                    val name = fullName.substringAfter('/').replace('-', ' ').replace('_', ' ')
                    val desc = s.optString("description").ifBlank { "MCP Registry 技能/协议适配器：$fullName" }
                    val repo = s.optJSONObject("repository")?.optString("url").orEmpty()
                    val version = s.optString("version")
                    out.add(
                        FetchedSkill(
                            name = name,
                            summary = desc.take(160),
                            body = ("# $fullName\n$desc\nprotocol: MCP Registry\n" +
                                (if (version.isNotBlank()) "version: $version\n" else "") +
                                (if (repo.isNotBlank()) "repo: $repo\n" else "")).take(1200),
                            url = repo.ifBlank { "https://registry.modelcontextprotocol.io/v0/servers" },
                            source = "mcp"
                        )
                    )
                }
            }
        }.onFailure { errors.add("mcp-registry:${it.message ?: it.javaClass.simpleName}") }

        val dedup = out.distinctBy { it.url }.take(limit)
        return if (dedup.isEmpty()) {
            Result.failure(IllegalStateException("联网技能检索为空（${errors.joinToString("; ")}）"))
        } else Result.success(dedup)
    }

    fun probe(): Pair<Boolean, String> {
        if (!CapabilityGuard.isOn("web_skills")) return false to "全网技能库能力卡已关闭"
        return runCatching {
            val json = get("https://api.github.com/rate_limit", "application/vnd.github+json")
            val remaining = JSONObject(json).optJSONObject("resources")
                ?.optJSONObject("core")?.optInt("remaining", -1) ?: -1
            if (remaining >= 0) true to "GitHub API 可达（剩余额度 $remaining）"
            else false to "GitHub API 返回异常"
        }.getOrElse { false to "联网失败：${it.message ?: it.javaClass.simpleName}" }
    }

    private fun get(url: String, accept: String): String {
        // 逐跳校验 + DNS 二次核验，禁止被 302 带到公网明文；
        // 按 RetryPolicy 只对瞬时故障（429/408/502/503/504、超时、连接重置）退避重试，4xx 逻辑错立即失败。
        val policy = RetryPolicy()
        var attempt = 0
        var last: Exception? = null
        while (attempt < policy.maxAttempts) {
            var conn: HttpURLConnection? = null
            var code: Int? = null
            try {
                conn = com.shadow.allthings.security.LanOnlyPolicy.openValidated(url, "GET", 4500)
                conn.setRequestProperty("User-Agent", UA)
                conn.setRequestProperty("Accept", accept)
                code = conn.responseCode
                if (code !in 200..299) throw IllegalStateException("HTTP $code")
                return conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
            } catch (e: Exception) {
                last = e
                if (!policy.shouldRetry(code, e, attempt)) throw e
                runCatching { Thread.sleep(policy.delayMs(attempt)) }
                attempt++
            } finally {
                runCatching { conn?.disconnect() }
            }
        }
        throw last ?: IllegalStateException("联网失败")
    }
}
