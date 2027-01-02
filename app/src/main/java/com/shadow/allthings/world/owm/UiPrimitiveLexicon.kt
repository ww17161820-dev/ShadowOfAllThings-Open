package com.shadow.allthings.world.owm

import com.shadow.allthings.automation.UiElement
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** 一个界面原语：界面由什么组成的最小抽象单位（不是某个 App 的具体页面）。 */
data class UiPrimitive(
    val id: String,
    val zh: String,
    val kind: String,
    val keywords: List<String>,
    val roles: List<String>
)

/** 组合规则：若干原语按顺序出现，构成一种场景形态（如 列表→详情→返回）。 */
data class UiComposite(val id: String, val zh: String, val sequence: List<String>)

/** 一屏被抽象出的原语序列 + 稳定哈希（作为状态表主键的一部分）。 */
data class PrimitiveSignature(val primitives: List<String>, val hash: String) {
    val size: Int get() = primitives.size
    val isEmpty: Boolean get() = primitives.isEmpty()
}

/**
 * UI 原语词典（世界大脑的"程序性记忆"，可热更新）。
 *
 * 动态性三层：
 *  · 内置默认 50 条原语 + 12 条组合规则，离线可用；
 *  · [update] 接收任意 JSON 做整份替换，先落 `.bak` 再原子替换，解析失败一律拒绝且保留旧版；
 *  · [reset] 一键回到内置版本；[reload] 从磁盘重读。
 */
class UiPrimitiveLexicon(private val store: File? = null) {

    @Volatile var version: Int = 0
        private set
    @Volatile var updatedAt: Long = 0L
        private set
    @Volatile var source: String = "builtin"
        private set
    @Volatile private var sha: String = ""
    @Volatile private var primitives: List<UiPrimitive> = DEFAULT_PRIMITIVES
    @Volatile private var composites: List<UiComposite> = DEFAULT_COMPOSITES

    init {
        sha = sha1(canonical(DEFAULT_PRIMITIVES, DEFAULT_COMPOSITES)).take(12)
        val f = store
        if (f != null && f.isFile) runCatching { f.readText() }.getOrNull()?.let { reloadFrom(it, "store") }
    }

    fun list(): List<UiPrimitive> = primitives

    fun composites(): List<UiComposite> = composites

    fun sha(): String = sha

    /** 把一屏元素抽象成原语序列（按屏幕上到下取，去重，限长）。 */
    fun classify(elements: List<UiElement>, limit: Int = 12): PrimitiveSignature {
        val dictionary = primitives
        val picked = LinkedHashSet<String>()
        for (e in elements.sortedBy { it.top }) {
            if (picked.size >= limit) break
            val p = matchOne(e, dictionary) ?: continue
            picked.add(p.id)
        }
        val ids = picked.toList()
        return PrimitiveSignature(ids, sha1(ids.joinToString(",")).take(12))
    }

    /** 命中的组合规则（原语序列的子序列匹配）。 */
    fun matchComposites(sig: PrimitiveSignature): List<UiComposite> =
        composites.filter { c -> isSubsequence(c.sequence, sig.primitives) }

    /** 热更新：校验通过才替换，失败保持旧版；成功时旧文件留作 .bak 可回滚。 */
    @Synchronized
    fun update(json: String): Boolean {
        val parsed = parse(json) ?: return false
        val f = store
        if (f != null) {
            val ok = runCatching {
                val dir = f.absoluteFile.parentFile
                dir?.mkdirs()
                if (f.isFile) f.copyTo(File(dir, f.name + ".bak"), overwrite = true)
                val tmp = File(dir, f.name + ".tmp")
                tmp.writeText(json)
                if (f.exists()) f.delete()
                if (!tmp.renameTo(f)) {
                    f.writeText(json)
                    tmp.delete()
                }
                true
            }.getOrDefault(false)
            if (!ok) return false
        }
        apply(parsed, json, "update")
        return true
    }

    /** 从文件热更新（供"导入词典"入口使用）。 */
    @Synchronized
    fun updateFromFile(file: File): Boolean {
        if (!file.isFile) return false
        val text = runCatching { file.readText() }.getOrNull() ?: return false
        return update(text)
    }

    @Synchronized
    fun reload(): Boolean {
        val f = store ?: return false
        if (!f.isFile) return false
        val text = runCatching { f.readText() }.getOrNull() ?: return false
        return reloadFrom(text, "store")
    }

    @Synchronized
    fun reset(): Boolean {
        store?.let { f ->
            runCatching {
                if (f.isFile) f.delete()
                val bak = File(f.absoluteFile.parentFile, f.name + ".bak")
                if (bak.isFile) bak.delete()
            }
        }
        version = 0
        updatedAt = 0L
        source = "builtin"
        primitives = DEFAULT_PRIMITIVES
        composites = DEFAULT_COMPOSITES
        sha = sha1(canonical(DEFAULT_PRIMITIVES, DEFAULT_COMPOSITES)).take(12)
        return true
    }

    /** 回滚到上一次更新前的 .bak。 */
    @Synchronized
    fun rollback(): Boolean {
        val f = store ?: return false
        val bak = File(f.absoluteFile.parentFile, f.name + ".bak")
        if (!bak.isFile) return false
        val text = runCatching { bak.readText() }.getOrNull() ?: return false
        return reloadFrom(text, "rollback")
    }

    /** 导出当前词典为 JSON（用于比对/再分发）。 */
    @Synchronized
    fun export(): String {
        val root = JSONObject()
        root.put("schema", 1)
        root.put("version", version)
        root.put("updatedAt", updatedAt)
        root.put("primitives", org.json.JSONArray().also { arr ->
            primitives.forEach { p ->
                arr.put(JSONObject().apply {
                    put("id", p.id); put("zh", p.zh); put("kind", p.kind)
                    put("kw", org.json.JSONArray(p.keywords))
                    put("roles", org.json.JSONArray(p.roles))
                })
            }
        })
        root.put("composites", org.json.JSONArray().also { arr ->
            composites.forEach { c ->
                arr.put(JSONObject().apply {
                    put("id", c.id); put("zh", c.zh); put("seq", org.json.JSONArray(c.sequence))
                })
            }
        })
        return root.toString()
    }

    private data class Parsed(
        val version: Int,
        val updatedAt: Long,
        val primitives: List<UiPrimitive>,
        val composites: List<UiComposite>
    )

    @Synchronized
    private fun reloadFrom(json: String, src: String): Boolean {
        val parsed = parse(json) ?: return false
        apply(parsed, json, src)
        return true
    }

    private fun apply(parsed: Parsed, raw: String, src: String) {
        primitives = parsed.primitives
        composites = parsed.composites
        version = parsed.version
        updatedAt = parsed.updatedAt
        source = src
        sha = sha1(raw).take(12)
    }

    private fun parse(json: String): Parsed? = runCatching {
        val root = JSONObject(json)
        val arr = root.optJSONArray("primitives") ?: return null
        if (arr.length() < MIN_PRIMITIVES) return null
        val seen = HashSet<String>()
        val ps = ArrayList<UiPrimitive>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: return null
            val id = o.optString("id").trim()
            val zh = o.optString("zh").trim()
            if (id.isEmpty() || zh.isEmpty() || !seen.add(id)) return null
            ps.add(UiPrimitive(id, zh, o.optString("kind", "other"), strings(o, "kw"), strings(o, "roles")))
        }
        val cs = ArrayList<UiComposite>()
        root.optJSONArray("composites")?.let { carr ->
            for (i in 0 until carr.length()) {
                val o = carr.optJSONObject(i) ?: continue
                val id = o.optString("id").trim()
                val seq = strings(o, "seq")
                if (id.isEmpty() || seq.size < 2) continue
                cs.add(UiComposite(id, o.optString("zh", id), seq))
            }
        }
        Parsed(root.optInt("version", 1), root.optLong("updatedAt", 0L), ps, cs)
    }.getOrNull()

    private fun strings(o: JSONObject, key: String): List<String> {
        val a = o.optJSONArray(key) ?: return emptyList()
        return (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() }
    }

    private fun matchOne(e: UiElement, dictionary: List<UiPrimitive>): UiPrimitive? {
        val vid = e.viewId.lowercase()
        val cls = e.className.lowercase()
        val text = (e.text + " " + e.desc).lowercase()
        var best: UiPrimitive? = null
        var bestScore = 0
        for (p in dictionary) {
            var s = 0
            for (r in p.roles) if (r.isNotEmpty() && (vid.contains(r) || cls.contains(r))) {
                s += 3
                break
            }
            for (k in p.keywords) if (k.isNotEmpty() && text.contains(k)) {
                s += 2
                break
            }
            if (s > bestScore) {
                bestScore = s
                best = p
            }
        }
        return best
    }

    private fun isSubsequence(seq: List<String>, full: List<String>): Boolean {
        var i = 0
        for (s in full) {
            if (i < seq.size && s == seq[i]) i++
        }
        return i == seq.size
    }

    companion object {
        const val MIN_PRIMITIVES = 8

        private fun p(id: String, zh: String, kind: String, kw: String, roles: String = ""): UiPrimitive =
            UiPrimitive(
                id, zh, kind,
                kw.split('|').filter { it.isNotBlank() },
                roles.split('|').filter { it.isNotBlank() }
            )

        private fun c(id: String, zh: String, seq: String): UiComposite =
            UiComposite(id, zh, seq.split('|').filter { it.isNotBlank() })

        private fun canonical(ps: List<UiPrimitive>, cs: List<UiComposite>): String =
            ps.joinToString(";") { p -> p.id + ":" + p.zh + ":" + p.keywords.joinToString(",") } +
                "||" + cs.joinToString(";") { c -> c.id + ":" + c.sequence.joinToString(",") }

        private fun sha1(s: String): String =
            MessageDigest.getInstance("SHA-1").digest(s.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }

        /** 内置 50 条原语（覆盖列表/详情/表单/对话/设置等常见界面族）。 */
        val DEFAULT_PRIMITIVES: List<UiPrimitive> = listOf(
            p("search", "搜索", "action", "搜索|查找|search", "search"),
            p("back", "返回", "action", "返回|back", "back|nav_back"),
            p("home", "主页", "nav", "首页|主页|home", "home"),
            p("menu", "菜单", "action", "菜单|menu", "menu"),
            p("more", "更多", "action", "更多|查看全部|more", "more|overflow"),
            p("settings", "设置", "nav", "设置|settings", "setting"),
            p("confirm", "确认", "action", "确认|确定|同意|允许|confirm|allow", "confirm|positive|allow"),
            p("cancel", "取消", "action", "取消|拒绝|cancel|deny", "cancel|negative|deny"),
            p("submit", "提交", "action", "提交|发送|完成|submit|send|done", "submit|send|done"),
            p("close", "关闭", "action", "关闭|close", "close"),
            p("add", "新建", "action", "新建|添加|创建|add|create", "add|create"),
            p("delete", "删除", "action", "删除|移除|delete|remove", "delete|remove"),
            p("edit", "编辑", "action", "编辑|修改|edit", "btn_edit|action_edit|edit_btn"),
            p("save", "保存", "action", "保存|save", "save"),
            p("share", "分享", "action", "分享|share", "share"),
            p("refresh", "刷新", "action", "刷新|refresh", "refresh"),
            p("list", "列表", "layout", "列表", "list|recycler"),
            p("grid", "网格", "layout", "网格|九宫格|grid", "grid"),
            p("card", "卡片", "layout", "card", "card"),
            p("detail", "详情", "page", "详情|detail", "detail"),
            p("form", "表单", "page", "表单|form", "form"),
            p("input", "输入框", "control", "", "edit|input|edittext"),
            p("dropdown", "下拉", "control", "下拉|筛选|全部|dropdown", "spinner|dropdown|filter"),
            p("toggle", "开关", "control", "开关|开启", "switch|toggle|checkbox"),
            p("slider", "滑块", "control", "", "seekbar|slider"),
            p("tab", "标签页", "nav", "推荐|关注|热门|tab", "tab"),
            p("dialog", "弹窗", "overlay", "确定|取消|提示", "dialog|alert|modal"),
            p("toast", "轻提示", "overlay", "toast", "toast"),
            p("banner", "横幅", "layout", "banner", "banner"),
            p("nav_bottom", "底部导航", "nav", "", "bottom_nav|bottomnavigation|tabbar"),
            p("nav_top", "顶部导航", "nav", "", "toolbar|actionbar|topbar"),
            p("drawer", "侧栏", "nav", "我的|个人中心", "drawer|slidemenu"),
            p("fab", "悬浮按钮", "action", "", "fab|floating"),
            p("keyboard", "键盘", "overlay", "", "keyboard|inputmethod"),
            p("picker", "选择器", "control", "选择|年|月|日", "picker|wheel|date"),
            p("player", "播放器", "media", "播放|暂停|下一首|player", "media_player|music_player|player_view"),
            p("map", "地图", "media", "地图|定位|map", "map"),
            p("chat", "对话", "page", "发送消息|输入消息|chat", "chat|message_list"),
            p("notification", "通知", "overlay", "通知|消息", "notification|status_bar"),
            p("loading", "加载", "state", "加载中|loading", "loading|skeleton|progress"),
            p("empty", "空态", "state", "暂无|没有数据|空", "empty"),
            p("error", "错误", "state", "失败|错误|重试|error|retry", "error|retry"),
            p("avatar", "头像", "layout", "", "avatar|head"),
            p("checkbox", "复选", "control", "记住|同意|勾选", "checkbox"),
            p("radio", "单选", "control", "单选|radio", "radio"),
            p("pagination", "分页", "control", "下一页|上一页|加载更多|page", "pagination"),
            p("webview", "网页", "page", "", "webview"),
            p("video", "视频", "media", "视频|video", "video_view|videoview"),
            p("image", "图片", "media", "图片|照片|image", "imageview|photo"),
            p("permission", "权限", "overlay", "允许|权限|permission", "permission")
        )

        /** 内置 12 条组合规则（场景形态）。 */
        val DEFAULT_COMPOSITES: List<UiComposite> = listOf(
            c("list_detail", "列表→详情", "list|detail"),
            c("detail_back", "详情→返回", "detail|back"),
            c("form_submit", "表单→提交", "form|submit"),
            c("search_list", "搜索→输入→列表", "search|input|list"),
            c("dialog_confirm", "弹窗→确认", "dialog|confirm"),
            c("dialog_cancel", "弹窗→取消", "dialog|cancel"),
            c("settings_toggle", "设置→开关", "settings|toggle"),
            c("chat_send", "对话→输入→提交", "chat|input|submit"),
            c("login_flow", "输入→输入→提交", "input|input|submit"),
            c("player_control", "播放器→开关", "player|toggle"),
            c("permission_confirm", "权限→确认", "permission|confirm"),
            c("tab_list", "标签页→列表", "tab|list")
        )
    }
}
