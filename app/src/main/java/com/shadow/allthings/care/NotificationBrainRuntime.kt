package com.shadow.allthings.care

import com.shadow.allthings.core.CapabilityGuard
import com.shadow.allthings.core.ShadowRuntime
import com.shadow.allthings.data.CareerCard
import kotlinx.coroutines.launch
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 通知栏大脑托管运行态：真实接收系统通知事件流，分类、提取验证码/取件码、匹配并触发职业卡。
 * 捕获的验证码/取件码只存在内存（用完即焚），不落盘。
 */
object NotificationBrainRuntime {

    data class Captured(
        val pkg: String,
        val title: String,
        val text: String,
        val category: String,
        val code: String?,
        val at: Long = System.currentTimeMillis()
    )

    private val brain = NotificationBrain()
    private val recent = CopyOnWriteArrayList<Captured>()

    /** 验证码 / 取件码短期槽：只存内存，60 秒自动失效，用完即焚，绝不落盘。 */
    private val codeSlots = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Long>>()

    /** 动作链冷却：8 秒内同一批通知只触发一次，杜绝通知风暴拉起动作链。 */
    private var lastTriggerAt: Long = 0L

    /**
     * 2.0.5：验证码定时清理器。
     * 每 5 秒扫一次，60 秒到期的验证码/取件码从 codeSlots、lastCaptured、recent 里彻底销毁，
     * 而不是等下一次通知进来才顺手 prune（否则用户不开新通知时验证码会一直留在内存里）。
     */
    private val cleaner = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "shadow-otp-cleaner").apply { isDaemon = true }
    }
    @Volatile private var cleanerStarted = false

    private fun ensureCleaner() {
        if (cleanerStarted) return
        synchronized(this) {
            if (cleanerStarted) return
            cleanerStarted = true
            runCatching {
                cleaner.scheduleWithFixedDelay(
                    { runCatching { purgeExpired(System.currentTimeMillis()) } },
                    5L, 5L, java.util.concurrent.TimeUnit.SECONDS
                )
            }
        }
    }

    /** 到期的验证码从全部内存槽位彻底销毁（测试可直接注入 now）。 */
    fun purgeExpired(now: Long = System.currentTimeMillis()) {
        codeSlots.entries.removeAll { it.value.second < now }
        val lc = lastCaptured
        if (lc?.code != null && now - lc.at >= CODE_TTL_MS) lastCaptured = lc.copy(code = null)
        for (i in recent.indices) {
            val c = recent[i]
            if (c.code != null && now - c.at >= CODE_TTL_MS) recent[i] = c.copy(code = null)
        }
    }

    /** 仅供单测：注入一条带验证码的内存槽，不做任何 Android 依赖初始化。 */
    fun seedCodeForTest(pkg: String, code: String, at: Long = System.currentTimeMillis()) {
        codeSlots[pkg] = code to (at + CODE_TTL_MS)
        val c = Captured(pkg, "测试通知", "验证码 $code", "验证码", code, at)
        recent.add(c)
        while (recent.size > 30) recent.removeAt(0)
        lastCaptured = c
    }

    @Volatile var lastCaptured: Captured? = null
        private set
    @Volatile var lastCareerCard: CareerCard? = null
        private set
    @Volatile var totalEvents: Int = 0
        private set
    @Volatile var lastTriggerNote: String = ""
        private set
    @Volatile var listenerConnected: Boolean = false

    fun onPosted(pkg: String, title: String, text: String, runtime: ShadowRuntime? = null) {
        totalEvents++
        ensureCleaner()
        if (!CapabilityGuard.isOn("notification_brain")) return
        if (title.isBlank() && text.isBlank()) return
        // 可选目标应用范围过滤：留空 = 全机默认可用；配置后只处理命中的包
        if (!targetAllowed(pkg, runtime)) return
        val notification = BrainNotification(pkg, title, text)
        val category = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("NotificationBrainRuntime") { brain.classify(notification) }.getOrDefault(NotificationCategory.OTHER)
        val code = extractCode(text, category)
        val captured = Captured(pkg, title, text.take(300), category.label, code)
        lastCaptured = captured
        recent.add(captured)
        while (recent.size > 30) recent.removeAt(0)
        // 验证码 / 取件码只进内存短期槽（60 秒后自动销毁），绝不写入持久库
        if (code != null) {
            pruneCodeSlots()
            codeSlots[pkg] = code to (System.currentTimeMillis() + CODE_TTL_MS)
        }
        // 跨应用记忆图谱持久化：只落非敏感事件节点，验证码/取件码永不落盘
        if (code == null) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("NotificationBrainRuntime") {
                if (runtime != null && runtime.ready) {
                    val nodeId = "notif-${pkg}-${System.currentTimeMillis()}"
                    runtime.crossAppMemory.remember(
                        nodeId, pkg, category.label, title.ifBlank { text }.take(80)
                    )
                }
            }
        }
        if (code == null && category == NotificationCategory.OTHER) return
        triggerCareerCard(captured, runtime)
    }

    /** 目标应用过滤：留空或读取失败一律按「全机可用」处理，保证默认可达。 */
    private fun targetAllowed(pkg: String, runtime: ShadowRuntime?): Boolean {
        val raw = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("NotificationBrainRuntime") {
            if (runtime != null && runtime.ready) {
                runtime.settings.notifyBrainTargets
            } else ""
        }.getOrDefault("")
        if (raw.isBlank()) return true
        val targets = raw.split(',', ' ', ';', '，', '；').map { it.trim() }.filter { it.isNotEmpty() }
        if (targets.isEmpty()) return true
        return targets.any { pkg.equals(it, true) || pkg.startsWith(it, true) }
    }

    /** 取出并立刻销毁某个应用的验证码（用完即焚）；超过 60 秒视为已失效。 */
    fun redeemCode(pkg: String): String? {
        val slot = codeSlots.remove(pkg) ?: return null
        return if (System.currentTimeMillis() <= slot.second) slot.first else null
    }

    private fun pruneCodeSlots() {
        val now = System.currentTimeMillis()
        codeSlots.entries.removeAll { it.value.second < now }
    }

    fun pendingCodeCount(): Int {
        pruneCodeSlots()
        return codeSlots.size
    }

    private fun extractCode(text: String, category: NotificationCategory): String? {
        // 2.1.1 P1-16：先做 NFKC/去零宽/简繁并列归一化，再只在 OTP 关键词紧邻上下文里取码
        val t = NotificationBrain.normalizeForScan(text)
        val otp = category == NotificationCategory.OTP ||
            Regex("(验证码|驗證碼|校验码|校驗碼|动态密码|動態密碼|登录码|登錄碼|verification code|login code|\\botp\\b|\\bpin\\b)").containsMatchIn(t)
        if (otp) {
            val near = Regex(
                "(验证码|驗證碼|校验码|校驗碼|动态密码|動態密碼|登录码|登錄碼|verification code|login code|otp|pin)" +
                    "[^0-9]{0,12}(\\d{4,8})"
            ).find(t)?.groupValues?.get(2)
            val candidate = near ?: Regex("(?<!\\d)(\\d{4,8})(?!\\d)").find(t)?.value
            if (candidate != null && !isOtpNoise(t, candidate)) return candidate
        }
        if (t.contains("取件") || t.contains("快递") || t.contains("驿站")) {
            Regex("(?:取件码|取货码|提货码|凭)\\s*[:：]?\\s*([A-Za-z0-9-]{3,10})").find(t)
                ?.let { return it.groupValues[1] }
            Regex("(?<!\\d)(\\d{4,8})(?!\\d)").find(t)?.let { return it.value }
        }
        return null
    }

    /** 排除年份（2026 年）、银行卡尾号（尾号 6222）、金额（100 元）被误当成验证码。 */
    private fun isOtpNoise(text: String, code: String): Boolean {
        if (code.length == 4 && (code.startsWith("19") || code.startsWith("20")) &&
            Regex(Regex.escape(code) + "\\s*年").containsMatchIn(text)
        ) return true
        if (Regex("尾号\\s*" + Regex.escape(code)).containsMatchIn(text)) return true
        if (Regex(Regex.escape(code) + "\\s*(元|块|万|美元)").containsMatchIn(text)) return true
        return false
    }

    private fun triggerCareerCard(c: Captured, runtime: ShadowRuntime?) {
        // 冷却防抖：通知风暴（连续多条）不反复拉起动作链
        val now = System.currentTimeMillis()
        if (now - lastTriggerAt < TRIGGER_COOLDOWN_MS) return
        lastTriggerAt = now
        val query = when {
            c.text.contains("取件") || c.text.contains("快递") || c.text.contains("驿站") -> "取件"
            c.category == "验证码" || c.text.contains("验证码") -> "验证码"
            else -> c.category
        }
        val card = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("NotificationBrainRuntime") {
            val rt = runtime ?: return@runCatching null
            val hit = rt.careers.search(query, limit = 1).firstOrNull()
            hit ?: rt.careers.search("通知", limit = 1).firstOrNull()
        }.getOrNull()
        if (card != null) {
            lastCareerCard = card
            lastTriggerNote = "已捕获${c.category}${c.code?.let { "（验证码仅内存保留 60 秒）" } ?: ""}，" +
                "提示可用职业卡：${card.name}（需用户手动执行）"
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("NotificationBrainRuntime") {
                runtime?.let { it.memory.audit("通知大脑", lastTriggerNote) }
                com.shadow.allthings.bus.NerveBus.emit(
                    com.shadow.allthings.bus.NerveBus.Kind.SYSTEM, "NotificationBrain", lastTriggerNote
                )
            }
            // P1-1：通知只是「提示」，绝不自动搜库拉起 SCRIPT/CHAT/HTTP 或无障碍动作链。
            // 任何执行动作都必须由用户显式发起，且经过 ExecutionGateway 与本机确认。
        }
    }

    fun recent(limit: Int = 10): List<Captured> = recent.takeLast(limit)

    private const val CODE_TTL_MS = 60_000L
    private const val TRIGGER_COOLDOWN_MS = 8_000L
}
