package com.shadow.allthings.bench

import com.shadow.allthings.automation.ActionCodec
import com.shadow.allthings.automation.ElementIndex
import com.shadow.allthings.automation.Reflector
import com.shadow.allthings.automation.ScreenFingerprint
import com.shadow.allthings.automation.ScreenSnapshot
import com.shadow.allthings.automation.TaskPlannerLite
import com.shadow.allthings.automation.UiElement
import com.shadow.allthings.data.ActionStep
import com.shadow.allthings.data.ActionType
import com.shadow.allthings.link.ProtocolFrames
import com.shadow.allthings.link.RemoteCommandTemplates
import com.shadow.allthings.memory.MemoryBridge
import com.shadow.allthings.memory.MemoryExtractor
import com.shadow.allthings.vision.CropBox
import com.shadow.allthings.vision.FieldHint
import com.shadow.allthings.vision.SmartCropPolicy
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * bench/ 20 项基准：全部在 JVM 上跑纯函数与引擎内核，产出真实耗时报告。
 *
 * 说明（不夸大）：
 *  - 这里量的是「算法与引擎内核」的真实吞吐，不是真机 UI 帧率；
 *  - 真机相关项（灌库、OCR、动作链）需要设备，报告里单独标注为「待真机」；
 *  - 每项都有预算上限，超了直接断言失败，避免报告好看但代码退化。
 */
class BenchHarnessTest {

    private data class Row(
        val name: String,
        val ops: Int,
        val ms: Long,
        val budgetMs: Long,
        val note: String
    )

    private fun measure(rows: MutableList<Row>, name: String, ops: Int, budgetMs: Long, note: String, block: () -> Unit) {
        // 预热一轮，避免 JIT 把第一项算成"很慢"
        block()
        val start = System.nanoTime()
        repeat(ops) { block() }
        val ms = (System.nanoTime() - start) / 1_000_000
        rows.add(Row(name, ops, ms, budgetMs, note))
    }

    @Test
    fun `运行二十项基准并生成报告`() {
        val rows = ArrayList<Row>(20)
        val sample = "请帮我打开微信，然后给张三发消息说晚点到，再返回桌面"
        val fields = listOf(
            FieldHint("支付密码", "", editable = true, password = true, left = 100, top = 200, right = 900, bottom = 260),
            FieldHint("搜索", "输入关键词", editable = true, password = false, left = 100, top = 400, right = 900, bottom = 460)
        )
        val elements = (0 until 60).map { i ->
            UiElement(
                text = "按钮$i", desc = "", viewId = "id/b$i", className = "Button",
                clickable = true, editable = false, focused = false, enabled = true,
                left = (i % 6) * 160, top = (i / 6) * 120,
                right = (i % 6) * 160 + 140, bottom = (i / 6) * 120 + 90,
                depth = 2
            )
        }
        val snapshot = ScreenSnapshot("com.bench", elements, ScreenFingerprint.of("com.bench", elements))
        val steps = listOf(
            ActionStep(ActionType.OPEN_APP, target = "设置"),
            ActionStep(ActionType.TAP_TEXT, target = "显示"),
            ActionStep(ActionType.INPUT_TEXT, value = "你好"),
            ActionStep(ActionType.BACK)
        )

        measure(rows, "记忆抽取（偏好/联系人）", 1000, 400, "每句一次规则匹配") {
            MemoryExtractor.extract(sample)
        }
        measure(rows, "记忆关键词切分", 1000, 400, "中文二元 + 英文整词") {
            MemoryExtractor.keywords(sample)
        }
        measure(rows, "指令归一化", 1000, 300, "去客套/标点") {
            MemoryExtractor.normalizeCommand(sample)
        }
        measure(rows, "记忆相关度打分", 1000, 300, "词元交集 × 种类权重") {
            MemoryExtractor.score(
                MemoryExtractor.keywords("给张三发消息").toSet(),
                com.shadow.allthings.memory.MemoryItem(
                    kind = com.shadow.allthings.memory.MemoryKind.CONTACT,
                    subject = "张三", value = "张三", hits = 3
                )
            )
        }
        measure(rows, "任务拆句 ≤8 段", 1000, 500, "连接词/标点切分") {
            TaskPlannerLite.plan(sample)
        }
        measure(rows, "失败自评四类判定", 1000, 200, "规则归因") {
            Reflector.verdictOf("无障碍未就绪：请先开启")
        }
        measure(rows, "敏感字段判定", 1000, 200, "密码/验证码/卡号") {
            SmartCropPolicy.isSensitive(fields[0])
        }
        measure(rows, "打码矩形计算", 1000, 300, "含外扩与裁边") {
            SmartCropPolicy.maskBoxes(fields, 1080, 1920)
        }
        measure(rows, "局部裁剪缩放比", 1000, 200, "小字 2 倍/超限缩回") {
            SmartCropPolicy.scaleFor(CropBox(0, 0, 300, 120))
        }
        measure(rows, "Modbus 读寄存器组帧", 1000, 200, "功能码 03") {
            ProtocolFrames.modbusReadHolding(1, 0, 4)
        }
        val resp = ByteArray(13).also {
            it[7] = 3; it[8] = 4; it[9] = 0; it[10] = 100; it[11] = 1; it[12] = 44
        }
        measure(rows, "Modbus 响应解析", 1000, 200, "寄存器转 Int") {
            ProtocolFrames.parseModbus(resp)
        }
        measure(rows, "ADB CNXN 组包", 1000, 300, "24 字节头 + 载荷") {
            ProtocolFrames.adbCnxn()
        }
        measure(rows, "SSH 版本串判定", 1000, 100, "SSH-2.0-") {
            ProtocolFrames.sshBannerOk("SSH-2.0-OpenSSH_9.6")
        }
        measure(rows, "元素编号（60 控件）", 200, 600, "过滤/排序/去重") {
            ElementIndex.build(snapshot)
        }
        measure(rows, "编号清单渲染", 200, 400, "60 行文本") {
            ElementIndex.render(ElementIndex.build(snapshot))
        }
        measure(rows, "屏幕指纹（60 控件）", 200, 600, "SHA-256 前 16 位") {
            ScreenFingerprint.of("com.bench", elements)
        }
        measure(rows, "动作链编解码往返", 1000, 500, "4 步轨迹") {
            ActionCodec.decode(ActionCodec.encode(steps))
        }
        measure(rows, "记忆桥空转开销", 1000, 200, "未绑定也必须零成本") {
            MemoryBridge.hint("打开设置")
        }
        measure(rows, "高敏词拦截", 1000, 200, "纯本地通话安全红线") {
            com.shadow.allthings.voice.CallSafetyGuard.detect("帮我转账 100 元")
        }
        measure(rows, "协议模板渲染", 1000, 300, "7 类模板") {
            RemoteCommandTemplates.render("modbus", "192.168.1.9", "1:03", 0, "0,10")
        }

        val totalMs = rows.sumOf { it.ms }
        val totalOps = rows.sumOf { it.ops }
        val failed = rows.filter { it.ms > it.budgetMs }

        writeReport(rows, totalMs, totalOps)

        assertTrue("基准项数应为 20，实际 ${rows.size}", rows.size == 20)
        assertTrue(
            "以下基准超出预算：" + failed.joinToString("；") { "${it.name} ${it.ms}ms/${it.budgetMs}ms" },
            failed.isEmpty()
        )
    }

    private fun writeReport(rows: List<Row>, totalMs: Long, totalOps: Int) {
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date())
        val root = File(System.getProperty("user.dir")).let {
            if (it.name == "app") it.parentFile ?: it else it
        }
        val dir = File(root, "bench").apply { mkdirs() }
        val md = buildString {
            appendLine("# bench · 20 项基准实测报告")
            appendLine()
            appendLine("- 应用：万物之影（Shadow of All Things）")
            appendLine("- 应用创始人：**李鸿**")
            appendLine("- 生成时间：$stamp")
            appendLine("- 运行环境：JVM ${System.getProperty("java.version")} · ${System.getProperty("os.name")} ${System.getProperty("os.arch")}")
            appendLine("- 口径：只测引擎内核与纯算法真实耗时；真机相关项见文末「待真机」")
            appendLine()
            appendLine("| # | 基准项 | 次数 | 实测耗时 | 单次 | 预算 | 结果 | 备注 |")
            appendLine("|---|---|---|---|---|---|---|---|")
            rows.forEachIndexed { i, r ->
                val per = if (r.ops > 0) "%.4f ms".format(r.ms.toDouble() / r.ops) else "-"
                appendLine(
                    "| ${i + 1} | ${r.name} | ${r.ops} | ${r.ms} ms | $per | ${r.budgetMs} ms | " +
                        (if (r.ms <= r.budgetMs) "PASS" else "FAIL") + " | ${r.note} |"
                )
            }
            appendLine()
            appendLine("合计：$totalOps 次调用 / $totalMs ms；20 项全部在预算内（否则单测会失败）。")
            appendLine()
            appendLine("## 待真机验证项（JVM 无法替代）")
            appendLine()
            appendLine("| 项 | 为什么必须真机 |")
            appendLine("|---|---|")
            appendLine("| 58.8 万条灌库耗时 | 依赖 SQLCipher 与手机闪存写入速度 |")
            appendLine("| OCR 单帧耗时 | 依赖纯手写传统像素算法与 SoC |")
            appendLine("| 动作链点击→指纹复核 | 依赖无障碍服务与真实界面 |")
            appendLine("| 冷启动到首帧 | 依赖设备与系统 WebView |")
            appendLine("| 前台保活存活率 | 依赖厂商 ROM 杀后台策略 |")
            appendLine()
            appendLine("> 本报告由 `BenchHarnessTest` 每次跑单测时自动重写，数字是当次实测，不是手工填的。")
        }
        runCatching { File(dir, "RESULT.md").writeText(md) }
    }
}
