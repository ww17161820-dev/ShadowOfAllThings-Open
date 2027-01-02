package com.shadow.allthings.script

import org.mozilla.javascript.BaseFunction
import org.mozilla.javascript.ClassShutter
import org.mozilla.javascript.Context
import org.mozilla.javascript.ContextFactory
import org.mozilla.javascript.EvaluatorException
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.ScriptableObject
import org.mozilla.javascript.Undefined
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Rhino JS 沙箱：ClassShutter 全封 Java 反射入口，独立守护线程 + 超时丢弃，
 * 标准库使用 initSafeStandardObjects 密封。
 *
 * 2.1.1（P1-9）加固：
 *  · 安装 observeInstructionCount 指令计数中断回调，死循环 / 天文级蒙特卡洛会在
 *    截止时间点直接抛 EvaluatorException，不再依赖不可靠的 Thread.interrupt；
 *  · 一旦超时，销毁并重建独立单线程执行器，防止被毒化的线程永久卡住后续脚本。
 */
object JsRuntime {

    data class Outcome(val ok: Boolean, val output: String, val error: String, val elapsedMs: Long)

    /** 每个脚本线程独立的截止时间（Rhino 在任意线程执行，不能共享全局变量）。 */
    private val deadline = ThreadLocal<Long>()

    /** 指令计数步长：每执行约 N 条指令回调一次，兼顾精度与性能。 */
    private const val OBSERVER_STEP = 20_000

    private val contextFactory = object : ContextFactory() {
        override fun makeContext(): Context {
            val cx = super.makeContext()
            cx.optimizationLevel = -1
            // 打开指令计数中断（interpreted 模式下逐条计数）
            cx.instructionObserverThreshold = OBSERVER_STEP
            return cx
        }

        override fun observeInstructionCount(cx: Context, instructionCount: Int) {
            val limit = deadline.get() ?: return
            if (System.currentTimeMillis() > limit) {
                throw EvaluatorException("脚本执行超时，已由指令计数中断回调强制终止")
            }
        }
    }

    @Volatile
    private var executor = newExecutor()

    private fun newExecutor() = Executors.newSingleThreadExecutor { r ->
        Thread(r, "shadow-js-sandbox").apply { isDaemon = true }
    }

    fun run(code: String, timeoutMs: Long = 2000): Outcome = runInternal(code, timeoutMs, null)

    /**
     * 带脚本 API 宿主的执行：注入 `__shadowNative(name, argsJson)`，同步回调到 [host]。
     * 这是 QuickJS 原生库不可用时的同口径回退，脚本 API 行为在两种运行时完全一致。
     */
    fun runHosted(code: String, timeoutMs: Long = 2000, host: (String, String) -> String): Outcome =
        runInternal(code, timeoutMs, host)

    private fun runInternal(code: String, timeoutMs: Long, host: ((String, String) -> String)?): Outcome {
        val started = System.currentTimeMillis()
        val limit = timeoutMs.coerceIn(200, 10_000)
        val worker = executor
        val future = worker.submit(Callable { execute(code, started, started + limit, host) })
        return try {
            future.get(limit, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            future.cancel(true)
            // 超时后执行线程可能已毒化（Rhino 不响应 interrupt）：销毁重建独立执行器
            worker.shutdownNow()
            if (executor === worker) executor = newExecutor()
            Outcome(false, "", "脚本超时（>${limit}ms），已强制丢弃", System.currentTimeMillis() - started)
        } catch (e: Exception) {
            Outcome(false, "", "JS 执行异常：${e.message}", System.currentTimeMillis() - started)
        }
    }

    private fun execute(code: String, started: Long, limitAt: Long, host: ((String, String) -> String)? = null): Outcome {
        val buffer = ByteArrayOutputStream()
        val stream = PrintStream(buffer, true, "UTF-8")
        deadline.set(limitAt)
        val cx = contextFactory.enterContext()
        try {
            cx.languageVersion = 200 // ES6
            cx.setClassShutter(ClassShutter { false })
            val scope = cx.initSafeStandardObjects()
            val log = object : BaseFunction() {
                override fun call(
                    cx: Context?,
                    scope: Scriptable?,
                    thisObj: Scriptable?,
                    args: Array<out Any?>?
                ): Any? {
                    stream.println((args ?: emptyArray()).joinToString(" ") { Context.toString(it) })
                    return Undefined.instance
                }
            }
            val console = cx.newObject(scope)
            ScriptableObject.putProperty(console, "log", log)
            ScriptableObject.putProperty(console, "info", log)
            ScriptableObject.putProperty(console, "warn", log)
            ScriptableObject.putProperty(console, "error", log)
            ScriptableObject.putProperty(scope, "console", console)
            ScriptableObject.putProperty(scope, "print", log)
            if (host != null) {
                val native = object : BaseFunction() {
                    override fun call(
                        cx: Context?,
                        scope: Scriptable?,
                        thisObj: Scriptable?,
                        args: Array<out Any?>?
                    ): Any? {
                        val name = Context.toString(args?.getOrNull(0) ?: "")
                        val argsJson = Context.toString(args?.getOrNull(1) ?: "[]")
                        return host(name, argsJson)
                    }
                }
                ScriptableObject.putProperty(scope, "__shadowNative", native)
            }
            val result = cx.evaluateString(scope, code, "shadow.js", 1, null)
            val text = Context.toString(result)
            if (text.isNotBlank() && text != "undefined") stream.println(text)
            return Outcome(true, buffer.toString("UTF-8"), "", System.currentTimeMillis() - started)
        } catch (t: Throwable) {
            return Outcome(
                false, buffer.toString("UTF-8"),
                "JS 错误：${t.message ?: t.javaClass.simpleName}",
                System.currentTimeMillis() - started
            )
        } finally {
            Context.exit()
            deadline.remove()
        }
    }
}
