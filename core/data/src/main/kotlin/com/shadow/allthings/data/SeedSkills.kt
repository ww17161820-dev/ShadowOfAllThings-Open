package com.shadow.allthings.data

import com.shadow.allthings.automation.ActionCodec

/**
 * 预置技能弹药库：安装即点满，无需先跑一遍再学。
 * 所有步骤都是真实可执行的动作链，持久化进技能库 / 工作流 / 武器库。
 */
/** 预置技能包版本存储：由设置层的版本存储实现，数据层不反向依赖 app。 */
interface SeedVersionStore {
    var seedSkillsVersion: Int
}

object SeedSkills {

    /** 技能包版本，改动内容时递增即可重新注入。 */
    const val VERSION = 1

    private data class Card(
        val name: String,
        val goal: String,
        val keywords: List<String>,
        val steps: List<ActionStep>
    )

    private fun open(app: String) = ActionStep(ActionType.OPEN_APP, target = app)
    private fun wait(ms: Long) = ActionStep(ActionType.WAIT, durationMs = ms)
    private fun tapText(text: String) = ActionStep(ActionType.TAP_TEXT, target = text)
    private fun input(text: String) = ActionStep(ActionType.INPUT_TEXT, value = text)
    // 相对方向手势：真机执行时由 RelativeSwipe 按屏幕尺寸动态解析，零硬编码坐标
    private fun swipeDown() = ActionStep(ActionType.SWIPE, value = "0,1")
    private fun swipeUp() = ActionStep(ActionType.SWIPE, value = "0,-1")

    private val cards: List<Card> = listOf(
        Card(
            "打开微信", "打开微信",
            listOf("微信", "wechat", "发消息"),
            listOf(open("微信"), wait(1200))
        ),
        Card(
            "打开支付宝", "打开支付宝",
            listOf("支付宝", "alipay", "付款"),
            listOf(open("支付宝"), wait(1200))
        ),
        Card(
            "打开相机", "打开相机准备拍照",
            listOf("相机", "拍照", "camera"),
            listOf(open("相机"), wait(1200), tapText("拍照"))
        ),
        Card(
            "打开浏览器", "打开浏览器",
            listOf("浏览器", "browser", "上网"),
            listOf(open("浏览器"), wait(1500))
        ),
        Card(
            "打开设置", "打开系统设置",
            listOf("设置", "settings", "配置"),
            listOf(open("设置"), wait(1000))
        ),
        Card(
            "设置-WLAN", "打开设置里的 WLAN 无线网络",
            listOf("WLAN", "wifi", "无线", "网络"),
            listOf(open("设置"), wait(900), tapText("WLAN"), wait(600))
        ),
        Card(
            "设置-蓝牙", "打开设置里的蓝牙",
            listOf("蓝牙", "bluetooth"),
            listOf(open("设置"), wait(900), tapText("蓝牙"), wait(600))
        ),
        Card(
            "设置-电池", "查看设置里的电池与耗电",
            listOf("电池", "电量", "耗电"),
            listOf(open("设置"), wait(900), tapText("电池"), wait(600))
        ),
        Card(
            "设置-存储", "查看设置里的存储空间",
            listOf("存储", "空间", "内存"),
            listOf(open("设置"), wait(900), tapText("存储"), wait(600))
        ),
        Card(
            "设置-应用管理", "打开设置里的应用管理",
            listOf("应用管理", "应用", "卸载"),
            listOf(open("设置"), wait(900), tapText("应用"), wait(800))
        ),
        Card(
            "设置-显示", "打开设置里的显示与亮度",
            listOf("显示", "亮度", "深色"),
            listOf(open("设置"), wait(900), tapText("显示"), wait(600))
        ),
        Card(
            "设置-通知", "打开设置里的通知管理",
            listOf("通知", "消息提醒"),
            listOf(open("设置"), wait(900), tapText("通知"), wait(600))
        ),
        Card(
            "设置-关于手机", "查看设置里的关于手机",
            listOf("关于手机", "版本", "硬件"),
            listOf(open("设置"), wait(900), tapText("关于手机"), wait(600))
        ),
        Card(
            "设置-安全", "打开设置里的密码与安全",
            listOf("安全", "密码", "指纹"),
            listOf(open("设置"), wait(900), tapText("安全"), wait(600))
        ),
        Card(
            "微信-通讯录", "打开微信通讯录",
            listOf("微信通讯录", "联系人"),
            listOf(open("微信"), wait(1500), tapText("通讯录"), wait(800))
        ),
        Card(
            "微信-我", "打开微信的我页面",
            listOf("微信我", "个人中心"),
            listOf(open("微信"), wait(1500), tapText("我"), wait(800))
        ),
        Card(
            "微信搜索", "在微信里搜索内容",
            listOf("微信搜索", "搜一搜"),
            listOf(
                open("微信"), wait(1500), tapText("搜索"), wait(700),
                input("{{text=文件传输助手}}"), wait(800)
            )
        ),
        Card(
            "回桌面", "回到手机桌面",
            listOf("桌面", "主页", "home"),
            listOf(ActionStep(ActionType.HOME), wait(600))
        ),
        Card(
            "返回上一级", "返回上一页",
            listOf("返回", "后退", "back"),
            listOf(ActionStep(ActionType.BACK), wait(400))
        ),
        Card(
            "下滑一屏", "把当前页面往下滑一屏",
            listOf("下滑", "往下翻", "滑动"),
            listOf(swipeDown(), wait(500))
        ),
        Card(
            "上滑一屏", "把当前页面往上滑一屏",
            listOf("上滑", "往上翻"),
            listOf(swipeUp(), wait(500))
        ),
        Card(
            "读屏文字", "截图并用本地 OCR 读出当前画面文字",
            listOf("读屏", "识字", "ocr", "识别文字"),
            listOf(ActionStep(ActionType.VISION_READ))
        ),
        Card(
            "看图点击", "按画面上的文字坐标点击",
            listOf("看图点击", "图像点击", "点这个文字"),
            listOf(
                ActionStep(ActionType.TAP_VISION_TEXT, target = "{{text=确定}}"),
                wait(600)
            )
        ),
        Card(
            "屏幕校验", "检查当前画面是否出现指定文字",
            listOf("校验", "检查画面", "断言"),
            listOf(ActionStep(ActionType.SCREENSHOT_CHECK, expect = "{{text=确定}}"))
        ),
        Card(
            "通知提醒", "给自己发一条通知",
            listOf("通知我", "提醒我"),
            listOf(ActionStep(ActionType.NOTIFY, target = "{{text=影子提醒}}"))
        )
    )

    private data class SeedWorkflow(val name: String, val trigger: String, val steps: List<ActionStep>)

    private val seedWorkflows: List<SeedWorkflow> = listOf(
        SeedWorkflow(
            "每日读屏巡检 08:00", "daily:08:00",
            listOf(ActionStep(ActionType.HOME), wait(800), ActionStep(ActionType.VISION_READ))
        ),
        SeedWorkflow(
            "每日回桌面整理 21:00", "daily:21:00",
            listOf(ActionStep(ActionType.HOME), wait(800))
        ),
        SeedWorkflow(
            "联网后读屏确认", "net=online",
            listOf(ActionStep(ActionType.HOME), wait(600), ActionStep(ActionType.VISION_READ))
        )
    )

    /** 常用 App：安装后即可直接说「打开某个 App」。 */
    private val commonApps = listOf(
        "微信", "支付宝", "QQ", "抖音", "快手", "淘宝", "京东", "美团",
        "高德地图", "网易云音乐", "哔哩哔哩", "相机", "相册", "计算器",
        "时钟", "日历", "浏览器", "文件管理", "应用商店", "设置"
    )

    /** 系统设置页快捷入口，全部是真实存在的设置项文字。 */
    private val settingsEntries = listOf(
        "WLAN", "蓝牙", "移动网络", "个人热点", "电池", "存储", "应用",
        "显示", "声音", "通知", "位置信息", "安全", "隐私", "账号",
        "语言和输入法", "无障碍", "开发者选项"
    )

    /** 由内置能力自动派生出来的技能卡（打开类 / 设置类 / 通用操控类）。 */
    private val generated: List<Card> = buildList {
        commonApps.forEach { app ->
            add(
                Card(
                    "打开$app",
                    "打开$app",
                    listOf(app, "启动$app", "进入$app"),
                    listOf(open(app), wait(1200))
                )
            )
        }
        settingsEntries.forEach { entry ->
            add(
                Card(
                    "设置-$entry",
                    "打开设置里的$entry",
                    listOf(entry, "设置$entry", "$entry 在哪"),
                    listOf(open("设置"), wait(900), tapText(entry), wait(600))
                )
            )
        }
        add(Card("左滑一屏", "把当前页面往左滑", listOf("左滑"), listOf(
            ActionStep(ActionType.SWIPE, value = "-1,0"), wait(400)
        )))
        add(Card("右滑一屏", "把当前页面往右滑", listOf("右滑"), listOf(
            ActionStep(ActionType.SWIPE, value = "1,0"), wait(400)
        )))
        add(Card("点击文字", "在当前画面按文字点击", listOf("点击", "点文字"), listOf(
            tapText("{{text=确定}}"), wait(500)
        )))
        add(Card("输入文字", "在当前输入框里输入内容", listOf("输入", "打字"), listOf(
            input("{{text=你好}}"), wait(400)
        )))
        add(Card("列表下滑", "让列表往下滚动", listOf("滚动", "翻页"), listOf(
            ActionStep(ActionType.SCROLL_FORWARD), wait(400)
        )))
        add(Card("等待三秒", "等待三秒再继续", listOf("等待", "等一下"), listOf(wait(3000))))
    }

    private data class SeedTool(val name: String, val description: String, val code: String)

    private val tools: List<SeedTool> = listOf(
        SeedTool(
            "文本清洗与词频",
            "去重、去空行并统计高频词，适合整理剪贴板长文。",
            """
import re, collections
text = input_text if 'input_text' in globals() else ''
words = re.findall(r'[\u4e00-\u9fa5]{2,}|[A-Za-z]{3,}', text)
counter = collections.Counter(words)
print('字符数', len(text))
for w, c in counter.most_common(20):
    print(c, w)
""".trimIndent()
        ),
        SeedTool(
            "批量重命名预览",
            "给指定目录生成安全的重命名预览，不会直接改文件。",
            """
import os
base = input_text if 'input_text' in globals() else ''
if base and os.path.isdir(base):
    for i, name in enumerate(sorted(os.listdir(base))[:50]):
        print('%03d %s' % (i, name))
else:
    print('请在输入里给出目录路径')
""".trimIndent()
        ),
        SeedTool(
            "端口连通快测",
            "对常见端口做一次本地连通性快测，判断服务是否在线。",
            """
import socket
host = (input_text or '127.0.0.1').strip()
for port in (22, 80, 443, 3000, 5000, 8000, 8080, 11434):
    s = socket.socket()
    s.settimeout(0.35)
    try:
        s.connect((host, port))
        print(port, 'OPEN')
    except Exception:
        pass
    finally:
        s.close()
""".trimIndent()
        )
    )

    /** 注入预置技能包；已注入同版本则跳过（force=true 时强制重灌）。 */
    fun install(
        memory: AutomationMemoryRepository,
        workflowRepo: WorkflowRepository,
        settings: SeedVersionStore,
        force: Boolean = false
    ): Int {
        if (!force && settings.seedSkillsVersion >= VERSION) return 0
        var count = 0
        val existingSkills = memory.skills().map { it.name }.toMutableSet()
        (cards + generated).forEach { card ->
            if (!existingSkills.add(card.name)) return@forEach
            memory.saveSkill(
                name = card.name,
                goal = card.goal,
                keywords = card.keywords,
                steps = ActionCodec.encode(card.steps),
                successCount = 1,
                failCount = 0,
                avgMs = 0
            )
            count++
        }
        val existingFlows = workflowRepo.all().map { it.name }.toMutableSet()
        seedWorkflows.forEach { flow ->
            if (!existingFlows.add(flow.name)) return@forEach
            workflowRepo.save(flow.name, flow.trigger, ActionCodec.encode(flow.steps), enabled = true)
            count++
        }
        val existingTools = memory.tools().map { it.name }.toMutableSet()
        tools.forEach { tool ->
            if (!existingTools.add(tool.name)) return@forEach
            memory.saveTool(tool.name, "python", tool.code, tool.description)
            count++
        }
        settings.seedSkillsVersion = VERSION
        memory.audit("seed", "注入预置技能包", "新增 $count 项")
        return count
    }
}
