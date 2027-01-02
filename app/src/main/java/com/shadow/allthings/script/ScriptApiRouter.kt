package com.shadow.allthings.script

import com.shadow.allthings.automation.HttpCallSpec
import com.shadow.allthings.automation.TranspiledHttpRunner
import com.shadow.allthings.automation.TranspiledRunResult
import com.shadow.allthings.data.ActionResult
import com.shadow.allthings.data.ActionStep
import com.shadow.allthings.data.ActionType
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI

/**
 * 脚本 API 映射层：把脚本里的 `click/swipe/text/launch/http/file…` 同步路由到真实引擎。
 *
 * 分工：
 *  · JS 侧只提供薄包装（见 [prelude]），每个调用都变成 `__shadowNative(name, argsJson)`；
 *  · 宿主经 [ScriptApiHost] 回调到 [dispatch]，按白名单逐项校验参数后转成真实动作 / HTTP / 文件操作；
 *  · 动作类走 [actionRunner]（生产环境为 AccessibilityBridge.perform，带支付/密码页门禁），
 *    读屏走 [screenReader]，网络只允许 https GET/POST 且拒绝内网地址，文件只允许写在
 *    [fileRoot] 沙箱目录内（拒绝绝对路径与 `..` 穿越）。
 *
 * 任何一步不满足都返回 `{"ok":false,"error":"…"}`，JS 包装随即抛错，绝不静默假成功。
 * 纯 Kotlin 依赖注入，可离线单测。
 */
class ScriptApiRouter(
    private val actionRunner: suspend (ActionStep) -> ActionResult,
    private val screenReader: () -> String,
    private val httpRunner: (HttpCallSpec) -> TranspiledRunResult,
    private val fileRoot: File,
    private val actionGuard: () -> String? = { null },
    private val maxCalls: Int = MAX_CALLS
) {

    companion object {
        /** 脚本侧可用的全部全局 API（顺序即文档顺序）。 */
        val APIS: List<String> = listOf(
            "click", "clickText", "swipe", "text", "launch",
            "back", "home", "scroll", "wait", "screen", "http", "file"
        )

        const val MAX_CALLS = 120
        const val FILE_DIR_NAME = "script_files"
        const val MAX_FILE_BYTES = 256 * 1024

        private const val MAX_COORD = 20_000
        private const val MAX_WAIT_MS = 10_000L
        private const val MAX_TEXT_LEN = 4_000

        /** 与 ScriptGuard 的 JS 拦截口径保持一致：只认真正的函数调用形态。 */
        private val API_CALL = Regex(
            "(?<![A-Za-z0-9_$])(click|clickText|swipe|text|launch|back|home|scroll|wait|screen|http|file)\\s*\\("
        )

        /** 脚本里是否真的调用了脚本 API；没调用就走原沙箱路径，零开销零变量污染。 */
        fun looksLikeApiScript(code: String): Boolean = API_CALL.containsMatchIn(code)

        /**
         * JS 侧薄包装：只做参数收集 + JSON 解析 + 失败抛错，不含任何业务逻辑。
         * Rhino 与 QuickJS 共用同一份，保证两种运行时行为完全一致。
         */
        fun prelude(): String = buildString {
            append("var __shadowApiCall=function(name){return function(){")
            append("var args=[];for(var i=0;i<arguments.length;i++)args.push(arguments[i]);")
            append("var res=JSON.parse(__shadowNative(name,JSON.stringify(args)));")
            append("if(!res.ok)throw new Error(res.error||('脚本 API 失败：'+name));")
            append("return res.result;};};\n")
            APIS.forEach { append("var ").append(it).append("=__shadowApiCall(\"").append(it).append("\");\n") }
        }

        /** 网络边界：只走公网 https；本机/内网/链路本地地址一律拒绝，避免脚本打内网。 */
        fun isBlockedHost(host: String): Boolean {
            val h = host.trim().lowercase().trim('[', ']')
            if (h.isEmpty()) return true
            if (h == "localhost" || h.endsWith(".local") || h == "::1" || h == "0.0.0.0") return true
            val parts = h.split('.')
            if (parts.size == 4 && parts.all { it.toIntOrNull() != null }) {
                val a = parts[0].toInt()
                val b = parts[1].toInt()
                if (a == 127 || a == 10 || a == 0) return true
                if (a == 192 && b == 168) return true
                if (a == 172 && b in 16..31) return true
                if (a == 169 && b == 254) return true
            }
            return false
        }
    }

    /**
     * 一次脚本执行对应一个会话：[maxCalls] 次调用上限独立计数，防止脚本用死循环狂刷动作。
     */
    fun session(): (String, String) -> String {
        val budget = intArrayOf(maxCalls)
        return { name, argsJson -> dispatch(name, argsJson, budget) }
    }

    /** 单次调用入口（测试与内部使用）；每次调用独立预算。 */
    fun dispatch(name: String, argsJson: String): String = dispatch(name, argsJson, intArrayOf(maxCalls))

    private fun dispatch(name: String, argsJson: String, budget: IntArray): String {
        if (budget[0] <= 0) return fail("脚本 API 调用次数超过上限（$maxCalls），已中止，疑似死循环")
        budget[0]--
        val args = try {
            JSONArray(argsJson.ifBlank { "[]" })
        } catch (e: Exception) {
            return fail("参数不是合法 JSON 数组")
        }
        return try {
            when (name) {
                "click" -> click(args)
                "clickText" -> clickText(args)
                "swipe" -> swipe(args)
                "text" -> inputText(args)
                "launch" -> launch(args)
                "back" -> mutate("返回", ActionStep(ActionType.BACK))
                "home" -> mutate("回桌面", ActionStep(ActionType.HOME))
                "scroll" -> mutate("列表下滑", ActionStep(ActionType.SCROLL_FORWARD))
                "wait" -> wait(args)
                "screen" -> screen()
                "http" -> http(args)
                "file" -> file(args)
                else -> fail("未知脚本 API：$name")
            }
        } catch (e: Exception) {
            fail("脚本 API $name 执行异常：${e.message ?: e.javaClass.simpleName}")
        }
    }

    // ---------------- 动作类 ----------------

    private fun click(args: JSONArray): String {
        val x = intArg(args, 0) ?: return fail("click(x, y) 需要整数坐标")
        val y = intArg(args, 1) ?: return fail("click(x, y) 需要整数坐标")
        if (x !in 0..MAX_COORD || y !in 0..MAX_COORD) return fail("click 坐标超出屏幕合理范围")
        return mutate("点击($x,$y)", ActionStep(ActionType.TAP_POINT, x = x, y = y))
    }

    private fun clickText(args: JSONArray): String {
        val text = stringArg(args, 0).trim()
        if (text.isEmpty()) return fail("clickText(text) 需要按钮/节点文字")
        if (text.length > 200) return fail("clickText 文字过长（上限 200）")
        return mutate("点击文字「$text」", ActionStep(ActionType.TAP_TEXT, target = text))
    }

    private fun swipe(args: JSONArray): String {
        val x1 = intArg(args, 0) ?: return fail("swipe(x1, y1, x2, y2) 需要整数坐标")
        val y1 = intArg(args, 1) ?: return fail("swipe(x1, y1, x2, y2) 需要整数坐标")
        val x2 = intArg(args, 2) ?: return fail("swipe(x1, y1, x2, y2) 需要整数坐标")
        val y2 = intArg(args, 3) ?: return fail("swipe(x1, y1, x2, y2) 需要整数坐标")
        if (listOf(x1, y1, x2, y2).any { it !in 0..MAX_COORD }) return fail("swipe 坐标超出屏幕合理范围")
        if (x1 == x2 && y1 == y2) return fail("swipe 起点与终点不能相同")
        val duration = (intArg(args, 4) ?: 300).coerceIn(1, 5_000).toLong()
        return mutate(
            "滑动($x1,$y1→$x2,$y2)",
            ActionStep(ActionType.SWIPE, x = x1, y = y1, value = "${x2 - x1},${y2 - y1}", durationMs = duration)
        )
    }

    private fun inputText(args: JSONArray): String {
        val value = stringArg(args, 0)
        if (value.isEmpty()) return fail("text(str) 需要非空文本")
        if (value.length > MAX_TEXT_LEN) return fail("text 文本过长（上限 $MAX_TEXT_LEN）")
        return mutate("输入文本", ActionStep(ActionType.INPUT_TEXT, value = value))
    }

    private fun launch(args: JSONArray): String {
        val app = stringArg(args, 0).trim()
        if (app.isEmpty()) return fail("launch(app) 需要应用名或包名")
        if (app.length > 120) return fail("launch 应用名过长（上限 120）")
        return mutate("打开「$app」", ActionStep(ActionType.OPEN_APP, target = app))
    }

    private fun wait(args: JSONArray): String {
        val ms = (intArg(args, 0) ?: return fail("wait(ms) 需要毫秒数")).coerceIn(0, MAX_WAIT_MS.toInt()).toLong()
        return try {
            val res = runBlocking { actionRunner(ActionStep(ActionType.WAIT, durationMs = ms)) }
            if (res.ok) ok(JSONObject().put("waitedMs", ms).put("detail", res.detail))
            else fail("等待失败：${res.detail}")
        } catch (e: Exception) {
            fail("等待异常：${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun mutate(label: String, step: ActionStep): String {
        actionGuard()?.let { return fail(it) }
        val res = try {
            runBlocking { actionRunner(step) }
        } catch (e: Exception) {
            return fail("$label 执行异常：${e.message ?: e.javaClass.simpleName}")
        }
        if (!res.ok) return fail("$label 失败：${res.detail}")
        return ok(
            JSONObject()
                .put("detail", res.detail)
                .put("verified", res.verified)
                .put("elapsedMs", res.elapsedMs)
        )
    }

    private fun screen(): String {
        val outline = try {
            screenReader()
        } catch (e: Exception) {
            return fail("读屏异常：${e.message ?: e.javaClass.simpleName}")
        }
        if (outline.isBlank()) return fail("读屏为空：无障碍服务可能未开启")
        return ok(outline)
    }

    // ---------------- 网络 ----------------

    private fun http(args: JSONArray): String {
        val url = stringArg(args, 0).trim()
        if (url.isEmpty()) return fail("http(url, opts?) 需要 URL")
        val uri = try {
            URI(url)
        } catch (e: Exception) {
            return fail("URL 不合法：$url")
        }
        if (!url.startsWith("https://", ignoreCase = true) || !uri.scheme.equals("https", ignoreCase = true)) {
            return fail("只允许 https 请求")
        }
        val host = uri.host.orEmpty()
        if (host.isBlank()) return fail("URL 缺少主机名")
        if (isBlockedHost(host)) return fail("拒绝访问本机/内网地址：$host")
        val opts = if (args.length() >= 2 && args.opt(1) is JSONObject) args.getJSONObject(1) else JSONObject()
        val method = opts.optString("method", "GET").trim().uppercase().ifEmpty { "GET" }
        if (method != "GET" && method != "POST") return fail("只允许 GET/POST，实际 $method")
        val headers = LinkedHashMap<String, String>()
        opts.optJSONObject("headers")?.let { h ->
            val keys = h.keys()
            var n = 0
            while (keys.hasNext() && n < 20) {
                val k = keys.next()
                headers[k] = h.optString(k, "")
                n++
            }
        }
        val body = if (opts.has("body") && !opts.isNull("body")) opts.optString("body", "") else null
        if (body != null && body.length > MAX_FILE_BYTES) return fail("请求体过大（上限 $MAX_FILE_BYTES 字节）")
        val res = try {
            httpRunner(HttpCallSpec(method, url, headers, body))
        } catch (e: Exception) {
            return fail("HTTP 异常：${e.message ?: e.javaClass.simpleName}")
        }
        if (!res.ok) return fail("HTTP 失败（${res.code}）：${res.detail}")
        return ok(
            JSONObject()
                .put("code", res.code)
                .put("body", res.detail)
                .put("elapsedMs", res.elapsedMs)
        )
    }

    // ---------------- 文件（限沙箱目录） ----------------

    private fun file(args: JSONArray): String {
        val op = stringArg(args, 0).trim().lowercase()
        val rel = stringArg(args, 1)
        val target = resolveSafe(rel) ?: return fail("文件路径越界：只允许在脚本沙箱目录内相对路径")
        return when (op) {
            "read" -> {
                if (!target.isFile) return fail("文件不存在：$rel")
                if (target.length() > MAX_FILE_BYTES) return fail("文件过大（上限 $MAX_FILE_BYTES 字节）")
                ok(target.readText(Charsets.UTF_8))
            }
            "write" -> {
                val content = stringArg(args, 2)
                val bytes = content.toByteArray(Charsets.UTF_8)
                if (bytes.size > MAX_FILE_BYTES) return fail("写入内容过大（上限 $MAX_FILE_BYTES 字节）")
                target.parentFile?.mkdirs()
                target.writeBytes(bytes)
                ok(JSONObject().put("path", rel).put("bytes", bytes.size))
            }
            "list" -> {
                val dir = if (rel.isBlank() || rel == ".") root() else target
                if (!dir.isDirectory) return fail("目录不存在：$rel")
                val names = dir.list()?.sorted()?.take(200) ?: emptyList()
                ok(JSONArray(names))
            }
            "exists" -> ok(target.exists())
            "delete" -> {
                if (target == root()) return fail("不能删除沙箱根目录")
                if (!target.exists()) return fail("文件不存在：$rel")
                if (target.isDirectory) return fail("delete 只支持文件")
                ok(target.delete())
            }
            else -> fail("file 操作只支持 read/write/list/exists/delete，实际 $op")
        }
    }

    private fun root(): File = fileRoot.canonicalFile

    /** 规范化并锁死在 [fileRoot] 内；绝对路径、`..` 穿越、空字节、根目录本身一律拒绝。 */
    private fun resolveSafe(rel: String): File? {
        if (rel.isEmpty()) return root()
        if (rel.contains('\u0000')) return null
        if (File(rel).isAbsolute) return null
        if (rel.split('/', '\\').any { it == ".." }) return null
        return try {
            val base = root()
            val candidate = File(base, rel).canonicalFile
            if (candidate == base) return base
            if (!candidate.path.startsWith(base.path + File.separator)) null else candidate
        } catch (e: Exception) {
            null
        }
    }

    // ---------------- 参数与小工具 ----------------

    private fun stringArg(args: JSONArray, i: Int): String {
        if (i >= args.length() || args.isNull(i)) return ""
        return when (val v = args.opt(i)) {
            is String -> v
            is Number -> v.toString()
            is Boolean -> v.toString()
            else -> v?.toString().orEmpty()
        }
    }

    private fun intArg(args: JSONArray, i: Int): Int? {
        if (i >= args.length() || args.isNull(i)) return null
        return when (val v = args.opt(i)) {
            is Int -> v
            is Long -> v.toInt()
            is Double -> if (v == v.toInt().toDouble()) v.toInt() else null
            is String -> v.trim().toIntOrNull()
            else -> null
        }
    }

    private fun ok(result: Any?): String =
        JSONObject().put("ok", true).put("result", result ?: JSONObject.NULL).toString()

    private fun fail(message: String): String =
        JSONObject().put("ok", false).put("error", message).toString()
}
