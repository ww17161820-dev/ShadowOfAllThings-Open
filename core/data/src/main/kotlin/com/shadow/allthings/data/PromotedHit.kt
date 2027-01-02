package com.shadow.allthings.data

/**
 * 已晋升候选知识的中立检索视图（data 层类型）。
 *
 * 装配层负责把 `KnowledgePromotion.Candidate` 映射成本类型后交给
 * [KnowledgeRepository.promotedSource]，data 层因此无需反向依赖上层晋升库。
 */
data class PromotedHit(
    val id: String,
    val claim: String,
    val answer: String,
    val verifiedKind: String = "candidate",
    val postcondition: String = "",
    val evidenceTraceId: String = "",
    val sources: List<String> = emptyList(),
    val engine: String = ""
)
