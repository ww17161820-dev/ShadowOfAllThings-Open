package com.shadow.allthings.digital

/** 数字生命对外呈现的生命阶段：由思考/倾听/执行/说话/任务结果与身体状态共同推导。 */
enum class LifePhase(val label: String) {
    SLEEP("休眠"),
    IDLE("待机"),
    LISTENING("倾听"),
    THINKING("思考"),
    ACTING("执行"),
    SPEAKING("发言"),
    DONE("完成"),
    ERROR("异常"),
    TIRED("低功耗")
}

/** 只描述身体感受，不依赖 Android 类型，方便纯 JVM 单测。 */
data class BodySnapshot(
    val batteryPercent: Int = 100,
    val charging: Boolean = false,
    val thermalStatus: Int = 0,
    val availableMemMb: Long = 0L,
    val online: Boolean = true,
    val accessibilityReady: Boolean = false,
    val screenReaderReady: Boolean = false,
    val voiceReady: Boolean = true,
    /** 外设连接摘要（USB/BLE/HID/传感器/Shizuku 等），只记录真实连接。 */
    val peripherals: List<String> = emptyList(),
    val measuredAt: Long = 0L
) {
    val fatigued: Boolean
        get() = thermalStatus >= 4 ||
            (batteryPercent <= 15 && !charging) ||
            (availableMemMb in 1..220)

    val thermalThrottled: Boolean get() = thermalStatus >= 4

    fun bodyNotes(): List<String> = buildList {
        if (batteryPercent <= 15 && !charging) add("电量偏低")
        if (thermalStatus >= 4) add("机身过热")
        if (availableMemMb in 1..220) add("可用内存紧张")
        if (!online) add("离线")
        if (!accessibilityReady) add("无障碍未授权")
        if (charging) add("充电中")
        if (peripherals.isNotEmpty()) add("外设 ${peripherals.size} 项")
    }

    fun summary(): String {
        val notes = bodyNotes()
        return if (notes.isEmpty()) {
            "电量 ${batteryPercent}% · 内存 ${availableMemMb}MB · ${if (online) "在线" else "离线"}"
        } else {
            notes.joinToString(" · ")
        }
    }
}

enum class StepStatus { PENDING, ACTIVE, DONE, FAILED, SKIPPED }

data class TaskStep(
    val title: String,
    val criterion: String = "",
    val status: StepStatus = StepStatus.PENDING
)

enum class TaskStatus { RUNNING, DONE, FAILED, CANCELLED }

data class DigitalTask(
    val title: String,
    val steps: List<TaskStep>,
    val status: TaskStatus = TaskStatus.RUNNING,
    val note: String = "",
    val startedAt: Long = System.currentTimeMillis()
) {
    val progress: Float
        get() {
            if (steps.isEmpty()) return if (status == TaskStatus.DONE) 1f else 0f
            return steps.count { it.status == StepStatus.DONE }.toFloat() / steps.size.toFloat()
        }

    val activeIndex: Int
        get() = steps.indexOfFirst { it.status == StepStatus.ACTIVE }
            .let { if (it >= 0) it else steps.indexOfFirst { it.status == StepStatus.PENDING } }

    fun markActive(index: Int): DigitalTask {
        if (index !in steps.indices) return this
        return copy(
            steps = steps.mapIndexed { i, s ->
                when {
                    i < index && (s.status == StepStatus.PENDING || s.status == StepStatus.ACTIVE) ->
                        s.copy(status = StepStatus.DONE)
                    i == index -> s.copy(status = StepStatus.ACTIVE)
                    else -> s
                }
            }
        )
    }

    fun finish(ok: Boolean, resultNote: String): DigitalTask {
        val nextSteps = if (ok) {
            steps.map { it.copy(status = StepStatus.DONE) }
        } else {
            var failed = false
            steps.map { s ->
                when {
                    s.status == StepStatus.DONE -> s
                    !failed -> {
                        failed = true
                        s.copy(status = StepStatus.FAILED)
                    }
                    else -> s.copy(status = StepStatus.SKIPPED)
                }
            }
        }
        return copy(
            status = if (ok) TaskStatus.DONE else TaskStatus.FAILED,
            steps = nextSteps,
            note = resultNote
        )
    }
}

/** 生命阶段推导：纯函数，界面与单测共用同一套规则。 */
object DigitalLifeState {

    fun derivePhase(
        thinking: Boolean,
        busy: Boolean,
        listening: Boolean,
        speaking: Boolean,
        task: DigitalTask?,
        body: BodySnapshot
    ): LifePhase = when {
        listening -> LifePhase.LISTENING
        thinking -> LifePhase.THINKING
        busy -> LifePhase.ACTING
        speaking -> LifePhase.SPEAKING
        task?.status == TaskStatus.FAILED -> LifePhase.ERROR
        task?.status == TaskStatus.DONE -> LifePhase.DONE
        body.fatigued -> LifePhase.TIRED
        else -> LifePhase.IDLE
    }

    /** 映射到 3D 机神角色状态，缺少疲劳态时回退待机由身体面板表达。 */
    fun faceOf(phase: LifePhase): String = when (phase) {
        LifePhase.SLEEP -> "休眠"
        LifePhase.IDLE -> "待机"
        LifePhase.LISTENING -> "倾听"
        LifePhase.THINKING -> "思考"
        LifePhase.ACTING -> "执行"
        LifePhase.SPEAKING -> "发言"
        LifePhase.DONE -> "完成"
        LifePhase.ERROR -> "异常"
        LifePhase.TIRED -> "低功耗"
    }
}
