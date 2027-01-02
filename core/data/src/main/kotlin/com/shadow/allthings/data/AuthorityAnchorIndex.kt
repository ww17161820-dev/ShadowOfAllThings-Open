package com.shadow.allthings.data

import android.content.Context

/**
 * 官方分类锚点索引（国内 + 国际/联合国体系）。
 *
 * 只读系统镜像内 authority_system / authority_anchor / authority_task / authority_map
 * 四张表的端侧查询入口。锚点数据全部来自官方公开发布或开放许可的分类标准：
 * 国内大典 2022（CN-DADIAN-2022）、GB/T 13745-2009（CN-GBT13745-2009）；
 * 国际 ISCO-08（UN-ISCO-08）、ISCED 2011（UN-ISCED-2011，幼儿园→博士 0-8 级）、
 * ISCED-F 2013（UN-ISCED-F-2013）、O*NET 31.1（US-ONET-31.1）；
 * 欧盟 ESCO 1.2（EU-ESCO-1.2）登记口径。
 *
 * 锚点只做归类与检索增强，不改变任何既有知识条目；去重以 duplicate_group 标记，
 * 不删除真实内容。没有镜像或旧版镜像缺表时全部静默返回空，绝不抛异常阻断启动。
 */
object AuthorityAnchorIndex {

    data class AuthoritySystem(
        val system: String,
        val name: String,
        val authority: String,
        val region: String,
        val version: String,
        val levels: Int,
        val coverage: String,
        val license: String,
        val sourceUrl: String
    )

    data class Anchor(
        val system: String,
        val code: String,
        val level: Int,
        val parentCode: String,
        val name: String,
        val description: String,
        val lang: String,
        val eduStage: String
    )

    @Volatile
    private var mirror: SystemMirror? = null

    @Volatile
    private var appContext: Context? = null

    /**
     * 由 ShadowApp 启动时挂载；重复调用无副作用。
     * 源码工程重写·批次A：1.28GB 只读镜像的 open 移出冷启动主线程，改由最低优先级线程完成；
     * 期间若有查询到来，[ensureMirror] 会同步兜底打开，结果绝不缺失，只是不再阻塞首帧。
     */
    fun attach(context: Context) {
        appContext = context.applicationContext ?: context
        if (mirror != null) return
        val t = Thread({
            val ctx = appContext
            if (ctx != null) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AuthorityAnchorIndex") {
                    if (mirror == null) mirror = SystemMirror.open(ctx)
                }
            }
        }, "authority-anchor-attach").apply {
            priority = Thread.MIN_PRIORITY
            isDaemon = true
        }
        t.start()
    }

    private fun ensureMirror(): SystemMirror? {
        mirror?.let { return it }
        val ctx = appContext ?: return null
        return synchronized(this) {
            mirror ?: com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AuthorityAnchorIndex") {
                SystemMirror.open(ctx)
            }.getOrNull()?.also { mirror = it }
        }
    }

    private fun rows(sql: String, args: Array<String?> = emptyArray()): List<RoRow> =
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("AuthorityAnchorIndex") {
            ensureMirror()?.rawRows(sql, args) ?: emptyList()
        }.getOrDefault(emptyList())

    /** 全部官方体系元数据，国内在前、国际在后。 */
    fun systems(): List<AuthoritySystem> = rows(
        "SELECT system,name,authority,region,version,levels,coverage,license,source_url " +
            "FROM authority_system ORDER BY region DESC, system"
    ).map {
        AuthoritySystem(
            it.str("system"), it.str("name"), it.str("authority"), it.str("region"),
            it.str("version"), it.int("levels"), it.str("coverage"), it.str("license"),
            it.str("source_url")
        )
    }

    fun anchorCount(): Int = rows("SELECT COUNT(*) AS c FROM authority_anchor").firstOrNull()?.int("c") ?: 0

    fun taskCount(): Int = rows("SELECT COUNT(*) AS c FROM authority_task").firstOrNull()?.int("c") ?: 0

    fun mapCount(): Int = rows("SELECT COUNT(*) AS c FROM authority_map").firstOrNull()?.int("c") ?: 0

    fun duplicateCount(): Int = rows("SELECT COUNT(*) AS c FROM duplicate_group").firstOrNull()?.int("c") ?: 0

    /** 某体系的全部锚点（按编码排序），limit<=0 表示不限。 */
    fun anchors(system: String, limit: Int = 200): List<Anchor> {
        val sql = "SELECT system,code,level,parent_code,name,description,lang,edu_stage " +
            "FROM authority_anchor WHERE system=? ORDER BY code" +
            if (limit > 0) " LIMIT $limit" else ""
        return rows(sql, arrayOf(system)).map { it.toAnchor() }
    }

    /** 按名称或编码检索锚点，跨体系返回。 */
    fun search(query: String, limit: Int = 40): List<Anchor> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        return rows(
            "SELECT system,code,level,parent_code,name,description,lang,edu_stage " +
                "FROM authority_anchor WHERE name LIKE ? OR code LIKE ? ORDER BY system, code LIMIT $limit",
            arrayOf("%$q%", "%$q%")
        ).map { it.toAnchor() }
    }

    /** ISCED 2011 教育等级 0-8：早期儿童教育（幼儿园）→ 博士。 */
    fun eduStages(): List<Anchor> = anchors("UN-ISCED-2011", 0)

    /** 本地某张主表某行命中的全部官方编码。 */
    fun codesFor(table: String, id: Long): List<Pair<String, String>> = rows(
        "SELECT system,code FROM authority_map WHERE local_table=? AND local_id=? ORDER BY system",
        arrayOf(table, id.toString())
    ).map { it.str("system") to it.str("code") }

    /** 某官方编码关联到本地知识/技能/职业卡的数量。 */
    fun localCount(system: String, code: String): Int = rows(
        "SELECT COUNT(*) AS c FROM authority_map WHERE system=? AND code=?",
        arrayOf(system, code)
    ).firstOrNull()?.int("c") ?: 0

    /** O*NET 官方任务语句（技能/任务的国际锚点）。 */
    fun tasks(occupationCode: String, limit: Int = 40): List<String> = rows(
        "SELECT task FROM authority_task WHERE system='US-ONET-31.1' AND occupation_code=? LIMIT $limit",
        arrayOf(occupationCode)
    ).map { it.str("task") }

    private fun RoRow.toAnchor() = Anchor(
        str("system"), str("code"), int("level"), str("parent_code"),
        str("name"), str("description"), str("lang"), str("edu_stage")
    )
}
