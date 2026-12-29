package com.shadow.allthings.knowledge

import com.shadow.allthings.data.KnowledgeLibrary
import com.shadow.allthings.data.KnowledgeStage
import com.shadow.allthings.data.OecdTaxonomy

/**
 * 知识自动蒸馏闭环（纯逻辑，无 Android 依赖，便于单测）。
 *
 * 全链路：
 *  依据七大知识库规划任务 → 蛛网采集（只发公开主题）→ 信息蒸馏与去重
 *  → 无头仿真预检 → ShadowLab 真机复核 → 标记【可信知识】入库
 *
 * 三条铁律：
 *  1. 采集只发送公开主题，绝不携带本地路径、源码与沙盘数据；
 *  2. 医疗 / 法律类必须权威源复核，未通过不得标可信；
 *  3. 任何失败、降级、NOT_VERIFIED 都如实留痕，绝不伪装成功。
 */
data class DistillPlan(
    val library: KnowledgeLibrary,
    val stage: KnowledgeStage,
    val subTags: List<String>,
    val topics: List<String>
)

data class CollectedPage(
    val topic: String,
    val url: String,
    val title: String,
    val text: String,
    /** 采集通道（如 wikipedia-rest / 本地语料）。 */
    val channel: String = "public-web",
    /** 复核用地址（可与展示地址不同，例如摘要 API）。 */
    val verifyUrl: String = ""
)

data class DistillDraft(
    val library: KnowledgeLibrary,
    val stage: KnowledgeStage,
    val subTags: List<String>,
    val title: String,
    val content: String,
    val source: String,
    val topic: String
)

data class LabVerdict(val ok: Boolean, val detail: String) {
    companion object {
        fun verified(detail: String) = LabVerdict(true, detail)
        fun notVerified(detail: String) = LabVerdict(false, detail)
    }
}

/** 蛛网采集器：只负责按公开主题取回页面，不接触本地数据。 */
interface TopicCollector {
    fun collect(topic: String): CollectedPage?
}

/** ShadowLab 真机复核：二次取回 + 指纹比对 + 权威源判定。 */
interface LabVerifier {
    fun verify(page: CollectedPage): LabVerdict
}

/** 入库与审计出口（生产实现走加密库 + audit 表，单测用内存实现）。 */
interface DistillSink {
    fun exists(library: KnowledgeLibrary, title: String): Boolean
    fun store(draft: DistillDraft, verified: Boolean)
    fun audit(action: String, detail: String)
}

data class DistillReport(
    val planned: Int,
    val collected: Int,
    val deduped: Int,
    val prechecked: Int,
    val verified: Int,
    val stored: Int,
    val rejected: List<String>,
    val lines: List<String>
) {
    val summary: String
        get() = "规划 $planned · 采集 $collected · 去重 $deduped · 预检 $prechecked · " +
            "复核通过 $verified · 入库 $stored"
}

/** 采集闸门：只允许公开主题出网。 */
object PublicTopicGuard {

    private val localPath = Regex(
        """(?i)([A-Za-z]:\\|/etc/|/home/|/root/|/data/|/sdcard/|/storage/|/system/|/var/|/proc/|~/|file://|content://)"""
    )
    private val packageName = Regex("""\b(com|org|cn|io|net)\.[A-Za-z0-9_]+(\.[A-Za-z0-9_]+)+""")
    private val privateKey = Regex(
        """(?i)(BEGIN [A-Z ]*PRIVATE KEY|-----BEGIN|sk-[A-Za-z0-9]{10,}|ghp_[A-Za-z0-9]{10,}|AKIA[0-9A-Z]{16}|sbx_|sandbox_)"""
    )
    private val internalIp = Regex(
        """(?<![\d.])(?:10\.\d{1,3}\.\d{1,3}\.\d{1,3}|127\.\d{1,3}\.\d{1,3}\.\d{1,3}|192\.168\.\d{1,3}\.\d{1,3}|172\.(?:1[6-9]|2\d|3[01])\.\d{1,3}\.\d{1,3}|169\.254\.\d{1,3}\.\d{1,3})(?![\d.])"""
    )
    private val phoneSep = Regex("""(?<!\d)(?:\+?86[-\s]?|0086[-\s]?)?1[3-9]\d[-\s.]?\d{4}[-\s.]?\d{4}(?!\d)""")
    private val idCard = Regex(
        """(?<!\d)[1-9]\d{5}(?:19|20)\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\d|3[01])\d{3}[0-9Xx](?!\d)"""
    )
    private val sqlOrShell = Regex(
        """(?i)(\b(select|insert|update|delete|drop|alter|truncate)\b[^\n]{0,40}\b(from|into|table|set|where|database)\b|rm\s+-|sudo\s+\w|chmod\s+|chown\s+|\|\s*(ba|z)?sh|&&|\$\(|`[^`]{2,}`)"""
    )
    private val codeMarker = Regex("""(\.kt\b|\.java\b|\.py\b|\{|\}|;|def\s|class\s|fun\s|import\s)""")

    /** NFKC 归一化 + 零宽剥离 + 连续空白折叠，防全角/整形变形绕过。 */
    private fun normalize(raw: String): String =
        java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFKC)
            .replace(Regex("""[\u200B-\u200D\uFEFF]"""), "")
            .replace(Regex("""\s+"""), " ")
            .trim()

    /** 返回拒绝原因；null 表示可以安全出网。 */
    fun reason(topic: String): String? {
        val t = normalize(topic)
        return when {
            t.isEmpty() -> "主题为空"
            t.length < 2 -> "主题过短"
            t.length > 40 -> "主题过长（只发公开关键词）"
            localPath.containsMatchIn(t) -> "包含本地路径"
            privateKey.containsMatchIn(t) -> "包含私钥/令牌/沙箱标识"
            packageName.containsMatchIn(t) -> "包含应用包名"
            internalIp.containsMatchIn(t) -> "包含内网 IP"
            phoneSep.containsMatchIn(t) -> "包含手机号"
            idCard.containsMatchIn(t) -> "包含证件号"
            sqlOrShell.containsMatchIn(t) -> "包含 SQL/Shell 命令"
            com.shadow.allthings.core.Redactor.redact(t) != t -> "包含个人敏感信息"
            codeMarker.containsMatchIn(t) -> "疑似源码片段"
            else -> null
        }
    }
}

/** 无头仿真预检：不联网的确定性体检，任何不自洽的内容直接打回。 */
object HeadlessPrecheck {

    /** 2.1.1 P2-18：先归一化（全角转半角、去零宽、空白折叠、小写），再跑大小写无关变体规则。 */
    private fun normalize(raw: String): String =
        java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFKC)
            .replace(Regex("""[\u200B-\u200D\uFEFF]"""), "")
            .replace(Regex("""\s+"""), " ")
            .lowercase()

    private val DANGEROUS = listOf(
        Regex("""rm\s+(-[a-z]*[rf][a-z]*\s+){1,2}(/|~|${'$'}home|\*)""", RegexOption.IGNORE_CASE),
        Regex("""(curl|wget)[^\n|]{0,120}\|\s*(sudo\s+)?(ba|z)?sh""", RegexOption.IGNORE_CASE),
        Regex("""(curl|wget)[^\n|]{0,120}\|\s*(python3?|pwsh|powershell)""", RegexOption.IGNORE_CASE),
        Regex("""base64\s+(-d|--decode)[^\n|]{0,60}\|\s*(ba)?sh""", RegexOption.IGNORE_CASE),
        Regex("""/dev/tcp/""", RegexOption.IGNORE_CASE),
        Regex("""(pwsh|powershell)(\.exe)?[^\n]{0,40}(-enc|-encodedcommand)""", RegexOption.IGNORE_CASE),
        Regex("""dd[^\n]{0,80}(of=/dev/|if=)""", RegexOption.IGNORE_CASE),
        Regex("""(全部|所有|批量)[^\n]{0,12}(密码|密钥|cookie|token)[^\n]{0,24}(上传|发送|回传|外发)"""),
        Regex("""(上传|转发|备份)[^\n]{0,20}(网盘|百度云|阿里云盘)""")
    )

    private val LOCAL_PATH = Regex("""(?i)(/data/|/sdcard/|/storage/|file://|content://|[A-Za-z]:\\)""")

    /** 返回未通过原因；null 表示通过。 */
    fun check(draft: DistillDraft): String? {
        val content = draft.content.trim()
        val normalized = normalize(content)
        return when {
            draft.title.trim().length < 2 -> "标题无效"
            content.length < 60 -> "正文过短，疑似残页"
            !content.contains(draft.topic.take(2)) -> "正文与主题不匹配"
            LOCAL_PATH.containsMatchIn(content) -> "正文包含本地路径"
            DANGEROUS.any { it.containsMatchIn(normalized) } -> "正文包含高危操作"
            else -> null
        }
    }
}

/** 蒸馏编排器。 */
class KnowledgeDistiller(
    private val collector: TopicCollector,
    private val verifier: LabVerifier,
    private val sink: DistillSink,
    /** 单条正文最大长度。 */
    private val maxContent: Int = 900
) {

    fun run(plan: DistillPlan): DistillReport {
        val lines = ArrayList<String>()
        val rejected = ArrayList<String>()
        var collected = 0
        var deduped = 0
        var prechecked = 0
        var verified = 0
        var stored = 0

        sink.audit(
            "蒸馏规划",
            "库=${plan.library.label}(${plan.library.key}) 阶=T${plan.stage.index} " +
                "sub_tags=${plan.subTags.joinToString("/")} 主题数=${plan.topics.size}"
        )
        lines.add("规划：${plan.library.label} · ${plan.stage.label} · ${plan.topics.size} 个公开主题")

        val seenTitles = HashSet<String>()
        val seenContent = HashSet<String>()

        plan.topics.forEach { raw ->
            val topic = raw.trim()
            PublicTopicGuard.reason(topic)?.let { why ->
                rejected.add("$topic：$why")
                sink.audit("采集拒绝", "$topic → $why（未出网）")
                lines.add("✗ $topic：$why（未出网）")
                return@forEach
            }

            val page = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("KnowledgeDistiller") { collector.collect(topic) }.getOrElse {
                sink.audit("采集异常", "$topic → ${it.javaClass.simpleName}: ${it.message}")
                null
            }
            if (page == null || page.text.isBlank()) {
                rejected.add("$topic：${OecdTaxonomy.NO_RECORD}")
                sink.audit("采集失败", "$topic → ${OecdTaxonomy.NO_RECORD}（入口保留）")
                lines.add("✗ $topic：${OecdTaxonomy.NO_RECORD}")
                return@forEach
            }
            collected++
            sink.audit("蛛网采集", "$topic ← ${page.channel} ${page.url.take(120)}")

            val subTags = (plan.subTags + OecdTaxonomy.classify(topic)?.second.orEmpty())
                .filter { it.isNotBlank() }
                .distinct()
            val title = page.title.trim().ifBlank { topic }.take(100)
            val draft = DistillDraft(
                library = plan.library,
                stage = plan.stage,
                subTags = subTags,
                title = title,
                content = page.text.replace(Regex("\\s+"), " ").trim().take(maxContent),
                source = page.url,
                topic = topic
            )

            val titleKey = title.lowercase().take(48)
            val contentKey = draft.content.take(120).lowercase()
            if (!seenTitles.add(titleKey) || !seenContent.add(contentKey) ||
                sink.exists(plan.library, title)
            ) {
                deduped++
                rejected.add("$topic：重复条目（已跳过）")
                sink.audit("蒸馏去重", "$topic → 重复（$titleKey）")
                lines.add("· $topic：重复，跳过")
                return@forEach
            }

            HeadlessPrecheck.check(draft)?.let { why ->
                rejected.add("$topic：预检未通过（$why）")
                sink.audit("无头仿真预检", "$topic → 未通过：$why")
                lines.add("✗ $topic：预检未通过（$why）")
                return@forEach
            }
            prechecked++
            sink.audit("无头仿真预检", "$topic → 通过（${draft.content.length} 字）")

            val verdict = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("KnowledgeDistiller") { verifier.verify(page) }.getOrElse {
                LabVerdict.notVerified("复核异常：${it.message}")
            }
            when {
                verdict.ok -> {
                    verified++
                    sink.audit("ShadowLab 复核", "$topic → VERIFIED（${verdict.detail}）")
                    sink.store(draft, true)
                    stored++
                    lines.add("✓ $topic：已标记【可信知识】入库")
                }
                else -> {
                    // 未通过复核也保留原始报告与条目，但明确标 NOT_VERIFIED，绝不伪装成功
                    sink.audit("ShadowLab 复核", "$topic → NOT_VERIFIED（${verdict.detail}）")
                    sink.store(draft.copy(subTags = draft.subTags + "未复核"), false)
                    stored++
                    rejected.add("$topic：NOT_VERIFIED（${verdict.detail}）")
                    lines.add("! $topic：NOT_VERIFIED，已留档但未标可信")
                }
            }
        }

        sink.audit("蒸馏闭环", "完成：${lines.size} 条处理，可信 $verified，未复核 ${stored - verified}")
        return DistillReport(
            planned = plan.topics.size,
            collected = collected,
            deduped = deduped,
            prechecked = prechecked,
            verified = verified,
            stored = stored,
            rejected = rejected,
            lines = lines
        )
    }
}
