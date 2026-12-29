package com.shadow.allthings.bus

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.concurrent.ConcurrentHashMap

/**
 * 神经总线：全模块共用一条进程内广播通道。
 *
 * 用 Kotlin SharedFlow 实现（不引 JeroMQ：ZeroMQ 的 broker 模型对单进程内通信用不上，
 * 反而多一层 JNI 与线程开销）。任何模块 emit 一条 [Signal]，语音、视觉、技能、
 * 工作流、界面同时收到——这就是"一处发令、全车咬合"的落点。
 */
object NerveBus {

    /** 总线信号类型。 */
    enum class Kind {
        VOICE, TEXT, VISION, ACTION, SKILL, WORKFLOW, MEMORY, SYSTEM, BOOT
    }

    data class Signal(
        val kind: Kind,
        val source: String,
        val detail: String,
        val at: Long = System.currentTimeMillis()
    )

    private val _stream = MutableSharedFlow<Signal>(
        replay = 0,
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    val stream: SharedFlow<Signal> = _stream.asSharedFlow()

    /** 各模块订阅计数（用于界面展示"热备在线"模块数，不是假数据）。 */
    private val subscribers = ConcurrentHashMap<String, Int>()

    @Volatile
    var lastSignal: Signal? = null
        private set

    @Volatile
    var deliveredCount: Long = 0L
        private set

    init {
        // 1.16.7：接入统一 EventDispatcher，保证有真实订阅者消费与审计
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("NerveBus") {
            com.shadow.allthings.runtime.EventDispatcher.register("nerve-bus") { e ->
                if (e.kind.startsWith("nerve.")) {
                    deliveredCount++
                    com.shadow.allthings.runtime.AuditFlow.record("nerve_bus", e.source, e.detail.take(120))
                }
            }
        }
    }

    fun emit(kind: Kind, source: String, detail: String) {
        val signal = Signal(kind, source, detail.take(160))
        lastSignal = signal
        _stream.tryEmit(signal)
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("NerveBus") {
            com.shadow.allthings.runtime.EventDispatcher.publish("nerve.${kind.name}", source, detail)
        }
    }

    fun attach(name: String) {
        subscribers.merge(name, 1, Int::plus)
    }

    fun detach(name: String) {
        subscribers.computeIfPresent(name) { _, v -> (v - 1).takeIf { it > 0 } }
    }

    fun onlineModules(): List<String> = (subscribers.keys +
        com.shadow.allthings.runtime.EventDispatcher.subscriberIds()).distinct().sorted()

    fun onlineCount(): Int = onlineModules().size
}
