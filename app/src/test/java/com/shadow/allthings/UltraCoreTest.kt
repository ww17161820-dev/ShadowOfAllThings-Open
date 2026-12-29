package com.shadow.allthings

import com.shadow.allthings.care.BrainNotification
import com.shadow.allthings.care.NotificationBrain
import com.shadow.allthings.care.NotificationCategory
import com.shadow.allthings.core.CapabilityGroup
import com.shadow.allthings.core.CapabilityRegistry
import com.shadow.allthings.core.CausalGraph
import com.shadow.allthings.core.FourStageQuest
import com.shadow.allthings.core.StoragePolicy
import com.shadow.allthings.core.StoreDecision
import com.shadow.allthings.core.StoreKind
import com.shadow.allthings.data.ActionStep
import com.shadow.allthings.data.ActionType
import com.shadow.allthings.data.KnowledgeLibrary
import com.shadow.allthings.memory.CrossAppMemoryGraph
import com.shadow.allthings.security.HighRiskKind
import com.shadow.allthings.security.HighRiskPolicy
import com.shadow.allthings.skill.CrossDeviceSkillAdapter
import com.shadow.allthings.skill.SkillTournament
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UltraCoreTest {

    // ---------------- CapabilityRegistry 35 张 ----------------
    @Test fun `能力卡总数精确为35张`() { assertEquals(35, CapabilityRegistry.all.size) }
    @Test fun `核心器官13张黑科技22张`() {
        assertEquals(13, CapabilityRegistry.coreCount)
        assertEquals(22, CapabilityRegistry.blackTechCount)
        assertEquals(13, CapabilityRegistry.all.count { it.group == CapabilityGroup.CORE })
    }
    @Test fun `能力卡编号连续1到35且id唯一`() {
        assertEquals((1..35).toList(), CapabilityRegistry.all.map { it.index }.sorted())
        assertEquals(35, CapabilityRegistry.all.map { it.id }.toSet().size)
    }
    @Test fun `能力卡都可按id检索且带测试提示`() {
        CapabilityRegistry.all.forEach { card ->
            assertEquals(card, CapabilityRegistry.find(card.id))
            assertTrue(card.title.isNotBlank())
            assertTrue(card.testHint.isNotBlank())
        }
        assertNull(CapabilityRegistry.find("not_exist"))
    }
    @Test fun `能力卡默认全部开启`() {
        val states = CapabilityRegistry.defaultStates()
        assertEquals(35, states.size)
        assertTrue(states.values.all { it })
        assertEquals(35, CapabilityRegistry.enabledCount { states[it.id] == true })
    }
    @Test fun `能力卡包含新增黑科技关键能力`() {
        val titles = CapabilityRegistry.all.map { it.title }
        listOf("无字图标几何指纹库", "跨帧光流运动追踪", "ROI 局部视觉盯梢", "仿真人贝塞尔手势",
            "蓝牙 HID 物理外设", "因果图谱沙盘推演", "跨应用记忆图谱", "通知栏大脑托管",
            "战绩优胜劣汰", "全能跨设备互联", "传感器暗语").forEach {
            assertTrue("缺少能力卡: $it", titles.any { t -> t.contains(it) })
        }
    }

    // ---------------- StoragePolicy 入库边界 ----------------
    @Test fun `编程知识可归入编程架构库`() {
        val text = "Python 算法与数据结构：哈希表解决冲突的代码实现与复杂度分析"
        assertEquals(KnowledgeLibrary.PROGRAMMING, StoragePolicy.classifyKnowledge(text))
    }
    @Test fun `医疗法律知识归入生活法规库`() {
        assertTrue(StoragePolicy.classifyKnowledge("高血压症状与用药治疗，医保报销流程") == KnowledgeLibrary.REALITY)
        assertTrue(StoragePolicy.classifyKnowledge("劳动合同纠纷起诉流程与劳动法赔偿标准") == KnowledgeLibrary.REALITY)
    }
    @Test fun `安全与排障知识归入对应库`() {
        assertEquals(KnowledgeLibrary.SECURITY, StoragePolicy.classifyKnowledge("网络安全漏洞渗透测试与加密认证"))
        assertEquals(KnowledgeLibrary.TROUBLESHOOTING, StoragePolicy.classifyKnowledge("手机应用闪退崩溃排查与数据恢复"))
    }
    @Test fun `新闻天气视频用完即焚`() {
        assertTrue(StoragePolicy.isEphemeral("今天天气怎么样，天气预报说下午有雨"))
        assertTrue(StoragePolicy.isEphemeral("实时新闻热搜榜"))
        assertEquals(StoreKind.NONE, StoragePolicy.classify("今天天气怎么样", false, false))
        assertEquals(StoreDecision.BURN, StoragePolicy.decide(StoreKind.KNOWLEDGE, "今天天气怎么样，适合出门吗"))
    }
    @Test fun `游戏过程闲聊不入库但游戏攻略原理入库`() {
        assertFalse(StoragePolicy.shouldPersist("这把游戏刚才那局输得很惨，游戏过程好无聊"))
        assertTrue(StoragePolicy.shouldPersist("王者荣耀阵容搭配与出装攻略：对局节奏与资源规划"))
    }
    @Test fun `技能卡与职业卡SOP动作链允许入库`() {
        assertEquals(StoreKind.SKILL, StoragePolicy.classify("# 文件整理 技能\nSKILL.md 说明文档", false, false))
        assertEquals(StoreKind.CAREER, StoragePolicy.classify("月度复盘工作流", hasSop = true))
        assertEquals(StoreKind.CAREER, StoragePolicy.classify("自动签到任务", hasActionChain = true))
        assertTrue(StoragePolicy.shouldPersist("客户投诉处理 SOP：五步闭环与验收标准", hasSop = true))
    }
    @Test fun `过短内容不入库`() {
        assertEquals(StoreDecision.BURN, StoragePolicy.decide(StoreKind.KNOWLEDGE, "短"))
        assertFalse(StoragePolicy.shouldPersist("短"))
    }
    @Test fun `未知闲聊不入库`() {
        assertEquals(StoreKind.NONE, StoragePolicy.classify("今天心情不错，随便聊聊"))
        assertFalse(StoragePolicy.shouldPersist("今天心情不错，随便聊聊"))
    }
    @Test fun `libraryFor只返回允许持久化的七库`() {
        assertEquals(KnowledgeLibrary.PROGRAMMING,
            StoragePolicy.libraryFor("数据库事务隔离与索引优化，Java 并发编程实践"))
        assertNull(StoragePolicy.libraryFor("实时新闻热搜榜：今天天气不错"))
        assertNull(StoragePolicy.libraryFor("随便聊聊今天吃什么"))
    }
    @Test fun `工作经验SOP识别为工作库`() {
        val text = "项目周报撰写 SOP：交付物、复盘、台账与验收风险模板"
        assertTrue(StoragePolicy.shouldPersist(text, hasSop = true))
        assertEquals(KnowledgeLibrary.WORK, StoragePolicy.classifyKnowledge(text))
    }
    @Test fun `科学人文原理归入科学人文库`() {
        assertEquals(KnowledgeLibrary.ENCYCLOPEDIA, StoragePolicy.classifyKnowledge("量子力学原理与物理定律的历史发展"))
    }
    @Test fun `游戏策略信号识别`() {
        assertEquals(KnowledgeLibrary.GAME, StoragePolicy.classifyKnowledge("副本关卡攻略：BOSS 阵容与出装连招"))
    }
    @Test fun `空文本不持久化`() {
        assertFalse(StoragePolicy.shouldPersist(""))
        assertEquals(StoreDecision.BURN, StoragePolicy.decide(StoreKind.SKILL, " "))
    }

    // ---------------- HighRiskPolicy 仅 3 类高危确认 ----------------
    @Test fun `三类高危动作被准确识别`() {
        assertEquals(HighRiskKind.FUNDS_TRANSFER, HighRiskPolicy.classify("帮我给张三转账 500 元"))
        assertEquals(HighRiskKind.CLEAR_DATABASE, HighRiskPolicy.classify("清空数据库"))
        assertEquals(HighRiskKind.UNSIGNED_LOWLEVEL, HighRiskPolicy.classify("未签名强行接入底层通道"))
    }
    @Test fun `其余操作一路绿灯`() {
        assertTrue(HighRiskPolicy.isGreenLight("打开微信回复消息"))
        assertTrue(HighRiskPolicy.isGreenLight("下载并安装普通应用"))
        assertTrue(HighRiskPolicy.isGreenLight("读取屏幕并点击下一步"))
        assertFalse(HighRiskPolicy.requiresConfirm("截屏"))
    }
    @Test fun `高危动作必须确认`() {
        assertTrue(HighRiskPolicy.requiresConfirm("扫码付款"))
        assertTrue(HighRiskPolicy.requiresConfirm("删除全部数据"))
        assertTrue(HighRiskPolicy.requiresConfirm("签名校验失败"))
    }
    @Test fun `显式高危标志也触发确认`() {
        assertTrue(HighRiskPolicy.requiresConfirm("普通文本", isFunds = true))
        assertTrue(HighRiskPolicy.requiresConfirm("普通文本", isClearDb = true))
        assertTrue(HighRiskPolicy.requiresConfirm("普通文本", isUnsignedLowLevel = true))
    }
    @Test fun `清空数据库优先于其他词`() {
        assertEquals(HighRiskKind.CLEAR_DATABASE, HighRiskPolicy.classify("先清空数据库再转账"))
    }

    // ---------------- FourStageQuest 四阶求知 ----------------
    @Test fun `四阶求知直连URL包含Google维基GitHub`() {
        val urls = FourStageQuest.directSearchUrls("量子计算原理")
        val names = urls.map { it.first }
        assertTrue(names.contains("Google"))
        assertTrue(names.contains("Wikipedia"))
        assertTrue(names.contains("GitHub"))
        assertTrue(urls.all { it.second.startsWith("http") })
    }
    @Test fun `四阶求知AI摘要提示包含问题与摘要`() {
        val prompt = FourStageQuest.buildAiSummaryPrompt("为什么天空是蓝色的", "瑞利散射使短波蓝光散射更强")
        assertTrue(prompt.contains("为什么天空是蓝色的"))
        assertTrue(prompt.contains("瑞利散射"))
        assertTrue(prompt.contains("不得编造"))
    }
    @Test fun `四阶求知浏览器追问提示生成`() {
        val follow = FourStageQuest.buildBrowserFollowup("黑洞是什么", "黑洞是时空曲率极大的天体")
        assertTrue(follow.contains("黑洞是什么"))
        assertTrue(follow.contains("2 个来源"))
    }
    @Test fun `四阶求知已彻底下线全部外部云端AI通道`() {
        val src = listOf(
            java.io.File("src/main/java/com/shadow/allthings/core/FourStageQuest.kt"),
            java.io.File("app/src/main/java/com/shadow/allthings/core/FourStageQuest.kt")
        ).first { it.isFile }.readText()
        assertFalse(src.contains("cloudProviders"))
        assertFalse(src.contains("CloudAiWebRunner"))
        assertFalse(src.contains("chatgpt.com"))
        assertFalse(src.contains("deepseek.com"))
        assertTrue(src.contains("STAGE_VERIFY"))
        val plan = FourStageQuest().planOnly("测试")
        assertTrue(plan.first { it.stage == 4 }.title.contains("本地交叉核验"))
    }
    @Test fun `四阶求知计划四阶完整`() {
        val plan = FourStageQuest().planOnly("如何学习编译原理")
        assertEquals(4, plan.size)
        assertEquals(listOf(1, 2, 3, 4), plan.map { it.stage })
    }
    @Test fun `四阶求知HTML去标签提纯`() {
        val text = FourStageQuest.htmlToText("<html><script>x=1</script><body><h1>标题</h1><p>正文&nbsp;内容</p></body></html>")
        assertTrue(text.contains("标题"))
        assertTrue(text.contains("正文 内容"))
        assertFalse(text.contains("x=1"))
    }
    @Test fun `四阶求知联网成功时返回可核验答案`() = runBlocking {
        val quest = FourStageQuest { url ->
            when {
                url.contains("action=query") -> """{"query":{"search":[{"title":"量子计算","snippet":"量子计算利用量子比特"}]}}"""
                url.contains("/page/summary/") -> """{"extract":"量子计算是一种利用量子力学原理进行计算的技术。"}"""
                else -> null
            }
        }
        val res = quest.run("量子计算")
        assertTrue(res.ok)
        assertEquals(4, res.stages.size)
        assertTrue(res.finalAnswer.contains("量子力学原理"))
        assertTrue(res.stages.first().status == "ok")
    }
    @Test fun `四阶求知断网时不编造`() = runBlocking {
        val quest = FourStageQuest { null }
        val res = quest.run("一个当前网络完全无法查询的问题")
        assertFalse(res.ok)
        assertEquals(4, res.stages.size)
        assertTrue(res.finalAnswer.contains("不编造"))
    }

    // ---------------- CausalGraph 因果沙盘 ----------------
    @Test fun `因果图拒绝成环`() {
        val g = CausalGraph()
        g.addNode("A", 1.0); g.addNode("B", 0.0)
        assertTrue(g.addEdge("A", "B", 1.0))
        assertFalse(g.addEdge("B", "A", 1.0))
        assertFalse(g.addEdge("A", "A", 1.0))
    }
    @Test fun `因果图干预模拟传播`() {
        val g = CausalGraph()
        g.addNode("努力", 1.0); g.addNode("成绩", 0.0)
        g.addEdge("努力", "成绩", 2.0)
        val sim = g.simulate(mapOf("努力" to 4.0), rounds = 1)
        assertEquals(8.0, sim["成绩"]!!, 0.001)
    }
    @Test fun `因果图干预节点保持锁定`() {
        val g = CausalGraph()
        g.addNode("A", 1.0); g.addNode("B", 0.0); g.addEdge("A", "B", 3.0)
        val sim = g.simulate(mapOf("A" to 5.0, "B" to 99.0), rounds = 3)
        assertEquals(5.0, sim["A"]!!, 0.001)
        assertEquals(99.0, sim["B"]!!, 0.001)
    }
    @Test fun `因果图反事实返回变化量`() {
        val g = CausalGraph()
        g.addNode("A", 1.0); g.addNode("B", 0.0); g.addEdge("A", "B", 2.0)
        val cf = g.counterfactual(mapOf("B" to 2.0), mapOf("A" to 3.0))
        assertEquals(4.0, cf["B"]!!, 0.001)
    }
    @Test fun `因果图后代与解释`() {
        val g = CausalGraph()
        g.addNode("A"); g.addNode("B"); g.addNode("C")
        g.addEdge("A", "B"); g.addEdge("B", "C")
        assertEquals(setOf("B", "C"), g.descendants("A"))
        assertTrue(g.explain("C").contains("B"))
        assertEquals(setOf("A", "B", "C"), g.nodes())
    }
    @Test fun `因果图根节点解释`() {
        val g = CausalGraph()
        g.addNode("根因", 2.0)
        assertTrue(g.explain("根因").contains("根因节点"))
        assertTrue(g.edges().isEmpty())
    }

    // ---------------- CrossAppMemoryGraph ----------------
    @Test fun `跨应用图谱按App检索`() {
        val g = CrossAppMemoryGraph()
        g.addNode("1", "微信", "联系人", "张三")
        g.addNode("2", "日历", "会议", "评审")
        assertEquals(1, g.nodesOfApp("微信").size)
        assertEquals("张三", g.search("张三").first().label)
    }
    @Test fun `跨应用图谱连边与关联查询`() {
        val g = CrossAppMemoryGraph()
        g.addNode("1", "微信", "联系人", "张三")
        g.addNode("2", "日历", "会议", "评审")
        assertTrue(g.link("1", "2", "参加"))
        assertFalse(g.link("1", "不存在", "x"))
        assertTrue(g.related("1").isNotEmpty())
        assertEquals(1, g.edgeCount())
    }
    @Test fun `跨应用图谱路径查找`() {
        val g = CrossAppMemoryGraph()
        g.addNode("a", "A", "k", "a"); g.addNode("b", "B", "k", "b"); g.addNode("c", "C", "k", "c")
        g.link("a", "b", "r"); g.link("b", "c", "r")
        assertEquals(listOf("a", "b", "c"), g.path("a", "c"))
        assertTrue(g.path("c", "a").isEmpty())
    }
    @Test fun `跨应用图谱小写搜索`() {
        val g = CrossAppMemoryGraph()
        g.addNode("w", "WeChat", "Contact", "Alice")
        assertTrue(g.search("alice").isNotEmpty())
        assertTrue(g.search("contact").isNotEmpty())
        assertTrue(g.search("").isEmpty())
    }
    @Test fun `跨应用图谱重复边去重`() {
        val g = CrossAppMemoryGraph()
        g.addNode("a", "A", "k", "a"); g.addNode("b", "B", "k", "b")
        g.link("a", "b", "r"); g.link("a", "b", "r")
        assertEquals(1, g.edgeCount())
    }

    // ---------------- NotificationBrain ----------------
    @Test fun `通知大脑识别验证码`() {
        val b = NotificationBrain()
        val n = BrainNotification("pkg", "短信", "您的验证码是 482913，5 分钟内有效")
        assertEquals(NotificationCategory.OTP, b.classify(n))
        assertTrue(b.suggestAction(n).contains("验证码"))
    }
    @Test fun `通知大脑识别资金与待办`() {
        val b = NotificationBrain()
        assertEquals(NotificationCategory.FUNDS,
            b.classify(BrainNotification("bank", "账务", "您的账户到账 100 元")))
        assertEquals(NotificationCategory.TODO,
            b.classify(BrainNotification("cal", "日程", "会议提醒：下午三点评审")))
    }
    @Test fun `通知大脑识别营销与系统`() {
        val b = NotificationBrain()
        assertEquals(NotificationCategory.MARKETING,
            b.classify(BrainNotification("shop", "促销", "限时秒杀 5 折优惠券")))
        assertEquals(NotificationCategory.SYSTEM,
            b.classify(BrainNotification("sys", "系统更新", "系统升级包已下载")))
    }
    @Test fun `通知大脑摘要聚合`() {
        val b = NotificationBrain()
        val sum = b.summarize(listOf(
            BrainNotification("a", "短信", "验证码 123456"),
            BrainNotification("b", "银行", "消费扣款 50 元"),
            BrainNotification("c", "店铺", "限时优惠")
        ))
        assertTrue(sum.contains("验证码 1 条"))
        assertTrue(sum.contains("资金变动 1 条"))
        assertTrue(sum.contains("营销推送 1 条"))
        assertEquals("暂无通知", b.summarize(emptyList()))
    }
    @Test fun `通知大脑资金类动作触发高危确认提示`() {
        val b = NotificationBrain()
        assertTrue(b.suggestAction(BrainNotification("bank", "转账", "请确认转账 1000 元")).contains("高危确认"))
        assertEquals("a b", b.htmlToText("<p>a</p><b>b</b>"))
    }

    // ---------------- SkillTournament ----------------
    @Test fun `胜率排序优先高胜率技能`() {
        val t = SkillTournament()
        repeat(5) { t.record(1, "稳定", true, 1000) }
        repeat(5) { t.record(2, "不稳", false, 1000) }
        assertEquals(1L, t.rank().first().id)
        assertEquals("稳定", t.rank().first().name)
    }
    @Test fun `弱技能被识别淘汰`() {
        val t = SkillTournament()
        repeat(4) { t.record(1, "差", false, 500) }
        repeat(4) { t.record(2, "好", true, 500) }
        assertTrue(t.pruneIds().contains(1L))
        assertFalse(t.pruneIds().contains(2L))
    }
    @Test fun `Wilson下界抑制小样本偶然成功`() {
        val t = SkillTournament()
        val one = t.wilsonLowerBound(1, 0)
        val hundred = t.wilsonLowerBound(90, 10)
        assertTrue(hundred > one)
        assertEquals(0.0, t.wilsonLowerBound(0, 0), 0.0001)
    }
    @Test fun `样本不足不淘汰`() {
        val t = SkillTournament()
        t.record(1, "新技能", false, 100)
        assertTrue(t.weak(minUses = 3).isEmpty())
        assertEquals(1, t.all().size)
    }
    @Test fun `平均耗时与记录累加`() {
        val t = SkillTournament()
        t.record(1, "a", true, 1000)
        t.record(1, "a", false, 3000)
        val s = t.get(1)!!
        assertEquals(2, s.uses)
        assertEquals(0.5, s.winRate, 0.0001)
        assertEquals(2000L, s.avgMs)
        assertEquals(1, t.all().size)
    }

    // ---------------- CrossDeviceSkillAdapter ----------------
    @Test fun `跨端动作映射覆盖核心类型`() {
        val actions = CrossDeviceSkillAdapter.adapt(listOf(
            ActionStep(ActionType.OPEN_APP, target = "微信"),
            ActionStep(ActionType.INPUT_TEXT, value = "你好"),
            ActionStep(ActionType.SCRIPT, value = "print(1)"),
            ActionStep(ActionType.NOTIFY, target = "影子意识")
        ))
        assertEquals(listOf("LAUNCH", "TYPE_TEXT", "SHELL_PYTHON", "NOTIFY"), actions.map { it.kind })
    }
    @Test fun `跨端点击与滑动映射正确`() {
        val actions = CrossDeviceSkillAdapter.adapt(listOf(
            ActionStep(ActionType.TAP_POINT, x = 10, y = 20),
            ActionStep(ActionType.TAP_TEXT, target = "确定"),
            ActionStep(ActionType.SWIPE, x = 1, y = 2, durationMs = 300)
        ))
        assertEquals("CLICK", actions[0].kind)
        assertEquals("10,20", actions[0].target)
        assertEquals("CLICK_TEXT", actions[1].kind)
        assertEquals("DRAG", actions[2].kind)
    }
    @Test fun `跨端动作导出JSON行`() {
        val actions = CrossDeviceSkillAdapter.adapt(listOf(ActionStep(ActionType.OPEN_URL, value = "https://example.com")))
        val json = CrossDeviceSkillAdapter.toJsonLines(actions)
        assertTrue(json.contains("\"kind\":\"OPEN_URL\""))
        assertTrue(json.contains("example.com"))
    }
}
