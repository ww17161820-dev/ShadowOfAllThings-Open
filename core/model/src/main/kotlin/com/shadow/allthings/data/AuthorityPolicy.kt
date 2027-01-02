package com.shadow.allthings.data

import java.net.URI

/**
 * 2.1.1 P0-4：权威来源硬校验（知识库 / 镜像 / 晋升三条链路共用）。
 *
 * 铁律：
 *  1. 高敏权威子标签（临床医疗、法律法规、办事流程、安全应急、金融规章、劳动用工）
 *     只有同时满足 verified && authority_checked 且 source 属于**真实官方机构或严格点边界官方域名白名单**
 *     才允许 trusted = true；
 *  2. COIG-CQIA / 百度百科 / 知乎 等通用网文语料永远不算权威，
 *     即使镜像里被标了 authority_checked=1，也要在读取时降级为 pendingAuthority = true；
 *  3. 域名判定必须先由 URI 提取纯净 host（剥离 userinfo 欺骗与端口），
 *     再用 host == domain || host.endsWith(".$domain") 的**点边界**比较。
 */
object AuthorityPolicy {

    /** 官方机构域名（严格点边界匹配，绝不使用裸 endsWith）。 */
    val officialDomains: List<String> = listOf(
        "gov.cn", "nhc.gov.cn", "nmpa.gov.cn", "court.gov.cn", "npc.gov.cn", "samr.gov.cn",
        "mohrss.gov.cn", "stats.gov.cn", "pbc.gov.cn", "csrc.gov.cn", "nfra.gov.cn",
        "mem.gov.cn", "mca.gov.cn", "chinacdc.cn", "who.int", "nih.gov", "cdc.gov",
        "fda.gov", "ema.europa.eu", "europa.eu", "ilo.org", "imf.org", "bis.org"
    )

    /** 官方机构中文名（镜像里的 source 常写成机构名而非 URL）。 */
    val officialOrgs: List<String> = listOf(
        "国家卫生健康委员会", "国家卫健委", "国家药品监督管理局", "国家药监局",
        "最高人民法院", "最高人民检察院", "全国人民代表大会", "人力资源和社会保障部",
        "国家市场监督管理总局", "国家统计局", "中国人民银行", "中国证监会",
        "国家金融监督管理总局", "应急管理部", "民政部", "中国疾病预防控制中心",
        "世界卫生组织", "中华人民共和国", "国务院"
    )

    /** 通用网文 / 开放语料：一律非权威。 */
    val nonAuthoritativeCorpus: List<String> = listOf(
        "COIG-CQIA", "COIG", "CQIA", "WuDao", "THUCNews", "CLUECorpus", "wiki_zh",
        "baidubaike", "百度百科", "互动百科", "知乎", "CSDN", "简书", "博客园"
    )

    /** 高敏子标签关键词。 */
    val sensitiveTags: List<String> = listOf(
        "医疗", "临床", "诊疗", "用药", "药物", "剂量", "法律", "法规", "法条",
        "办事", "政务", "应急", "金融", "银行", "证券", "保险", "劳动", "合同", "工伤"
    )

    /** 从任意 source 提取纯净 host：剥离 userinfo（@ 欺骗）、端口，统一小写。 */
    fun hostOf(raw: String): String? {
        val s = raw.trim()
        if (s.isEmpty()) return null
        val candidate = if (s.contains("://")) s else "https://$s"
        return runCatching {
            val uri = URI(candidate)
            uri.host?.lowercase()?.trimEnd('.')
        }.getOrNull()
    }

    fun isOfficialDomain(host: String): Boolean =
        officialDomains.any { d -> host == d || host.endsWith(".$d") }

    fun isOfficialSource(source: String): Boolean {
        if (source.isBlank()) return false
        if (isNonAuthoritativeCorpus(source)) return false
        val host = hostOf(source)
        if (host != null && host.isNotBlank() && isOfficialDomain(host)) return true
        return officialOrgs.any { source.contains(it) }
    }

    fun isNonAuthoritativeCorpus(source: String): Boolean =
        source.isNotBlank() && nonAuthoritativeCorpus.any { source.contains(it, ignoreCase = true) }

    fun isSensitiveSubTag(subTags: List<String>): Boolean =
        subTags.any { tag -> sensitiveTags.any { tag.contains(it) } }

    /** 读取镜像 / 数据库行时统一降级：非官方来源的高敏条目一律清掉权威标志。 */
    fun normalizeAuthority(source: String, subTags: List<String>, authorityChecked: Boolean): Boolean {
        if (!authorityChecked) return false
        if (!isSensitiveSubTag(subTags)) return true
        return isOfficialSource(source)
    }
}
