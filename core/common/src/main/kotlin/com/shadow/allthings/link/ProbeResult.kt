package com.shadow.allthings.link

/** 一次真实探活/收发的结果。失败必须带原因，绝不返回乐观的「好像连上了」。 */
data class ProbeResult(
    val ok: Boolean,
    val protocol: String,
    val latencyMs: Long,
    val detail: String,
    val payload: String = ""
)
