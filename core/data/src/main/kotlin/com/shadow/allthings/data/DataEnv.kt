package com.shadow.allthings.data

/**
 * 数据层运行环境信号（批次 F4）。
 *
 * :core:data 不再能读 app 的 BuildConfig，版本号由装配层在启动最早阶段注入。
 * 未注入时按 0 处理（SystemMirror 标记校验会自然失配并重建缓存，不会错认旧镜像）。
 */
object DataEnv {
    @Volatile
    var versionCode: Int = 0
}
