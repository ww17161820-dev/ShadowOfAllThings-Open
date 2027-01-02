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
 * 迁移策略（逐步替换 70+ 字段的 AppGraph 单例）：
 * 1. 新增依赖一律走 `@Inject constructor`，由 Hilt 装配；
 * 2. `AppGraph` 暂时以 `@Singleton` 单出口形式暴露，旧代码（62 个文件）先改写为注入；
 * 3. 一个模块迁完就从 AppGraph 删一个字段，直到 AppGraph 退场。
 */
@Module
@InstallIn(SingletonComponent::class)
object ShadowDiModule {

    @Provides
    @Singleton
    fun provideAppContext(@ApplicationContext context: Context): Context = context

    /** 过渡期桥：既有装配在 ShadowApp.onCreate 完成，这里只暴露单例本身。 */
    @Provides
    @Singleton
    fun provideAppGraph(): AppGraph = AppGraph
}
