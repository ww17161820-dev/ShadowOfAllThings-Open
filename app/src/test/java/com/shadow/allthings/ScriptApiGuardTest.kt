package com.shadow.allthings

import com.shadow.allthings.automation.HttpCallSpec
import com.shadow.allthings.automation.TranspiledRunResult
import com.shadow.allthings.data.ActionResult
import com.shadow.allthings.data.ActionStep
import com.shadow.allthings.data.ActionType
import com.shadow.allthings.script.BuiltinScripts
import com.shadow.allthings.script.JsRuntime
import com.shadow.allthings.script.ScriptApiHost
import com.shadow.allthings.script.ScriptApiRouter
import com.shadow.allthings.script.ScriptGuard
import com.shadow.allthings.script.ScriptSynthesizer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * P0 脚本 API 映射层守卫：
 * click/swipe/text/launch/http/file 必须路由到真实引擎、参数越界与越权一律拒绝、
 * 内置脚本全部通过静态闸门，且 JNI / ShadowRuntime / ScriptSandbox 三处接线不能断。
 */
class ScriptApiGuardTest {

    private val steps = mutableListOf<ActionStep>()
    private val httpSpecs = mutableListOf<HttpCallSpec>()

    private fun tempRoot(): File = Files.createTempDirectory("shadow-script-api").toFile()

    private fun router(
        root: File = tempRoot(),
        guard: () -> String? = { null },
        actionOk: Boolean = true,
        actionDetail: String = "已执行",
        httpResult: (HttpCallSpec) -> TranspiledRunResult = {
            TranspiledRunResult(true, "200", "{\"name\":\"影子\"}", 12)
        },
        maxCalls: Int = ScriptApiRouter.MAX_CALLS
    ): ScriptApiRouter = ScriptApiRouter(
        actionRunner = { step ->
            steps += step
            ActionResult(actionOk, actionDetail, 5, true)
        },
        screenReader = { "1 文本「设置」 可点" },
        httpRunner = { spec ->
            httpSpecs += spec
            httpResult(spec)
        },
        fileRoot = root,
        actionGuard = guard,
        maxCalls = maxCalls
    )

    private fun call(router: ScriptApiRouter, name: String, vararg args: Any): JSONObject =
        JSONObject(router.dispatch(name, JSONArray(args.toList()).toString()))

    private fun repoRoot(): File {
        var dir = File(System.getProperty("user.dir"))
        for (i in 0 until 6) {
            if (File(dir, "settings.gradle.kts").isFile) return dir
            dir = dir.parentFile ?: return File(".")
        }
        return File(".")
    }

    private fun read(rel: String): String = File(repoRoot(), rel).readText(Charsets.UTF_8)

    @Test
    fun `prelude 覆盖全部白名单 API 且识别真正的调用`() {
        val prelude = ScriptApiRouter.prelude()
        assertEquals(12, ScriptApiRouter.APIS.size)
        for (name in ScriptApiRouter.APIS) {
            assertTrue("prelude 缺少 $name 包装", prelude.contains("var $name=__shadowApiCall(\"$name\");"))
        }
        assertTrue(ScriptApiRouter.looksLikeApiScript("click(1, 2)"))
        assertTrue(ScriptApiRouter.looksLikeApiScript("file('read', 'a.txt')"))
        assertTrue(ScriptApiRouter.looksLikeApiScript("if (http('https://example.com')) {}"))
        assertFalse(ScriptApiRouter.looksLikeApiScript("console.log('text should not match')"))
        assertFalse(ScriptApiRouter.looksLikeApiScript("var context = 1; print(context + 1)"))
        assertTrue("prelude 自身也要过静态闸门", ScriptGuard.inspect(prelude, "js").allowed)
    }

    @Test
    fun `动作类 API 路由到真实动作引擎`() {
        val r = router()
        val c = call(r, "click", 540, 1200)
        assertTrue(c.getBoolean("ok"))
        assertEquals(ActionType.TAP_POINT, steps.last().type)
        assertEquals(540, steps.last().x)
        assertEquals(1200, steps.last().y)
        assertTrue(c.getJSONObject("result").getBoolean("verified"))

        assertTrue(call(r, "clickText", "登录").getBoolean("ok"))
        assertEquals(ActionType.TAP_TEXT, steps.last().type)
        assertEquals("登录", steps.last().target)

        assertTrue(call(r, "swipe", 540, 1500, 540, 600, 400).getBoolean("ok"))
        assertEquals(ActionType.SWIPE, steps.last().type)
        assertEquals("0,-900", steps.last().value)
        assertEquals(400L, steps.last().durationMs)

        assertTrue(call(r, "text", "你好影子").getBoolean("ok"))
        assertEquals(ActionType.INPUT_TEXT, steps.last().type)
        assertEquals("你好影子", steps.last().value)

        assertTrue(call(r, "launch", "设置").getBoolean("ok"))
        assertEquals(ActionType.OPEN_APP, steps.last().type)
        assertEquals("设置", steps.last().target)

        assertTrue(call(r, "back").getBoolean("ok"))
        assertEquals(ActionType.BACK, steps.last().type)
        assertTrue(call(r, "home").getBoolean("ok"))
        assertEquals(ActionType.HOME, steps.last().type)
        assertTrue(call(r, "scroll").getBoolean("ok"))
        assertEquals(ActionType.SCROLL_FORWARD, steps.last().type)

        assertTrue(call(r, "wait", 300).getBoolean("ok"))
        assertEquals(ActionType.WAIT, steps.last().type)
        assertEquals(300L, steps.last().durationMs)

        val s = call(r, "screen")
        assertTrue(s.getBoolean("ok"))
        assertTrue(s.getString("result").contains("设置"))
    }

    @Test
    fun `非法参数与未知 API 一律报错不假成功`() {
        val r = router()
        fun err(name: String, argsJson: String): String {
            val o = JSONObject(r.dispatch(name, argsJson))
            assertFalse(o.getBoolean("ok"))
            return o.getString("error")
        }
        assertTrue(err("click", "[1]").contains("click"))
        assertTrue(err("click", "[\"abc\", 2]").contains("坐标"))
        assertTrue(err("click", "[99999, 2]").contains("范围"))
        assertTrue(err("swipe", "[1, 2, 1, 2]").contains("不能相同"))
        assertTrue(err("text", "[\"\"]").contains("非空"))
        assertTrue(err("launch", "[]").contains("launch"))
        assertTrue(err("wait", "[]").contains("wait"))
        assertTrue(err("unknownApi", "[]").contains("未知"))
        assertTrue(err("click", "not-json").contains("JSON"))
        assertTrue("非法参数不得触发任何真实动作", steps.isEmpty())
    }

    @Test
    fun `动作失败与安全门禁如实上报`() {
        val blocked = router(guard = { "铁血门禁：前台为支付应用" })
        val o = JSONObject(blocked.dispatch("click", "[10, 20]"))
        assertFalse(o.getBoolean("ok"))
        assertTrue(o.getString("error").contains("支付"))
        assertTrue("门禁拦下后不得调用动作引擎", steps.isEmpty())

        val failed = router(actionOk = false, actionDetail = "无障碍服务未开启")
        val f = JSONObject(failed.dispatch("clickText", "[\"设置\"]"))
        assertFalse(f.getBoolean("ok"))
        assertTrue(f.getString("error").contains("无障碍服务未开启"))
    }

    @Test
    fun `http 只走公网 https 且支持 options`() {
        val r = router()
        fun err(url: String, opts: JSONObject? = null): String {
            val arr = JSONArray().put(url)
            if (opts != null) arr.put(opts)
            val o = JSONObject(r.dispatch("http", arr.toString()))
            assertFalse(o.getBoolean("ok"))
            return o.getString("error")
        }
        assertTrue(err("http://example.com").contains("https"))
        assertTrue(err("https://127.0.0.1/a").contains("内网"))
        assertTrue(err("https://192.168.1.8/a").contains("内网"))
        assertTrue(err("https://10.0.0.2/a").contains("内网"))
        assertTrue(err("https://localhost:8080/a").contains("内网"))
        assertTrue(err("https://example.com/a", JSONObject().put("method", "DELETE")).contains("GET/POST"))
        assertTrue("被拦截的请求不得真的发出", httpSpecs.isEmpty())

        val arr = JSONArray().put("https://example.com/api").put(
            JSONObject()
                .put("method", "post")
                .put("headers", JSONObject().put("X-Token", "t1"))
                .put("body", "{\"a\":1}")
        )
        val o = JSONObject(r.dispatch("http", arr.toString()))
        assertTrue(o.getBoolean("ok"))
        assertEquals("200", o.getJSONObject("result").getString("code"))
        assertEquals(1, httpSpecs.size)
        assertEquals("POST", httpSpecs[0].method)
        assertEquals("t1", httpSpecs[0].headers["X-Token"])
        assertEquals("{\"a\":1}", httpSpecs[0].body)
    }

    @Test
    fun `file 只允许沙箱目录内读写并拒绝穿越`() {
        val root = tempRoot()
        val r = router(root = root)

        assertTrue(call(r, "file", "write", "notes/demo.txt", "影子笔记").getBoolean("ok"))
        assertEquals("影子笔记", File(root, "notes/demo.txt").readText(Charsets.UTF_8))

        val rd = call(r, "file", "read", "notes/demo.txt")
        assertTrue(rd.getBoolean("ok"))
        assertEquals("影子笔记", rd.getString("result"))

        val ls = call(r, "file", "list", "notes")
        assertTrue(ls.getBoolean("ok"))
        assertEquals("demo.txt", ls.getJSONArray("result").getString(0))

        assertTrue(call(r, "file", "exists", "notes/demo.txt").getBoolean("result"))
        assertTrue(call(r, "file", "delete", "notes/demo.txt").getBoolean("result"))
        assertFalse(File(root, "notes/demo.txt").exists())
        assertFalse(call(r, "file", "exists", "notes/demo.txt").getBoolean("result"))

        for (bad in listOf("../escape.txt", "/etc/passwd", "a/../../escape.txt", "..\\escape.txt")) {
            val o = call(r, "file", "read", bad)
            assertFalse("路径 $bad 必须被拒绝", o.getBoolean("ok"))
            assertTrue(o.getString("error").contains("越界"))
        }
        val wr = call(r, "file", "write", "../escape.txt", "x")
        assertFalse(wr.getBoolean("ok"))
        assertFalse("穿越写入不得落到沙箱外", File(root.parentFile, "escape.txt").exists())
        assertFalse(call(r, "file", "delete", ".").getBoolean("ok"))
        assertFalse(call(r, "file", "write", "big.txt", "x".repeat(ScriptApiRouter.MAX_FILE_BYTES + 1)).getBoolean("ok"))
        assertTrue(call(r, "file", "write", "a.txt", "ok").getBoolean("ok"))
        assertTrue(call(r, "file", "list", "").getJSONArray("result").length() >= 1)
    }

    @Test
    fun `单次脚本调用预算封顶防死循环`() {
        val r = router(maxCalls = 3)
        val session = r.session()
        repeat(3) { assertTrue(JSONObject(session("back", "[]")).getBoolean("ok")) }
        val last = JSONObject(session("back", "[]"))
        assertFalse(last.getBoolean("ok"))
        assertTrue(last.getString("error").contains("上限"))
        assertEquals(3, steps.size)
    }

    @Test
    fun `内置脚本全部通过静态闸门且只用白名单 API`() {
        assertTrue("内置脚本至少 5 个", BuiltinScripts.all.size >= 5)
        assertEquals(BuiltinScripts.all.size, BuiltinScripts.all.map { it.id }.distinct().size)
        val control = setOf("if", "for", "while", "catch", "function", "switch", "return")
        for (b in BuiltinScripts.all) {
            assertTrue("${b.title} 超出脚本长度上限", b.code.length <= ScriptGuard.MAX_CODE_LENGTH)
            assertTrue("${b.title} 必须真的调用脚本 API", ScriptApiRouter.looksLikeApiScript(b.code))
            val verdict = ScriptGuard.inspect(b.code, "js")
            assertTrue("${b.title} 被静态闸门拦截：${verdict.reason}", verdict.allowed)
            val stripped = b.code.replace("JSON.parse", "JSON_parse").replace("JSON.stringify", "JSON_stringify")
            val names = Regex("(?<![A-Za-z0-9_$.])([A-Za-z_][A-Za-z0-9_]*)\\s*\\(")
                .findAll(stripped).map { it.groupValues[1] }.toSet()
            val unknown = names - ScriptApiRouter.APIS.toSet() - control - setOf("print", "JSON_parse", "JSON_stringify")
            assertTrue("${b.title} 使用了白名单外函数：$unknown", unknown.isEmpty())
        }
    }

    @Test
    fun `脚本合成器能产出脚本 API 模板`() {
        val draft = ScriptSynthesizer.compose("帮我写个自动点击界面的脚本")
        assertTrue(draft != null)
        assertEquals("js", draft!!.runtime)
        assertTrue(draft.code.contains("clickText"))
        assertTrue(ScriptGuard.inspect(draft.code, "js").allowed)
    }

    @Test
    fun `Rhino 宿主回退路径真实跑通脚本 API 与异常传播`() {
        val root = tempRoot()
        val r = router(root = root)
        val code = ScriptApiRouter.prelude() + "\n" + """
            var a = click(30, 40);
            print("点击:" + a.detail);
            text("你好");
            file("write", "log.txt", "记录");
            print("文件:" + file("read", "log.txt"));
            var res = http("https://example.com/data");
            print("HTTP:" + res.code + ":" + res.body);
            print("屏幕:" + screen().length);
        """.trimIndent()
        val out = JsRuntime.runHosted(code, 5000, r.session())
        assertTrue("Rhino 执行失败：${out.error}", out.ok)
        assertTrue(out.output, out.output.contains("点击:已执行"))
        assertTrue(out.output, out.output.contains("文件:记录"))
        assertTrue(out.output, out.output.contains("HTTP:200"))
        assertTrue(out.output, out.output.contains("屏幕:"))
        assertEquals(listOf(ActionType.TAP_POINT, ActionType.INPUT_TEXT), steps.map { it.type })
        assertEquals("https://example.com/data", httpSpecs.last().url)
        assertEquals("记录", File(root, "log.txt").readText(Charsets.UTF_8))

        val errCode = ScriptApiRouter.prelude() + "\n" + """
            try { click("bad"); print("不应到达"); } catch (e) { print("已捕获:" + e); }
        """.trimIndent()
        val errOut = JsRuntime.runHosted(errCode, 5000, r.session())
        assertTrue(errOut.ok)
        assertTrue(errOut.output, errOut.output.contains("已捕获"))
        assertFalse(errOut.output, errOut.output.contains("不应到达"))
    }

    @Test
    fun `宿主桥按线程绑定且未绑定时不假成功`() {
        assertTrue(ScriptApiHost.nativeDispatch("click", "[]").contains("未绑定宿主"))
        val bound = ScriptApiHost.withHost({ name, _ -> "{\"ok\":true,\"result\":\"$name\"}" }) {
            ScriptApiHost.nativeDispatch("swipe", "[]")
        }
        assertTrue(bound.contains("\"swipe\""))
        assertTrue("withHost 退出后必须恢复原绑定", ScriptApiHost.nativeDispatch("click", "[]").contains("未绑定宿主"))
    }

    @Test
    fun `跨层接线守卫_沙箱_运行时_JNI_静态闸门`() {
        val sandbox = read("app/src/main/java/com/shadow/allthings/script/ScriptSandbox.kt")
        assertTrue("ScriptSandbox 必须提供 attach(runtime)", sandbox.contains("fun attach(runtime"))
        assertTrue(sandbox.contains("ScriptApiRouter.looksLikeApiScript(code)"))
        assertTrue(sandbox.contains("QuickJsBridge.runHosted"))
        assertTrue(sandbox.contains("JsRuntime.runHosted"))
        assertTrue(sandbox.contains("ScriptApiRouter.prelude()"))

        val runtime = read("app/src/main/java/com/shadow/allthings/core/ShadowRuntime.kt")
        assertTrue(runtime.contains("ScriptSandbox(appContext).also { it.attach(this) }"))
        assertTrue(runtime.contains("fun scriptApiSession()"))
        assertTrue(runtime.contains("AccessibilityBridge.perform(step)"))
        assertTrue(runtime.contains("TranspiledHttpRunner.run(spec)"))

        val quick = read("app/src/main/java/com/shadow/allthings/script/QuickJsBridge.kt")
        assertTrue(quick.contains("nativeEvalHost"))
        assertTrue(quick.contains("fun runHosted"))
        assertTrue(quick.contains("ScriptApiHost.withHost"))

        val rhino = read("app/src/main/java/com/shadow/allthings/script/JsRuntime.kt")
        assertTrue(rhino.contains("fun runHosted"))
        assertTrue(rhino.contains("\"__shadowNative\""))

        val jni = read("app/src/main/cpp/quickjs_jni.c")
        assertTrue(jni.contains("Java_com_shadow_allthings_script_QuickJsBridge_nativeEvalHost"))
        assertTrue(jni.contains("com/shadow/allthings/script/ScriptApiHost"))
        assertTrue(jni.contains("nativeDispatch"))

        val core = read("app/src/main/cpp/shadow_qjs_core.c")
        assertTrue(core.contains("\"__shadowNative\""))
        assertTrue(core.contains("shadow_qjs_eval_host"))

        // 静态闸门：脚本 file() 可用，但 Rhino 的 Java File 构造仍必须拦截
        assertTrue(ScriptGuard.inspect("file('read', 'a.txt')", "js").allowed)
        assertFalse(ScriptGuard.inspect("new File('/etc/passwd')", "js").allowed)
        assertFalse(ScriptGuard.inspect("Java.type('java.lang.Runtime')", "js").allowed)
    }
}
