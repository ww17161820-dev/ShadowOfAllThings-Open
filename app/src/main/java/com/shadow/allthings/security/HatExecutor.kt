package com.shadow.allthings.security

import android.content.Context
import android.content.pm.PackageManager
import android.util.Base64
import java.net.InetAddress
import java.security.MessageDigest

/**
 * 五客的真实执行器。
 *
 * 全部动作都是本机可复核的确定性操作，不做任何"看起来成功"的假装：
 *  - 白客：对给定代码 / 动作描述做本地静态安全审计（SkillScanner 同源规则）；
 *  - 灰客：读取已安装应用的权限清单，统计高风险权限（只读本机，不越权）；
 *  - 黑客：仅在授权演练下做非破坏性连通性探测（HTTP HEAD），不发起攻击；
 *  - 红客：解析 IOC（域名/IP）并固定证据（解析结果 + SHA-256）；
 *  - 极客：解析十六进制 / Base64 样本片段并计算指纹。
 *
 * 独立校验由 [verify] 重新计算证据，不复用执行时的结论。
 */
object HatExecutor {

    fun execute(context: Context, request: HatRequest): HatResult = when (request.kind) {
        HatKind.WHITE -> white(request)
        HatKind.GREY -> grey(context, request)
        HatKind.BLACK -> black(request)
        HatKind.RED -> red(request)
        HatKind.GEEK -> geek(request)
    }

    fun verify(context: Context, request: HatRequest, result: HatResult): Boolean = when (request.kind) {
        HatKind.WHITE -> {
            val rescan = SkillScanner.scan(request.action)
            result.evidence.contains("规则命中") && result.evidence.contains(rescan.risk.name)
        }
        HatKind.GREY -> {
            val exists = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("HatExecutor") {
                context.packageManager.getApplicationInfo(request.target.trim(), 0)
                true
            }.getOrDefault(false)
            exists == result.ok
        }
        HatKind.BLACK -> verifyHttp(request.target)
        HatKind.RED -> {
            val digest = sha256(request.target.trim().lowercase())
            result.evidence.contains(digest)
        }
        HatKind.GEEK -> {
            val digest = sha256(request.action.trim())
            result.evidence.contains(digest)
        }
    }

    // ---------------------------------------------------------------- 白客

    private fun white(request: HatRequest): HatResult {
        val verdict = SkillScanner.scan(request.action)
        val evidence = "规则命中=${verdict.hits.joinToString("|").ifBlank { "无" }}｜风险=${verdict.risk}"
        return HatResult(
            ok = !verdict.blocked,
            detail = if (verdict.blocked) {
                "静态审计发现高危模式：${verdict.hits.joinToString("、")}"
            } else {
                "静态审计完成：${verdict.label}"
            },
            evidence = evidence
        )
    }

    // ---------------------------------------------------------------- 灰客

    private fun grey(context: Context, request: HatRequest): HatResult {
        val pkg = request.target.trim()
        val info = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("HatExecutor") {
            context.packageManager.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS)
        }.getOrNull() ?: return HatResult(false, "目标应用未安装：$pkg", "package=missing")

        val dangerous = ArrayList<String>()
        info.requestedPermissions?.forEach { perm ->
            val level = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("HatExecutor") {
                context.packageManager.getPermissionInfo(perm, 0).protectionLevel
            }.getOrDefault(0)
            val isDangerous = (level and
                (android.content.pm.PermissionInfo.PROTECTION_DANGEROUS or
                    android.content.pm.PermissionInfo.PROTECTION_SIGNATURE)) != 0
            if (isDangerous) dangerous.add(perm.substringAfterLast('.'))
        }
        val evidence = "pkg=$pkg｜perm=${dangerous.size}｜${dangerous.take(8).joinToString(",")}"
        return HatResult(
            ok = true,
            detail = if (dangerous.isEmpty()) "未发现危险权限申请" else
                "发现 ${dangerous.size} 项高权限申请：" + dangerous.take(6).joinToString("、"),
            evidence = evidence
        )
    }

    // ---------------------------------------------------------------- 黑客

    private fun black(request: HatRequest): HatResult {
        val url = normalizedUrl(request.target)
        val code = httpHead(url) ?: return HatResult(false, "目标不可达或探测被拒绝：$url", "HTTP=none")
        return HatResult(
            ok = code in 100..599,
            detail = "授权演练：非破坏性探测完成，响应码 $code",
            evidence = "HTTP=$code｜url=$url"
        )
    }

    private fun verifyHttp(target: String): Boolean {
        val code = httpHead(normalizedUrl(target)) ?: return false
        return code in 100..599
    }

    private fun normalizedUrl(target: String): String {
        val t = target.trim()
        return if (t.startsWith("http://", true) || t.startsWith("https://", true)) t else "https://$t"
    }

    private fun httpHead(url: String): Int? = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("HatExecutor") {
        // 2.0.5：统一接入 openValidated（逐跳校验 + 落点 DNS 二次核验 + 锁 IP + 禁自动重定向）
        val conn = LanOnlyPolicy.openValidated(url, "HEAD", timeoutMs = 6000)
        conn.setRequestProperty("User-Agent", "ShadowOfAllThings/1.9 (authorized-drill)")
        try {
            conn.responseCode
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

    // ---------------------------------------------------------------- 红客

    private fun red(request: HatRequest): HatResult {
        val ioc = request.target.trim()
        val addrs = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("HatExecutor") {
            InetAddress.getAllByName(ioc).joinToString(",") { it.hostAddress ?: "" }
        }.getOrDefault("")
        val digest = sha256(ioc.lowercase())
        val evidence = "addrs=$addrs｜sha256=$digest"
        return HatResult(
            ok = addrs.isNotBlank(),
            detail = if (addrs.isBlank()) "无法解析该 IOC，证据仅保留指纹" else
                "IOC 解析完成：$addrs",
            evidence = evidence
        )
    }

    // ---------------------------------------------------------------- 极客

    private fun geek(request: HatRequest): HatResult {
        val raw = request.action.trim()
        val bytes = decodeSample(raw)
        val digest = sha256(raw)
        val preview = bytes?.take(24)?.joinToString(" ") {
            String.format("%02X", it)
        }.orEmpty()
        val evidence = "sha256=$digest｜bytes=${bytes?.size ?: 0}｜preview=$preview"
        return HatResult(
            ok = bytes != null && bytes.isNotEmpty(),
            detail = if (bytes == null) "样本片段无法识别（支持十六进制 / Base64 / 纯文本）"
            else "样本解析完成：${bytes.size} 字节，预览 $preview",
            evidence = evidence
        )
    }

    private fun decodeSample(raw: String): ByteArray? {
        if (raw.isBlank()) return null
        val hex = raw.replace(Regex("[\\s:]"), "")
        if (hex.length % 2 == 0 && hex.matches(Regex("[0-9a-fA-F]+"))) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("HatExecutor") {
                return ByteArray(hex.length / 2) { i ->
                    hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
                }
            }
        }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("HatExecutor") {
            val decoded = Base64.decode(raw, Base64.DEFAULT)
            if (decoded.isNotEmpty()) return decoded
        }
        return raw.toByteArray(Charsets.UTF_8)
    }

    private fun sha256(text: String): String = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("HatExecutor") {
        MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { String.format("%02x", it) }
    }.getOrDefault("")
}
