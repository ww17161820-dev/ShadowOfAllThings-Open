package com.shadow.allthings.ui

import androidx.compose.runtime.staticCompositionLocalOf
import com.shadow.allthings.core.ShadowRuntime

/**
 * 批次 F3：Compose 层读取注入运行时的唯一通道。
 *
 * 界面组件不再静态读取全局单例；根可组合在 `MainActivity` 用
 * `CompositionLocalProvider(LocalShadowRuntime provides appRuntime)` 提供，
 * 子组件通过 [LocalShadowRuntime].current 拿到同一个 `@Singleton` 运行时实例。
 */
val LocalShadowRuntime = staticCompositionLocalOf<ShadowRuntime> {
    error("LocalShadowRuntime 未提供：请在 MainActivity 根部用 CompositionLocalProvider 注入")
}
