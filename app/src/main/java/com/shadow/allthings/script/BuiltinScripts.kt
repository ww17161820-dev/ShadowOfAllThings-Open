package com.shadow.allthings.script

/**
 * 内置脚本：直接跑在 [ScriptApiRouter] 映射层上，展示 6 类 API 的真实用法。
 *
 * 每个脚本都满足：· 通过 [ScriptGuard] 静态闸门；· 只调用 [ScriptApiRouter.APIS] 里的白名单函数；
 * · 只做可撤销、可读屏验证的真实动作，不用任何占位输出。
 */
object BuiltinScripts {

    data class Builtin(
        val id: String,
        val title: String,
        val explanation: String,
        val code: String
    )

    /** 读屏 → 点文字 → 再读屏确认（无障碍 + 界面文字）。 */
    val screenTap = Builtin(
        id = "screen_tap",
        title = "读屏点击并复核",
        explanation = "读取当前界面文字，按文字点击目标按钮，再读一次屏确认界面已变化",
        code = """
            var before = screen();
            print("操作前界面：");
            print(before);
            clickText("设置");
            wait(800);
            var after = screen();
            if (after === before) {
                print("界面未变化，目标可能不存在");
            } else {
                print("点击成功，界面已刷新");
            }
        """.trimIndent()
    )

    /** launch → wait → clickText → back 的完整应用内导航。 */
    val openAndBack = Builtin(
        id = "open_and_back",
        title = "打开应用后返回",
        explanation = "打开指定应用，等待界面就绪，按文字点一个入口，最后返回桌面",
        code = """
            try {
                launch("设置");
                wait(1000);
                print("已进入应用");
                clickText("网络和互联网");
                wait(600);
                back();
                home();
                print("已返回桌面");
            } catch (e) {
                print("流程中止：" + e.message);
            }
        """.trimIndent()
    )

    /** 组合动作：滑动浏览 + 坐标点按。 */
    val swipeBrowse = Builtin(
        id = "swipe_browse",
        title = "滑动浏览列表",
        explanation = "向上滑动列表两屏，读取每屏文字摘要，最后点击一个坐标点做确认",
        code = """
            for (var i = 0; i < 2; i++) {
                swipe(540, 1500, 540, 500, 350);
                wait(500);
                var page = screen();
                print("第 " + (i + 1) + " 屏字数：" + page.length);
            }
            click(540, 1200);
        """.trimIndent()
    )

    /** HTTPS 只读请求 + JSON 解析。 */
    val httpJson = Builtin(
        id = "http_json",
        title = "拉取 JSON 并提取字段",
        explanation = "对公网 https 接口发 GET 请求，解析 JSON 并打印关键字段",
        code = """
            var res = http("https://api.github.com/repos/quickjs-ng/quickjs");
            print("HTTP 状态：" + res.code + "（" + res.elapsedMs + "ms）");
            var data = JSON.parse(res.body);
            print("名称：" + data.full_name);
            print("星标：" + data.stargazers_count);
            print("许可证：" + (data.license ? data.license.spdx_id : "无"));
        """.trimIndent()
    )

    /** 沙箱文件读写闭环。 */
    val fileRoundtrip = Builtin(
        id = "file_roundtrip",
        title = "沙箱文件读写闭环",
        explanation = "写入一份记录，读回并校验内容，列出目录后再删除",
        code = """
            var content = "token=shadow-" + 2026;
            file("write", "notes/demo.txt", content);
            var readBack = file("read", "notes/demo.txt");
            print("读回一致：" + (readBack === content));
            print("目录内容：" + file("list", "notes").join(", "));
            file("delete", "notes/demo.txt");
            print("删除后仍存在：" + file("exists", "notes/demo.txt"));
        """.trimIndent()
    )

    /** 多动作 + 异常兜底。 */
    val guardedFlow = Builtin(
        id = "guarded_flow",
        title = "带异常兜底的界面流程",
        explanation = "点击失败时捕获异常并读屏留证，不中断整个脚本",
        code = """
            try {
                clickText("不存在的按钮");
            } catch (e) {
                print("预期内失败：" + e.message);
            }
            var outline = screen();
            print("当前界面字数：" + outline.length);
            wait(200);
        """.trimIndent()
    )

    val all: List<Builtin> = listOf(screenTap, openAndBack, swipeBrowse, httpJson, fileRoundtrip, guardedFlow)

    fun byId(id: String): Builtin? = all.firstOrNull { it.id == id }
}
