package com.shadow.allthings.core

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * 批次 F3：Hilt 注入入口。
 *
 * 迁移策略（逐步替换 90+ 字段的 AppGraph 单例）：
 * 1. 新增依赖一律走 `@Inject constructor`，由 Hilt 装配；
 * 2. UI 层唯一入口 [ShadowRuntime] 已改为 `@Singleton` 构造注入，不再暴露 `AppGraph` 本身；
 * 3. 一个域迁完就从 `ShadowRuntime` 删一个转发，并同步删掉 `AppGraph` 对应字段，直到 AppGraph 退场。
 */
@Module
@InstallIn(SingletonComponent::class)
object ShadowDiModule {

    @Provides
    @Singleton
    fun provideAppContext(@ApplicationContext context: Context): Context = context
}
