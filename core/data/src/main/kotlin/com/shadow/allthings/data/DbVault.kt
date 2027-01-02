package com.shadow.allthings.data

/**
 * 数据库口令保险箱的最小契约（批次 F4）。
 *
 * app 侧的密钥保险箱（Android Keystore）实现本接口；数据层（:core:data）
 * 只依赖这个契约，不反向依赖 app 的具体实现。
 */
interface DbVault {
    fun dbPassphrase(): String
    fun resetDbPassphrase()
}
