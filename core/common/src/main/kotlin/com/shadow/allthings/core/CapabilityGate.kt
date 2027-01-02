package com.shadow.allthings.core

/**
 * 能力总闸信号（批次 F4）。
 *
 * core 层模块（如 :core:data）不得直接依赖 app 的 CapabilityGuard（那里持有 Context 与 AppGraph），
 * 因此这里只保留一个可注入的判定入口：app 启动时把真实实现（CapabilityGuard.isOn）接上，
 * 未接上时按 defaultOn 处理，语义与 CapabilityGuard 缺少 Context 时一致。
 */
object CapabilityGate {

    @Volatile
    var check: (id: String, defaultOn: Boolean) -> Boolean = { _, defaultOn -> defaultOn }

    fun isOn(id: String, defaultOn: Boolean = true): Boolean = check(id, defaultOn)
}
