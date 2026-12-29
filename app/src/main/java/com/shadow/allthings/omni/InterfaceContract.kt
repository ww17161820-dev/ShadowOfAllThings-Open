package com.shadow.allthings.omni

/**
 * v5.2.4 第 13 节：全模块统一接口契约。
 *
 * 34 张能力卡、89 项工具、24 门学科、9,581 张技能卡全部走这一套输入输出与错误码，
 * 禁止各模块自造返回结构、禁止只报“未知失败”。
 */
object InterfaceContract {

    /** 统一错误码：固定 12 类，每条都必须能落到真机可见的原因。 */
    enum class Code {
        OK,
        DENIED_PERMISSION,
        NOT_READY,
        NO_TARGET,
        INJECT_BLOCKED,
        TIMEOUT,
        SANDBOX_ERROR,
        MODEL_ERROR,
        NETWORK_DENIED,
        HIGH_RISK_403,
        UNSUPPORTED,
        UNKNOWN;

        /** 给用户看的中文原因，禁止空字符串。 */
        val reason: String
            get() = when (this) {
                OK -> "成功"
                DENIED_PERMISSION -> "缺少授权：请在权限总控台开启对应项"
                NOT_READY -> "模块尚未就绪（初始化中或服务未连接）"
                NO_TARGET -> "界面上找不到目标元素"
                INJECT_BLOCKED -> "目标界面拒绝注入（自绘/系统弹窗），需 Shizuku 通道"
                TIMEOUT -> "执行超时"
                SANDBOX_ERROR -> "沙箱执行出错"
                MODEL_ERROR -> "本地大脑推理异常"
                NETWORK_DENIED -> "网络被策略拒绝"
                HIGH_RISK_403 -> "高危操作（支付/银行/密码）按设计永久拒绝"
                UNSUPPORTED -> "当前机型或系统版本不支持"
                UNKNOWN -> "未分类异常"
            }
    }

    /** 统一输入：模块 id + 能力名 + 参数 + 期限。 */
    data class ModuleRequest(
        val id: String,
        val capability: String,
        val args: Map<String, Any?> = emptyMap(),
        val deadlineMs: Long = 20_000L
    )

    /** 统一输出：ok + 错误码 + 数据 + 人读原因 + 步骤号 + 耗时。 */
    data class ModuleResult(
        val ok: Boolean,
        val code: Code,
        val data: Map<String, Any?> = emptyMap(),
        val detail: String = "",
        val step: Int = 0,
        val elapsedMs: Long = 0L
    ) {
        companion object {
            fun ok(detail: String, step: Int = 0, elapsedMs: Long = 0L, data: Map<String, Any?> = emptyMap()) =
                ModuleResult(true, Code.OK, data, detail, step, elapsedMs)

            fun fail(code: Code, detail: String = "", step: Int = 0, elapsedMs: Long = 0L) =
                ModuleResult(false, code, emptyMap(), detail.ifBlank { code.reason }, step, elapsedMs)
        }
    }

    /** 所有模块实现这一条，注册到 [Registry]。 */
    interface Module {
        val id: String
        val capabilities: Set<String>
        suspend fun invoke(request: ModuleRequest): ModuleResult
    }

    /** 统一注册表：34 卡 / 89 工具 / 24 学科 / 技能卡按 id 落表，可枚举数量。 */
    object Registry {
        private val modules = LinkedHashMap<String, Module>()

        @Synchronized
        fun register(module: Module) {
            modules[module.id] = module
        }

        @Synchronized
        fun find(id: String): Module? = modules[id]

        @Synchronized
        fun all(): List<Module> = modules.values.toList()

        @Synchronized
        fun count(): Int = modules.size

        @Synchronized
        fun capabilities(): Set<String> = modules.values.flatMap { it.capabilities }.toSet()

        /** 防御式调用：任何模块抛异常都归一成 TIMEOUT / UNKNOWN，绝不把崩溃抛给上层。 */
        suspend fun dispatch(request: ModuleRequest): ModuleResult {
            val module = find(request.id)
                ?: return ModuleResult.fail(Code.NO_TARGET, "未注册模块：${request.id}")
            val started = System.currentTimeMillis()
            return try {
                module.invoke(request).copy(elapsedMs = System.currentTimeMillis() - started)
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                ModuleResult.fail(Code.TIMEOUT, "超过 ${request.deadlineMs}ms 未完成", 0, System.currentTimeMillis() - started)
            } catch (e: Throwable) {
                ModuleResult.fail(
                    Code.UNKNOWN,
                    "${e.javaClass.simpleName}: ${e.message ?: "无消息"}",
                    0,
                    System.currentTimeMillis() - started
                )
            }
        }
    }
}
