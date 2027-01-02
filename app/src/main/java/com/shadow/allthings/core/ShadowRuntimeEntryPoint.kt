package com.shadow.allthings.core

import android.content.Context
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * 批次 F3：非 Activity 入口（广播接收器 / WorkManager Worker / 后台守护对象）
 * 需要在启动装配前拿到注入运行时的 Hilt 入口。
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface ShadowRuntimeEntryPoint {
    fun shadowRuntime(): ShadowRuntime
}

/** 后台入口统一取注入运行时（广播接收器 / Worker 等无注入宿主）。 */
fun runtimeFrom(context: Context): ShadowRuntime =
    dagger.hilt.android.EntryPointAccessors
        .fromApplication(context.applicationContext, ShadowRuntimeEntryPoint::class.java)
        .shadowRuntime()
