package com.shadow.allthings.living

import com.shadow.allthings.voice.AgileTacticalBrain
import com.shadow.allthings.voice.RealtimeHumanDialogEngine

enum class BodyPose(val label: String) {
    BREATHING("呼吸待命"),
    THINKING("思考"),
    EXECUTING("执行"),
    SPEAKING("说话"),
    ALERT("警觉")
}

data class BodyReading(
    val source: String,
    val kind: String,
    val value: String,
    val at: Long,
    val confidence: Float = 1f,
    val staleAfterMs: Long = 60_000L
) {
    fun isStale(now: Long): Boolean = now - at > staleAfterMs
}

data class WorldBodyState(
    val at: Long,
    val heartbeat: Boolean,
    val pose: BodyPose,
    val readings: List<BodyReading>,
    val stale: List<BodyReading>,
    val summary: String
)

/**
 * 世界数字躯干总线：统一融合本机传感器/时间/温控/电量与外部硬件状态，
 * 每个读数都带来源、时间戳、置信度与新鲜度；过时数据明确标为 stale，不冒充实时。
 */
class WorldBodyBus(
    private val soul: LivingSoul,
    val defaultStaleMs: Long = 60_000L
) {
    private val lock = Any()
    private val readings = LinkedHashMap<String, BodyReading>()
    private var lastHeartbeat = 0L
    private var pose = BodyPose.BREATHING

    fun update(
        source: String,
        kind: String,
        value: String,
        now: Long = System.currentTimeMillis(),
        confidence: Float = 1f,
        staleAfterMs: Long = defaultStaleMs
    ): BodyReading {
        val r = BodyReading(source.trim(), kind.trim(), value.trim(), now, confidence.coerceIn(0f, 1f), staleAfterMs.coerceAtLeast(1_000L))
        synchronized(lock) {
            readings["${r.source}.${r.kind}"] = r
            lastHeartbeat = maxOf(lastHeartbeat, now)
        }
        soul.record(WorldOrgan.BODY, "sense", "${r.source}/${r.kind}=${r.value}", source = r.source, now = now)
        return r
    }

    fun heartbeat(now: Long = System.currentTimeMillis()) {
        synchronized(lock) { lastHeartbeat = now }
    }

    fun setPose(next: BodyPose) {
        synchronized(lock) { pose = next }
    }

    fun pose(): BodyPose = synchronized(lock) { pose }

    fun clear() {
        synchronized(lock) {
            readings.clear()
            lastHeartbeat = 0L
            pose = BodyPose.BREATHING
        }
    }

    fun snapshot(now: Long = System.currentTimeMillis()): WorldBodyState {
        val (all, stale, hb, p) = synchronized(lock) {
            val list = readings.values.toList()
            val st = list.filter { it.isStale(now) }
            val alive = lastHeartbeat > 0L && now - lastHeartbeat <= defaultStaleMs
            Quad(list, st, alive, pose)
        }
        val summary = if (all.isEmpty()) {
            "世界身体：暂无传感器读数"
        } else {
            "世界身体：${all.size} 项读数（新鲜 ${all.size - stale.size} / 过期 ${stale.size}）· 心跳${if (hb) "正常" else "中断"} · 姿态=${p.label}"
        }
        return WorldBodyState(now, hb, p, all, stale, summary)
    }

    private data class Quad(
        val all: List<BodyReading>,
        val stale: List<BodyReading>,
        val hb: Boolean,
        val pose: BodyPose
    )
}

data class LivingTurn(
    val input: String,
    val source: String,
    val decision: AgileTacticalBrain.Decision,
    val reply: String,
    val emotion: EmotionEstimate,
    val eventId: Long,
    val timelineSize: Int,
    /** 深度问题由博士议会会诊时附带完整会诊摘要；快思考为 null。 */
    val council: CouncilBriefing? = null
)

/**
 * v3.0.0 统一数字生命操作系统入口：
 * 一个灵魂（LivingSoul）统御世界大脑、世界眼睛、世界耳朵、世界嘴巴、世界手脚、世界身体，
 * 通过 WorldMesh / WorldGraph 把可达、有接口、经授权的世界接成身体；无伴随端如实显示未接入。
 */
class WorldLivingOs(
    val soul: LivingSoul = LivingSoul(),
    val world: WorldMesh = WorldMesh(soul),
    val brain: AgileTacticalBrain = AgileTacticalBrain(),
    val council: DoctorCouncilEngine = DoctorCouncilEngine(),
    val body: WorldBodyBus = WorldBodyBus(soul),
    val weaver: SkillWeaver = SkillWeaver(),
    val metabolism: KnowledgeMetabolismDaemon = KnowledgeMetabolismDaemon(),
    val sync: SoulSyncNode = SoulSyncNode("phone-local", soul),
    private val localAnswer: (String) -> String? = { null },
    private val phoneObserve: () -> String? = { null },
    private val phoneInvoke: (String, Map<String, String>) -> String? = { _, _ -> null },
    private val webSearch: (String) -> String? = { null },
    private val autoGrantSafeLocal: Boolean = true,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    private val lock = Any()
    private val knowledgeBase = ArrayList<KnowledgeCandidate>()

    init {
        registerLocalWorld()
    }

    /** 用真实协议连接器替换占位节点（HA/MQTT/ROS2/蓝牙 HID/伴随端/局域网灵魂节点）。 */
    fun replaceConnector(connector: WorldConnector, now: Long = clock()): WorldNode =
        world.register(connector, now)

    /** 接入真实局域网同步节点，并记录用户显式授权。 */
    fun attachPeerSync(lan: SoulLanSync, now: Long = clock()): WorldNode {
        if (!soul.isAuthorized("world.peer.soul.observe")) {
            soul.grant("world.peer.soul.observe", "用户开启局域网灵魂同步", now)
        }
        if (!soul.isAuthorized("world.peer.soul.sync")) {
            soul.grant("world.peer.soul.sync", "用户开启局域网灵魂同步", now)
        }
        return replaceConnector(LanSoulPeerConnector(lan), now)
    }

    /** 注册本机与诚实占位的世界节点；本地安全只读默认授权，麦克风/相机/跨端/控制需显式授权。 */
    fun registerLocalWorld(now: Long = clock()) {
        synchronized(lock) {
            world.register(LocalPhoneConnector(phoneObserve, phoneInvoke), now)
            world.register(WebConnector(webSearch), now)
            world.register(
                CompanionStubConnector(
                    "companion.desktop", "桌面电脑", WorldNodeKind.DESKTOP,
                    setOf(WorldAccess.OBSERVE, WorldAccess.ACT, WorldAccess.CONTROL, WorldAccess.SPEAK, WorldAccess.LISTEN),
                    "需要配对桌面伴随端后才能看屏幕/听音频/控键鼠"
                ),
                now
            )
            world.register(
                CompanionStubConnector(
                    "camera.rtsp", "局域网/监控摄像头", WorldNodeKind.CAMERA,
                    setOf(WorldAccess.OBSERVE),
                    "需要配对摄像头/RTSP 伴随端或开放 ONVIF 接口"
                ),
                now
            )
            world.register(
                CompanionStubConnector(
                    "home.ir", "红外家电", WorldNodeKind.HOME,
                    setOf(WorldAccess.ACT, WorldAccess.CONTROL),
                    "需要带红外发射器的伴随端/网关"
                ),
                now
            )
            world.register(
                CompanionStubConnector(
                    "home.ha", "Home Assistant / MQTT", WorldNodeKind.HOME,
                    setOf(WorldAccess.OBSERVE, WorldAccess.ACT, WorldAccess.CONTROL),
                    "需要用户配置的 Home Assistant / MQTT 网关"
                ),
                now
            )
            world.register(
                CompanionStubConnector(
                    "robot.ros2", "机器人/机械臂 ROS2", WorldNodeKind.ROBOT,
                    setOf(WorldAccess.OBSERVE, WorldAccess.ACT, WorldAccess.CONTROL),
                    "需要独立 ROS2 伴随端与物理急停"
                ),
                now
            )
            world.register(
                CompanionStubConnector(
                    "drone.mavlink", "无人机 MAVLink", WorldNodeKind.ROBOT,
                    setOf(WorldAccess.OBSERVE, WorldAccess.ACT, WorldAccess.CONTROL),
                    "需要 MAVLink 伴随端与物理急停"
                ),
                now
            )
            world.register(
                CompanionStubConnector(
                    "peer.soul", "跨设备灵魂同步节点", WorldNodeKind.PEER,
                    setOf(WorldAccess.SYNC, WorldAccess.OBSERVE),
                    "需要局域网配对后的另一台设备"
                ),
                now
            )
            if (autoGrantSafeLocal) {
                if (!soul.isAuthorized("world.phone.local.observe")) {
                    soul.grant("world.phone.local.observe", "本机安全只读感知", now)
                }
                if (!soul.isAuthorized("world.browser.web.observe")) {
                    soul.grant("world.browser.web.observe", "内置浏览器入口", now)
                }
                if (!soul.isAuthorized("world.browser.web.act")) {
                    soul.grant("world.browser.web.act", "普通浏览器与公开网页检索（用户主动触发）", now)
                }
            }
            world.refresh(now)
            body.heartbeat(now)
            body.update("phone", "localTime", now.toString(), now, staleAfterMs = 120_000L)
        }
    }

    fun refreshWorld(now: Long = clock()): String {
        world.refresh(now)
        body.heartbeat(now)
        body.update("phone", "localTime", now.toString(), now, staleAfterMs = 120_000L)
        return world.worldSummary(now)
    }

    /** 像人一样对话、思考、做事：同一灵魂处理，返回带韵律节奏的回应。 */
    fun think(
        text: String,
        source: String = "chat",
        now: Long = clock(),
        busy: Boolean = false
    ): LivingTurn {
        val raw = text.trim()
        val emotion = soul.observeUserText(raw, now)
        val decision = brain.submit(
            AgileTacticalBrain.Input(raw, source = source, timestampMs = now),
            busy = busy
        )
        body.setPose(
            when (decision.phase) {
                AgileTacticalBrain.Phase.THINKING -> BodyPose.THINKING
                AgileTacticalBrain.Phase.EXECUTING -> BodyPose.EXECUTING
                AgileTacticalBrain.Phase.SPEAKING -> BodyPose.SPEAKING
                AgileTacticalBrain.Phase.IDLE -> BodyPose.BREATHING
                else -> BodyPose.BREATHING
            }
        )
        val inputEvent = soul.record(
            organ = WorldOrgan.BRAIN,
            kind = "user_input",
            summary = raw,
            source = source,
            now = now,
            payload = mapOf("emotion" to emotion.label, "mode" to decision.mode.name)
        )
        // 深度问题自动拉起博士议会；快思考仍走 AgileTacticalBrain 的快速路径
        val councilBrief = runCatching { council.maybeConvene(raw, deep = true) }.getOrNull()
        if (councilBrief != null) {
            soul.record(
                organ = WorldOrgan.BRAIN,
                kind = "council",
                summary = "博士议会会诊：${councilBrief.seats.size} 位学科议员 + 4 特别席位，综合置信度 ${(councilBrief.consensusConfidence * 100).toInt()}%",
                source = "council",
                verified = true,
                now = now,
                payload = mapOf(
                    "seats" to councilBrief.seats.joinToString("、") { it.discipline },
                    "confidence" to "%.2f".format(councilBrief.consensusConfidence)
                )
            )
        }
        val local = if (councilBrief != null) councilBrief.renderText()
        else runCatching { localAnswer(decision.effectiveText) }.getOrNull()?.takeIf { it.isNotBlank() }
        // 博士议会输出完整会诊摘要（不被快思考短句预算截断）；其余仍走 AgileTacticalBrain 韵律裁剪
        val reply = if (councilBrief != null) councilBrief.renderText()
        else brain.styleReply(local ?: humanFallback(decision, emotion), decision.mode)
        soul.record(
            organ = WorldOrgan.BRAIN,
            kind = "reply",
            summary = reply.take(600),
            source = "soul",
            verified = true,
            now = now,
            payload = mapOf(
                "action" to decision.actionKind.name,
                "mode" to decision.mode.name,
                "council" to (councilBrief != null).toString()
            )
        )
        return LivingTurn(
            input = raw,
            source = source,
            decision = decision,
            reply = reply,
            emotion = emotion,
            eventId = inputEvent.id,
            timelineSize = soul.events().size,
            council = councilBrief
        )
    }

    private fun humanFallback(d: AgileTacticalBrain.Decision, em: EmotionEstimate): String {
        val prefix = when (em.label) {
            "焦急" -> "我在，先别急。"
            "低落" -> "我在，先陪你缓一口气。"
            else -> if (d.mode == AgileTacticalBrain.Mode.AGILE_ESPORTS) "收到。" else "我在。"
        }
        val body = when (d.actionKind) {
            AgileTacticalBrain.ActionKind.EXECUTE, AgileTacticalBrain.ActionKind.SWITCH ->
                "记下了「${d.effectiveText.take(28)}」，会按当前权限与可达世界节点推进；做不到的部分会如实告诉你。"
            AgileTacticalBrain.ActionKind.CALL ->
                "通话代聊需要你明确发起；我会先声明智能助手辅助，遇到敏感事项立刻静音交给你。"
            AgileTacticalBrain.ActionKind.CANCEL -> "好，已停下当前任务。"
            AgileTacticalBrain.ActionKind.QUERY ->
                "我先查本地知识库与已接入资料；没有依据的地方不会编造。"
            AgileTacticalBrain.ActionKind.CHAT ->
                "我听着，会带着同一个记忆和性格继续陪你处理。"
        }
        return prefix + body
    }

    /** 世界眼睛：记录看见的内容到同一生命时间线。 */
    fun see(summary: String, source: String = "screen", now: Long = clock()): LifeEvent {
        body.setPose(BodyPose.THINKING)
        body.update("vision", "lastScene", summary.take(160), now)
        return soul.record(WorldOrgan.EYES, "see", summary, source = source, now = now)
    }

    /** 世界耳朵：听到一句话后进入同一大脑理解与回应。 */
    fun hear(text: String, source: String = "mic", now: Long = clock(), busy: Boolean = false): LivingTurn {
        soul.record(WorldOrgan.EARS, "hear", text, source = source, now = now)
        return think(text, source = "voice:$source", now = now, busy = busy)
    }

    /** 世界嘴巴：同一大脑生成韵律，交给本机/已配对发声节点。 */
    fun speak(reply: String, now: Long = clock()): RealtimeHumanDialogEngine.ProsodyPlan {
        val plan = brain.planProsody(reply)
        body.setPose(BodyPose.SPEAKING)
        soul.record(WorldOrgan.MOUTH, "speak", plan.styledText, source = "mouth", now = now)
        return plan
    }

    /** 世界手脚：统一动作记录，真实执行由 WorldMesh 授权节点完成，未接入不假装。 */
    fun act(action: String, target: String, now: Long = clock()): LifeEvent {
        body.setPose(BodyPose.EXECUTING)
        return soul.record(
            WorldOrgan.HANDS, "act", "$action → $target", source = "hands", now = now,
            payload = mapOf("action" to action, "target" to target)
        )
    }

    /** 世界身体：写入一条带时间戳与新鲜度的读数。 */
    fun feel(kind: String, value: String, now: Long = clock(), confidence: Float = 1f): BodyReading {
        body.heartbeat(now)
        return body.update("phone", kind, value, now, confidence)
    }

    fun greeting(): String = soul.greeting()

    /** 显式召开博士议会并写入同一生命时间线。 */
    fun conveneCouncil(
        query: String,
        deep: Boolean = true,
        maxSeats: Int = 7,
        namedSeats: List<String> = emptyList(),
        persona: com.shadow.allthings.digital.DigitalPersona.SelfModel? = null
    ): CouncilBriefing {
        val briefing = council.convene(query, deep = deep, maxSeats = maxSeats, namedSeats = namedSeats, persona = persona)
        soul.record(
            organ = WorldOrgan.BRAIN,
            kind = "council",
            summary = "议会圆桌：${briefing.seatsLine()}｜${briefing.convergence.take(120)}",
            source = "council",
            verified = true,
            payload = mapOf(
                "seats" to briefing.seats.size.toString(),
                "confidence" to "%.2f".format(briefing.consensusConfidence),
                "unknowns" to briefing.unknowns.size.toString()
            )
        )
        return briefing
    }

    /** 立即对最近生命时间线做一次纯本地知识代谢（去重/冲突/隔离），结果写回同一灵魂。 */
    fun metabolizeRecent(now: Long = clock(), limit: Int = 60): MetabolismReport {
        val incoming = soul.events().takeLast(limit).mapIndexed { i, e ->
            val trust = when {
                e.source.startsWith("web") || e.source == "browser.web" -> 0.40f
                e.source == "screen" || e.source == "vision" -> 0.50f
                e.verified -> 0.85f
                else -> 0.60f
            }
            KnowledgeCandidate(
                id = "evt-${e.id}-$i",
                title = "${e.organ?.label ?: "灵魂"}/${e.kind}",
                content = e.summary,
                source = e.source,
                trust = trust,
                at = e.at
            )
        }.filter { it.content.isNotBlank() }
        val existing = synchronized(lock) { knowledgeBase.toList() }
        val report = metabolism.metabolize(existing, incoming, now)
        synchronized(lock) {
            knowledgeBase.clear()
            knowledgeBase.addAll(report.kept.takeLast(500))
        }
        soul.record(
            WorldOrgan.BRAIN,
            "metabolism",
            "知识代谢：保留 ${report.kept.size} 条，去重 ${report.droppedDuplicates} 条，冲突 ${report.conflicts.size} 条，隔离 ${report.quarantined.size} 条",
            source = "soul",
            verified = true,
            now = now,
            payload = mapOf("kept" to report.kept.size.toString(), "quarantined" to report.quarantined.size.toString())
        )
        return report
    }

    /** 受控技能编织入口：组合白名单原子能力 → 自测 → 可选审批签名；全程记录到世界手脚。 */
    fun weaveSkill(
        name: String,
        capabilities: List<String>,
        description: String = "",
        approve: Boolean = false,
        approver: String = "主人",
        now: Long = clock()
    ): WeaveResult {
        val steps = capabilities.map { SkillStep(it) }
        val result = weaver.define(name, steps, description)
        soul.record(
            WorldOrgan.HANDS,
            "skill_weave",
            "技能编织「$name」：${capabilities.joinToString("→")} -> ${result::class.simpleName}",
            source = "weaver",
            now = now
        )
        if (result is WeaveResult.Pending && approve) {
            val ap = weaver.approve(result.draft.id, approver, now)
            soul.record(
                WorldOrgan.HANDS,
                "skill_approve",
                "审批技能「$name」：${if (ap is WeaveResult.Approved) "已签名" else "未通过"}",
                source = "weaver",
                now = now
            )
            return ap
        }
        return result
    }

    fun weaveRollback(id: String, now: Long = clock()): Boolean {
        val ok = weaver.rollback(id, now)
        if (ok) soul.record(WorldOrgan.HANDS, "skill_rollback", "回滚技能 $id", source = "weaver", now = now)
        return ok
    }

    fun activeSkills(): List<SkillDraft> = weaver.active()

    /**
     * v3.1.1 自造技能卡接入 LivingSoulStore：
     * 启动时从磁盘恢复（已审批签名验证通过才保持可执行），之后每次定义/审批/回滚自动异步落盘。
     */
    fun attachSkillPersistence(store: LivingSoulStore, now: Long = clock()): Int {
        val restored = store.loadSkills()
        weaver.restore(restored)
        weaver.setPersister { cards -> store.scheduleSkills(cards) }
        soul.record(
            WorldOrgan.HANDS,
            "skill_restore",
            "自造技能卡落盘接入：恢复 ${restored.size} 张（可执行 ${weaver.active().size} 张），后续变更自动落盘",
            source = "weaver",
            now = now,
            payload = mapOf("restored" to restored.size.toString(), "active" to weaver.active().size.toString())
        )
        return restored.size
    }

    fun flushPersistence(store: LivingSoulStore) = store.flush()

    fun worldSnapshot(now: Long = clock()): String = buildString {
        append("【").append(soul.identity.appName).append(" · ").append(soul.identity.role).append("】")
        append(" 姓名=").append(soul.identity.name)
        append(" 学识=").append(soul.identity.education)
        append(" · ").append(world.worldSummary(now))
        append(" · ").append(body.snapshot(now).summary)
        append(" · 时间线 ").append(soul.events().size).append(" 条")
    }

    fun ironLawScan(root: java.io.File = java.io.File("app/src/main/java")): List<String> =
        LivingIronLaw.scan(root)
}
