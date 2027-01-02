package com.shadow.allthings.core

import android.content.Context
import android.content.SharedPreferences

/** 非机密设置走普通偏好；密钥类走 KeystoreVault。 */
class SettingsStore(context: Context, private val vault: KeystoreVault) : com.shadow.allthings.data.SeedVersionStore {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("shadow_settings", Context.MODE_PRIVATE)

    init {
        // v5.2.1 一次性迁移：老版本默认「规则大脑」，升级后统一改为默认开启专属大脑；
        // 只改一次，用户之后仍可在设置页手动关掉。
        if (!prefs.getBoolean("brain_default_on_v521", false)) {
            prefs.edit()
                .putBoolean("model_brain_enabled", true)
                .putBoolean("brain_default_on_v521", true)
                .apply()
        }
    }

    var voiceEnabled: Boolean
        get() = prefs.getBoolean("voice_enabled", true)
        set(value) = prefs.edit().putBoolean("voice_enabled", value).apply()

    var speechRate: Float
        get() = prefs.getFloat("speech_rate", 1.0f)
        set(value) = prefs.edit().putFloat("speech_rate", value.coerceIn(0.5f, 2.0f)).apply()

    var swarmEnabled: Boolean
        get() = prefs.getBoolean("swarm_enabled", true)
        set(value) = prefs.edit().putBoolean("swarm_enabled", value).apply()

    var autoSkillLearn: Boolean
        get() = prefs.getBoolean("auto_skill_learn", true)
        set(value) = prefs.edit().putBoolean("auto_skill_learn", value).apply()

    /** 已注入的预置技能包版本号，0 表示尚未注入。 */
    override var seedSkillsVersion: Int
        get() = prefs.getInt("seed_skills_version", 0)
        set(value) = prefs.edit().putInt("seed_skills_version", value).apply()

    var deviceToken: String
        get() = vault.getSecret("device_token") ?: ""
        set(value) {
            if (value.isBlank()) prefs.edit().remove("secret_device_token").apply()
            else vault.putSecret("device_token", value.trim())
        }

    var lastLanSubnet: String
        get() = prefs.getString("lan_subnet", "") ?: ""
        set(value) = prefs.edit().putString("lan_subnet", value).apply()

    // ---------- Home Assistant ----------

    var haBaseUrl: String
        get() = prefs.getString("ha_base_url", "") ?: ""
        set(value) = prefs.edit().putString("ha_base_url", value.trim()).apply()

    var haToken: String
        get() = vault.getSecret("ha_token") ?: ""
        set(value) {
            if (value.isBlank()) vault.putSecret("ha_token", "")
            else vault.putSecret("ha_token", value.trim())
        }

    // ---------- 离线语音 ----------

    /** 保留兼容设置：优先使用端侧中文识别引擎。 */
    var preferOfflineModel: Boolean
        get() = prefs.getBoolean("prefer_offline_model", true)
        set(value) = prefs.edit().putBoolean("prefer_offline_model", value).apply()

    var lastVisionAt: Long
        get() = prefs.getLong("last_vision_at", 0L)
        set(value) = prefs.edit().putLong("last_vision_at", value).apply()

    // ---------- 引导与自动蒸馏 ----------

    var onboardingDone: Boolean
        get() = prefs.getBoolean("onboarding_done", false)
        set(value) = prefs.edit().putBoolean("onboarding_done", value).apply()

    /** 夜间充电静置时自动复盘错题本。 */
    var dreamEnabled: Boolean
        get() = prefs.getBoolean("dream_enabled", false)
        set(value) = prefs.edit().putBoolean("dream_enabled", value).apply()

    /** 夜间充电静置时按七大知识库四阶轮转自动蒸馏。 */
    var distillAutoEnabled: Boolean
        get() = prefs.getBoolean("distill_auto_enabled", false)
        set(value) = prefs.edit().putBoolean("distill_auto_enabled", value).apply()

    /** 自动蒸馏的轮转游标：库序号 × 四阶。 */
    var distillRotation: Int
        get() = prefs.getInt("distill_rotation", 0)
        set(value) = prefs.edit().putInt("distill_rotation", value).apply()

    /** 联网空闲自动追新的上次触发时间（毫秒），用于 30 分钟节流。 */
    var lastAutoDistillAt: Long
        get() = prefs.getLong("last_auto_distill_at", 0L)
        set(value) = prefs.edit().putLong("last_auto_distill_at", value).apply()

    // ---------- v2.3.5：已彻底下线一切外部云端推理插槽，100% 纯本地运转 ----------

    // ---------- v2.0 多引擎搜索路由（可选配置；默认走 WebView + 免 Key 权威源） ----------

    /** 自建 SearXNG 地址（局域网 http 或公网 https）。 */
    var searchSearxngUrl: String
        get() = prefs.getString("search_searxng_url", "") ?: ""
        set(value) = prefs.edit().putString("search_searxng_url", value.trim()).apply()

    var searchGoogleCx: String
        get() = prefs.getString("search_google_cx", "") ?: ""
        set(value) = prefs.edit().putString("search_google_cx", value.trim()).apply()

    var searchBraveKey: String
        get() = vault.getSecret("search_brave_key") ?: ""
        set(value) { if (value.isBlank()) vault.putSecret("search_brave_key", "") else vault.putSecret("search_brave_key", value.trim()) }

    var searchTavilyKey: String
        get() = vault.getSecret("search_tavily_key") ?: ""
        set(value) { if (value.isBlank()) vault.putSecret("search_tavily_key", "") else vault.putSecret("search_tavily_key", value.trim()) }

    var searchSerperKey: String
        get() = vault.getSecret("search_serper_key") ?: ""
        set(value) { if (value.isBlank()) vault.putSecret("search_serper_key", "") else vault.putSecret("search_serper_key", value.trim()) }

    var searchGoogleKey: String
        get() = vault.getSecret("search_google_key") ?: ""
        set(value) { if (value.isBlank()) vault.putSecret("search_google_key", "") else vault.putSecret("search_google_key", value.trim()) }

    // ---------- v5.1.1：白名单端侧大脑（权重一律外置按需下载，绝不进 APK） ----------

    /** 是否启用模型大脑；v5.2.1 起默认开启专属 2.84GB 端侧大脑，关闭时全部走本地规则大脑。 */
    var modelBrainEnabled: Boolean
        get() = prefs.getBoolean("model_brain_enabled", true)
        set(value) = prefs.edit().putBoolean("model_brain_enabled", value).apply()

    /** 推理端基地址：本机 llama.cpp/MNN 的 OpenAI 兼容服务，或用户自建网关。 */
    var modelBaseUrl: String
        get() = prefs.getString("model_base_url", "") ?: ""
        set(value) = prefs.edit().putString("model_base_url", value.trim()).apply()

    var modelName: String
        get() = prefs.getString("model_name", "qwen0.6b") ?: "qwen0.6b"
        set(value) = prefs.edit().putString("model_name", value.trim()).apply()

    var modelApiKey: String
        get() = vault.getSecret("model_api_key") ?: ""
        set(value) {
            if (value.isBlank()) vault.putSecret("model_api_key", "")
            else vault.putSecret("model_api_key", value.trim())
        }

    var modelMaxTokens: Int
        get() = prefs.getInt("model_max_tokens", 600)
        set(value) = prefs.edit().putInt("model_max_tokens", value.coerceIn(64, 2048)).apply()

    var modelTimeoutMs: Int
        get() = prefs.getInt("model_timeout_ms", 20_000)
        set(value) = prefs.edit().putInt("model_timeout_ms", value.coerceIn(3_000, 60_000)).apply()

    /** 官方发布页下载地址：留空则拒绝下载（不允许无来源权重）。 */
    var modelDownloadUrl: String
        get() = prefs.getString("model_download_url", "") ?: ""
        set(value) = prefs.edit().putString("model_download_url", value.trim()).apply()

    /** 固定的 64 位 SHA-256：留空则拒绝下载（不允许未校验权重）。 */
    var modelPinnedSha256: String
        get() = prefs.getString("model_pinned_sha256", "") ?: ""
        set(value) = prefs.edit().putString("model_pinned_sha256", value.trim()).apply()

    // ---------- 硬件直连 ----------

    /** ROS2 rosbridge WebSocket 地址（如 ws://192.168.1.20:9090）。 */
    var ros2Url: String
        get() = prefs.getString("ros2_url", "") ?: ""
        set(value) = prefs.edit().putString("ros2_url", value.trim()).apply()

    /** 局域网桌面伴随端地址（实现 /health /observe /act 的 http(s) 服务）。 */
    var desktopCompanionUrl: String
        get() = prefs.getString("desktop_companion_url", "") ?: ""
        set(value) = prefs.edit().putString("desktop_companion_url", value.trim()).apply()

    /** 局域网摄像头伴随端地址（http(s)，返回观测摘要/抓拍结果）。 */
    var cameraCompanionUrl: String
        get() = prefs.getString("camera_companion_url", "") ?: ""
        set(value) = prefs.edit().putString("camera_companion_url", value.trim()).apply()

    /** 跨设备灵魂同步配对口令（两端一致才会合并；空则不启动）。 */
    var soulSyncCode: String
        get() = prefs.getString("soul_sync_code", "shadow-soul") ?: "shadow-soul"
        set(value) = prefs.edit().putString("soul_sync_code", value.trim()).apply()

    /** v3.1.1 临时调试反向中继：留空则使用局域网直连；配置后手机主动外连实现 5G/Wi-Fi 可达。 */
    var debugRelayHost: String
        get() = prefs.getString("debug_relay_host", "") ?: ""
        set(value) = prefs.edit().putString("debug_relay_host", value.trim()).apply()

    var debugRelayPort: Int
        get() = prefs.getInt("debug_relay_port", 0)
        set(value) = prefs.edit().putInt("debug_relay_port", value.coerceIn(0, 65535)).apply()

    /** 中继对外暴露的公开地址（如 https://relay.example.com）；与中继服务端模板一致时填入。 */
    var debugRelayPublicUrl: String
        get() = prefs.getString("debug_relay_public_url", "") ?: ""
        set(value) = prefs.edit().putString("debug_relay_public_url", value.trim()).apply()

    /** 是否在局域网扫描时顺带探测 Tailscale 100.64.0.0/10 网段。 */
    var tailscaleEnabled: Boolean
        get() = prefs.getBoolean("tailscale_enabled", true)
        set(value) = prefs.edit().putBoolean("tailscale_enabled", value).apply()

    // ---------- x402 / AP2 协商 ----------

    /** MCP/A2A 对外调用是否要求报价（402 Payment Required）。 */
    var x402Enabled: Boolean
        get() = prefs.getBoolean("x402_enabled", false)
        set(value) = prefs.edit().putBoolean("x402_enabled", value).apply()

    /** 单次调用报价（十进制字符串，如 0.002）。 */
    var x402Price: String
        get() = prefs.getString("x402_price", "0.002") ?: "0.002"
        set(value) = prefs.edit().putString("x402_price", value.trim()).apply()

    /** 收款钱包地址；为空表示未配置结算通道，按「未结算」如实标注。 */
    var x402Wallet: String
        get() = vault.getSecret("x402_wallet") ?: ""
        set(value) {
            if (value.isBlank()) vault.putSecret("x402_wallet", "")
            else vault.putSecret("x402_wallet", value.trim())
        }

    // ---------- 跨端远程下发（MCP / SSH） ----------

    /** 远程桌面 MCP 端点（http/https），为空表示不走 MCP 下发。 */
    var remoteMcpUrl: String
        get() = prefs.getString("remote_mcp_url", "") ?: ""
        set(value) = prefs.edit().putString("remote_mcp_url", value.trim()).apply()

    /** 远程 MCP Bearer 令牌，走 Keystore 包裹。 */
    var remoteMcpToken: String
        get() = vault.getSecret("remote_mcp_token") ?: ""
        set(value) {
            if (value.isBlank()) vault.putSecret("remote_mcp_token", "")
            else vault.putSecret("remote_mcp_token", value.trim())
        }

    /** SSH 目标（user@host），配合系统 ssh 与远端 shadow-desktop helper 下发。 */
    var remoteSshTarget: String
        get() = prefs.getString("remote_ssh_target", "") ?: ""
        set(value) = prefs.edit().putString("remote_ssh_target", value.trim()).apply()

    /** 暗影输入法里的剪贴板哨兵（仅输入法激活时有效，默认关闭）。 */
    var imeClipboardWatch: Boolean
        get() = prefs.getBoolean("ime_clipboard_watch", false)
        set(value) = prefs.edit().putBoolean("ime_clipboard_watch", value).apply()

    /**
     * 通知大脑的目标应用范围过滤（2.0.4 P1-1）：
     * 逗号/空格分隔的包名或包名前缀；留空表示全机可用（默认）。
     */
    var notifyBrainTargets: String
        get() = prefs.getString("notify_brain_targets", "") ?: ""
        set(value) = prefs.edit().putString("notify_brain_targets", value.trim()).apply()

    /** 拟人轨迹：点按/滑动走贝塞尔随机路径，降低被风控识别的概率。 */
    var humanMotion: Boolean
        get() = prefs.getBoolean("human_motion", false)
        set(value) = prefs.edit().putBoolean("human_motion", value).apply()

    /** MCP 服务端口与服务令牌（默认关闭）。 */
    var mcpPort: Int
        get() = prefs.getInt("mcp_port", 8787)
        set(value) = prefs.edit().putInt("mcp_port", value).apply()

    var mcpToken: String
        get() = vault.getSecret("mcp_token") ?: ""
        set(value) {
            if (value.isBlank()) prefs.edit().remove("secret_mcp_token").apply()
            else vault.putSecret("mcp_token", value.trim())
        }

    // ---------- 影子意识 · 33 张能力卡开关 ----------

    /** 传感器暗语触发的私有模式：停止本 App 网络与对外服务。 */
    var privateMode: Boolean
        get() = prefs.getBoolean("private_mode", false)
        set(value) = prefs.edit().putBoolean("private_mode", value).apply()

    fun capabilityEnabled(id: String, defaultOn: Boolean): Boolean =
        prefs.getBoolean("capability_$id", defaultOn)

    fun setCapabilityEnabled(id: String, on: Boolean) {
        prefs.edit().putBoolean("capability_$id", on).apply()
    }
}
