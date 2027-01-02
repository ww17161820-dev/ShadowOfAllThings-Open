package com.shadow.allthings.core

import com.shadow.allthings.data.KnowledgeLibrary
import com.shadow.allthings.vision.VisionHub

/**
 * 不可拆分全能核心底座：内置能力自检。
 *
 * 判定原则：只报告**本机真实状态**，缺失就写「降级 / 未导入」，
 * 绝不把"没装"写成"已就绪"。OCR / 离线语音等属于可选资源包，
 * 缺失只会让附属功能降级，编程与自动化主链路不受影响。
 */
object CoreBase {

    data class Module(
        val name: String,
        val builtIn: Boolean,
        val ready: Boolean,
        val note: String
    )

    fun modules(runtime: ShadowRuntime): List<Module> {
        val graphReady = runtime.ready
        val list = ArrayList<Module>(10)

        // 1. 拟人思考 8 步思维链（纯原生，无外部依赖；按真实运行图状态报告）
        list.add(Module("拟人思考 · 8 步思维链", true, graphReady, "ReasoningChain 确定性状态机"))
        // 2. 推演决策：任务规划 + DAG 并行
        list.add(
            Module(
                "推演决策 · 任务规划", true,
                graphReady && com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CoreBase") { runtime.planner; runtime.swarmDag }.isSuccess,
                "TaskPlanner + SwarmDagRunner（多核并行分派）"
            )
        )
        // 3. 蛛网调度：进程内神经总线（按真实订阅者计算，无人订阅就如实报离线）
        val busOnline = com.shadow.allthings.bus.NerveBus.onlineCount()
        list.add(
            Module(
                "蛛网调度 · 神经总线", true, busOnline > 0,
                "NerveBus/EventDispatcher 当前真实订阅 $busOnline 个（${com.shadow.allthings.bus.NerveBus.onlineModules().take(4).joinToString("、")}）"
            )
        )
        // 4. 万能适配器：设备 / 协议 / 家居
        list.add(
            Module(
                "万能适配器", true, graphReady && com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CoreBase") { runtime.link }.isSuccess,
                "BLE/USB/MQTT/HA/MDNS" +
                    if (graphReady && runtime.mqtt == null) "（MQTT 未装配，其余正常）" else ""
            )
        )
        // 5. 知识过滤蒸馏：OECD 七大知识库闭环
        list.add(
            Module(
                "知识过滤蒸馏 · 七库闭环", true, graphReady,
                "规划→采集→蒸馏→预检→复核→可信入库（全程审计）"
            )
        )
        // 6. 多语言代码生成 + 沙箱验证
        list.add(
            Module(
                "代码生成 + 沙箱验证", true, graphReady && com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CoreBase") { runtime.sandbox }.isSuccess,
                "Python(Chaquopy) + QuickJS/JS 沙箱，超时与步数受限"
            )
        )
        // 7. 脚本调度引擎
        list.add(
            Module(
                "脚本调度引擎", true,
                graphReady && com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CoreBase") { runtime.engine; runtime.alarms }.isSuccess,
                "WorkflowEngine + AlarmScheduler（定时/条件/离线重放）"
            )
        )
        // 8. 七大知识库本体
        list.add(
            Module(
                "OECD 七大知识库", true, graphReady && com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CoreBase") { runtime.knowledge }.isSuccess,
                "排障 / 游戏 / 生活法规 / 科学人文 / 编程架构 / 网络安全"
            )
        )
        // 9. 看屏 OCR（纯手写传统像素算法，零第三方识别组件）
        list.add(
            Module(
                "看屏 OCR（纯手写传统算法）", false, true,
                "OcrEngine 纯手写灰度/二值化/投影切字/像素模板匹配；截屏授权后才启用"
            )
        )
        // 10. 端侧中文语音引擎（内置声学频谱字典 + 内置拼音波形合成兜底）
        val asrReady = graphReady && com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CoreBase") { runtime.asr.isReady() }.getOrDefault(false)
        list.add(
            Module(
                "端侧中文语音引擎", true, asrReady,
                if (asrReady) "NativeChineseAsrEngine 内置声学频谱字典 + NativeChineseTtsEngine 媒体播报已就绪（离线开箱即用）"
                else "端侧语音引擎初始化中，主链路不受影响"
            )
        )
        return list
    }

    /** 一行式底座自检（自检命令 / 助手「核心底座」共用）。 */
    fun report(runtime: ShadowRuntime): String {
        val mods = modules(runtime)
        val core = mods.filter { it.builtIn }
        val optional = mods.filterNot { it.builtIn }
        val ready = core.count { it.ready }
        val degraded = optional.filterNot { it.ready }.map { it.name }
        return buildString {
            append("核心底座：${ready}/${core.size} 项内置能力就绪")
            append("｜七库一级分类锁定 ${KnowledgeLibrary.entries.size} 项")
            append("｜OCR ${if (VisionHub.isCaptureReady()) "截屏已授权" else "待授权"}")
            if (degraded.isNotEmpty()) {
                append("｜可选资源未导入：${degraded.joinToString("、")}（仅降级附属功能）")
            }
            val offline = core.filterNot { it.ready }
            if (offline.isNotEmpty()) {
                append("｜异常：${offline.joinToString("、") { it.name }}")
            }
            if (runtime.ready) {
                val net = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CoreBase") { runtime.network.state.value.label }.getOrDefault("未知")
                append("｜网络 $net")
            }
        }
    }

    /** 判定某个动作是否允许在不依赖可选资源的情况下执行（主链路保护）。 */
    fun coreChainAvailable(runtime: ShadowRuntime): Boolean =
        runtime.ready && com.shadow.allthings.diagnostics.ErrorCenter.runCatching("CoreBase") { runtime.sandbox; runtime.knowledge; runtime.engine }.isSuccess
}
