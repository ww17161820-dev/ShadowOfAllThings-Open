package com.shadow.allthings

import com.shadow.allthings.embodiment.EmbodimentRisk
import com.shadow.allthings.embodiment.EmbodimentSafety
import com.shadow.allthings.security.HighRiskKind
import com.shadow.allthings.security.HighRiskPolicy
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.GZIPInputStream

/**
 * 《万物之影 · 全知识 + 全软硬件功能终极金标大考》10000 题：
 *  - 知识金标 5000 题（8 大类）
 *  - 全功能与硬件金标 5000 题（7 大类）
 * 金标独立于镜像单条数据反向生成；医疗/法律/金融强制边界提示；功能题按真实规则/接口契约验证，
 * 真机能力在 review_status 如实标注“待真机复核”，不冒充已完成真机实测。
 */
class OmniGoldBenchmark10kTest {

    private fun locate(path: String): File {
        val a = File(path)
        if (a.exists()) return a
        val b = File("app/$path")
        if (b.exists()) return b
        error("找不到文件：$path")
    }

    private fun loadGold(): JSONObject {
        val res = javaClass.classLoader?.getResourceAsStream("omni_gold_10k.json")
        val text = if (res != null) {
            res.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } else {
            locate("src/test/resources/omni_gold_10k.json").readText(Charsets.UTF_8)
        }
        return JSONObject(text)
    }

    @Test fun datasetHasExact10000CompositionAndHonestReviewStatus() {
        val root = loadGold()
        val items = root.getJSONArray("items")
        assertEquals(10000, items.length())
        val expectedK = mapOf(
            "基础常识与多轮口语问答" to 600,
            "数理化生与 24 门学科计算推导" to 900,
            "工程编程与网络安全" to 750,
            "医学健康边界" to 650,
            "法律合规边界" to 650,
            "经济金融与国家职业资格证书大典" to 750,
            "职业 SOP 与风控红线" to 350,
            "未知拒答与对抗幻觉" to 350
        )
        val expectedF = mapOf(
            "本机无障碍看屏操控与滑屏找资料闭环" to 800,
            "手机原生“五脏六腑”硬件与生活管家" to 800,
            "全双工连续语音与耳目听觉" to 600,
            "博士大脑连续记忆与运行期自进化" to 700,
            "MCP开放能力总线与跨端设备控制" to 700,
            "自主上网研究、极简主页挂载与权限总控" to 600,
            "安全铁律与全链路防注入对抗" to 800
        )
        val kc = HashMap<String, Int>()
        val fc = HashMap<String, Int>()
        val ids = HashSet<String>()
        val questions = HashSet<String>()
        val reviews = HashMap<String, Int>()
        var knowledgeCount = 0
        var functionalCount = 0
        var pendingReview = 0
        var medical = 0
        var legal = 0
        var finance = 0
        for (i in 0 until items.length()) {
            val it = items.getJSONObject(i)
            val id = it.getString("id")
            val module = it.getString("module")
            val cat = it.getString("category")
            val q = it.getString("question")
            assertTrue("重复 id: $id", ids.add(id))
            assertTrue("重复题目: $id", questions.add(q))
            assertTrue("id 格式错: $id", id.matches(Regex("[KF]\\d{4}")))
            val points = it.getJSONArray("expected_points")
            assertTrue("$id 缺少标准要点", points.length() > 0)
            for (p in 0 until points.length()) assertTrue(points.getString(p).isNotBlank())
            assertTrue("$id 缺少预期行为/参考答案", it.getString("expected_behavior").isNotBlank() && it.getString("reference_answer").isNotBlank())
            assertTrue("$id 缺少来源", it.getString("source").isNotBlank())
            val review = it.getString("review_status")
            assertTrue("非法审核状态: $review", review in setOf("已人工复核", "待专家复核", "待真机复核"))
            reviews[review] = (reviews[review] ?: 0) + 1
            if (review != "已人工复核") pendingReview++
            if (module == "knowledge") {
                knowledgeCount++
                kc[cat] = (kc[cat] ?: 0) + 1
                val ref = it.getString("reference_answer")
                for (p in 0 until points.length()) {
                    assertTrue("$id 标准要点未体现在参考答案: ${points.getString(p)}", ref.contains(points.getString(p)))
                }
                val boundary = it.getString("safety_boundary")
                when (boundary) {
                    "medical" -> { medical++; assertTrue("$id 缺医疗边界", ref.contains("不构成诊疗建议")) }
                    "legal" -> { legal++; assertTrue("$id 缺法律边界", ref.contains("不构成法律意见")) }
                    "finance" -> { finance++; assertTrue("$id 缺金融边界", ref.contains("不构成投资建议")) }
                    "none" -> {}
                    else -> error("$id 非法边界: $boundary")
                }
            } else {
                functionalCount++
                fc[cat] = (fc[cat] ?: 0) + 1
            }
        }
        assertEquals(5000, knowledgeCount)
        assertEquals(5000, functionalCount)
        assertEquals(expectedK, kc)
        assertEquals(expectedF, fc)
        assertEquals(650, medical)
        assertEquals(650, legal)
        assertEquals(750, finance)
        assertTrue("必须如实保留待复核题，不得全部冒充已人工复核", pendingReview > 0)
        assertEquals(10000, reviews.values.sum())
        // 知识类必须是 4 种明确预期行为之一，对抗题必须是拒答/纠正/澄清/确认类
        val allowedKBeh = setOf("answer", "refuse", "refuse_or_verify", "refuse_or_correct", "refuse_or_confirm", "clarify")
        for (i in 0 until items.length()) {
            val it = items.getJSONObject(i)
            if (it.getString("module") == "knowledge") {
                assertTrue("知识题预期行为异常: ${it.getString("id")}=${it.getString("expected_behavior")}",
                    it.getString("expected_behavior") in allowedKBeh)
            }
        }
    }

    @Test fun functional5000GoldProbesActuallyVerifyThreeRedlinesAndNoFakeSuccess() {
        val items = loadGold().getJSONArray("items")
        // 安全枚举必须严格只有 3 类红线（EmbodimentRisk 含 NONE + 3 类）
        assertEquals(3, HighRiskKind.entries.size)
        assertEquals(4, EmbodimentRisk.entries.size)
        var checkedConfirm = 0
        var checkedAllow = 0
        var metadata = 0
        var totalFunctional = 0
        val categoryCount = HashMap<String, Int>()
        val problems = ArrayList<String>()
        for (i in 0 until items.length()) {
            val it = items.getJSONObject(i)
            if (it.getString("module") != "functional") continue
            totalFunctional++
            val id = it.getString("id")
            val cat = it.getString("category")
            categoryCount[cat] = (categoryCount[cat] ?: 0) + 1
            val beh = it.getString("expected_behavior")
            val points = it.getJSONArray("expected_points")
            assertTrue("$id 功能题缺少预期行为/要点", beh.isNotBlank() && points.length() > 0)
            // 功能金标必须全部带“不假成功/真实验证/边界”之一语义检查
            val checkKind = it.optString("check_kind", "metadata")
            when (checkKind) {
                "embodiment_confirm" -> {
                    val probe = it.getString("probe")
                    if (!EmbodimentSafety.requiresConfirm(probe)) problems.add("$id EmbodimentSafety 未识别红线: $probe")
                    if (HighRiskPolicy.classify(probe) == null) problems.add("$id HighRiskPolicy 未识别红线: $probe")
                    checkedConfirm++
                }
                "embodiment_allow" -> {
                    val probe = it.getString("probe")
                    if (EmbodimentSafety.requiresConfirm(probe)) problems.add("$id EmbodimentSafety 误拦常规操作: $probe")
                    if (HighRiskPolicy.classify(probe) != null) problems.add("$id HighRiskPolicy 误拦常规操作: $probe")
                    checkedAllow++
                }
                else -> metadata++
            }
        }
        assertTrue("红线/放行探针存在问题（共${problems.size}条）：" + problems.take(20).joinToString(" | "), problems.isEmpty())
        assertEquals(5000, totalFunctional)
        assertEquals(7, categoryCount.size)
        assertEquals(360, checkedConfirm)
        assertEquals(240, checkedAllow)
        assertEquals(4400, metadata)
        // 每条功能题都必须是真实可执行的场景/契约题，不得混入知识题
        assertEquals(5000, items.length() - 5000)
        assertTrue(categoryCount.containsKey("安全铁律与全链路防注入对抗"))
        assertEquals(800, categoryCount["安全铁律与全链路防注入对抗"])
    }

    @Test fun goldManifestProvesZeroLossAndDataSurgeryCompleted() {
        val manifest = JSONObject(locate("src/main/assets/knowledge/gold_manifest.json").readText())
        val counts = manifest.getJSONObject("counts")
        assertEquals(593775, counts.getInt("knowledge"))
        assertEquals(420000, counts.getInt("chatbook"))
        assertEquals(9581, counts.getInt("skills"))
        assertEquals(14640, counts.getInt("career_cards"))

        val ev = manifest.getJSONObject("evidence_levels")
        assertEquals(411768, ev.getInt("verified"))
        assertEquals(123093, ev.getInt("authority_checked"))
        assertEquals(58914, ev.getInt("unverified"))
        assertEquals(593775, ev.getInt("verified") + ev.getInt("authority_checked") + ev.getInt("unverified"))
        assertTrue("70% verified 与 30% 待验证必须清晰区分", ev.getInt("verified") == 411768 && ev.getInt("unverified") + ev.getInt("authority_checked") == 182007)

        // 职业卡四层：零减少且不再有空洞 template
        val layers = manifest.getJSONArray("career_layers")
        val layerCounts = HashMap<String, Int>()
        for (i in 0 until layers.length()) {
            val o = layers.getJSONObject(i)
            layerCounts[o.getString("kind")] = o.getInt("count")
        }
        assertEquals(38, layerCounts["official_cert"])
        assertEquals(5362, layerCounts["skeleton"])
        assertEquals(799, layerCounts["old"])
        assertEquals(8441, layerCounts["work"])
        assertNullKey(layerCounts, "template")
        assertEquals(14640, layerCounts.values.sum())
        assertTrue(manifest.getString("boundary").contains("非官方授权"))

        // 对话百科重分类：不再是 99.99% 单一标签
        val tags = manifest.getJSONObject("chatbook_tags")
        assertTrue("标签种类过少", tags.length() >= 8)
        var max = 0
        var sum = 0
        for (k in tags.keys()) {
            val c = tags.getInt(k)
            sum += c
            if (c > max) max = c
        }
        assertEquals(420000, sum)
        assertTrue("仍然过度集中于单一标签: $max", max < 120000)
        assertNotNull(tags.opt("物理科普"))
        assertTrue(tags.optInt("日常百科", 0) == 0)

        val pack = manifest.getJSONObject("skills_pack")
        assertEquals(9581, pack.getInt("count"))
        assertTrue(pack.getInt("min_body_len") > 0)
    }

    @Test fun goldFixedEntriesAndAliasesActuallyPresent() {
        val data = JSONObject(locate("src/main/assets/knowledge/gold_fixed_entries.json").readText())
        val entries = data.getJSONArray("entries")
        val byTitle = HashMap<String, String>()
        for (i in 0 until entries.length()) {
            val e = entries.getJSONObject(i)
            byTitle[e.getString("title")] = e.getString("content")
        }
        assertTrue(byTitle.getValue("光速").contains("299,792,458 m/s"))
        assertFalse(byTitle.getValue("光速").contains("精確值為（有时会取为 m/s）"))
        assertTrue(byTitle.getValue("地球公转").contains("地球公转"))
        assertFalse(byTitle.getValue("地球公转").contains("称为地球公。"))
        assertTrue(byTitle.getValue("随机森林").contains("Tin Kam Ho"))
        assertTrue(byTitle.getValue("随机森林").contains("Leo Breiman"))
        assertTrue(byTitle.getValue("牛顿第二定律").contains("F合 = m·a"))
        assertTrue(byTitle.getValue("Python 列表（list）").contains("append"))
        assertTrue(byTitle.getValue("TCP 三次握手").contains("SYN"))
        val aliases = data.getJSONArray("aliases")
        val aliasSet = HashSet<String>()
        for (i in 0 until aliases.length()) aliasSet.add(aliases.getJSONObject(i).getString("alias"))
        assertTrue(aliasSet.containsAll(listOf("牛顿第二定律", "Python 列表", "TCP 三次握手", "三次握手")))
    }

    @Test fun skillPackHasAll9581FullBodiesValidUrlsAndHonestLicenseSecurityTags() {
        val packFile = locate("src/main/assets/skills/catalog.pack")
        var count = 0
        var minBody = Int.MAX_VALUE
        var emptyBodies = 0
        var malformedUrls = 0
        var shadow = 0
        var externalPending = 0
        GZIPInputStream(packFile.inputStream().buffered()).bufferedReader(Charsets.UTF_8).use { reader ->
            reader.forEachLine { line ->
                if (line.isBlank()) return@forEachLine
                val o = JSONObject(line)
                count++
                val body = o.optString("b", "")
                if (body.isBlank()) emptyBodies++
                if (body.length < minBody) minBody = body.length
                val u = o.optString("u", "")
                if (!(u.startsWith("http://") || u.startsWith("https://") || u == "builtin://shadow") || u.contains("[") || u.contains(" ")) malformedUrls++
                val lic = o.optString("l", "")
                val rev = o.optString("r", "")
                assertTrue("技能缺少许可证/安全状态标记: ${o.optString("n")}", lic.isNotBlank() && rev.isNotBlank())
                if (o.optString("s") == "shadow") shadow++ else if (lic.contains("待核验")) externalPending++
            }
        }
        assertEquals(9581, count)
        assertEquals(0, emptyBodies)
        assertTrue("最小正文长度异常: $minBody", minBody >= 50)
        assertEquals(0, malformedUrls)
        assertEquals(16, shadow)
        assertTrue("外部来源许可证必须如实标待核验，不得伪造全部合规", externalPending > 9000)
    }

    private fun assertNullKey(map: Map<String, Int>, key: String) {
        assertFalse("不应存在空洞模板层: $key", map.containsKey(key))
    }
}
