package com.shadow.allthings.ui

import com.shadow.allthings.automation.ShadowTool
import com.shadow.allthings.data.AuditEntry
import com.shadow.allthings.data.CareerCard
import com.shadow.allthings.data.DexEntry
import com.shadow.allthings.data.DexStats
import com.shadow.allthings.data.IndustryCardRepository
import com.shadow.allthings.data.MistakeEntry
import com.shadow.allthings.data.SkillCard
import com.shadow.allthings.data.ToolEntry
import com.shadow.allthings.data.WorkflowEntry
import com.shadow.allthings.privilege.PrivilegeChannel
import com.shadow.allthings.security.FiveHats
import com.shadow.allthings.security.HatCapability
import com.shadow.allthings.security.HatKind
import com.shadow.allthings.security.HatOutcome
import com.shadow.allthings.vision.TemplateMatcher
import com.shadow.allthings.vision.TemplateStore
import com.shadow.allthings.vision.VisionFrame
import com.shadow.allthings.workflow.TriggerSpec
import com.shadow.feature.arsenal.AuditUi
import com.shadow.feature.arsenal.CareerCardUi
import com.shadow.feature.arsenal.DexCardUi
import com.shadow.feature.arsenal.DexStatsUi
import com.shadow.feature.arsenal.HatCapUi
import com.shadow.feature.arsenal.HatKindUi
import com.shadow.feature.arsenal.HatOutcomeUi
import com.shadow.feature.arsenal.IndustryCardUi
import com.shadow.feature.arsenal.MistakeUi
import com.shadow.feature.arsenal.PrivilegeUi
import com.shadow.feature.arsenal.ShadowToolUi
import com.shadow.feature.arsenal.SkillCardUi
import com.shadow.feature.arsenal.TemplateHitUi
import com.shadow.feature.arsenal.TemplateUi
import com.shadow.feature.arsenal.ToolUi
import com.shadow.feature.arsenal.VisionBlockUi
import com.shadow.feature.arsenal.VisionFrameUi
import com.shadow.feature.arsenal.WorkflowUi

/**
 * 批次 F4：军械库投影（app 侧）。
 *
 * 把 app 层的领域模型投影为 :feature:arsenal 的只读视图模型，
 * 页面模块只消费这些投影，不反向依赖 app 的引擎与持久化实现。
 */
internal fun SkillCard.toArsenalUi(): SkillCardUi = SkillCardUi(
    id = id,
    name = name,
    goal = goal,
    keywords = keywords,
    steps = steps,
    successCount = successCount,
    avgMs = avgMs,
    reliability = reliability
)

internal fun MistakeEntry.toArsenalUi(): MistakeUi = MistakeUi(
    id = id,
    goal = goal,
    reason = reason,
    hits = hits,
    createdAt = createdAt
)

internal fun ToolEntry.toArsenalUi(): ToolUi = ToolUi(
    id = id,
    name = name,
    runtime = runtime,
    description = description,
    runs = runs
)

internal fun WorkflowEntry.toArsenalUi(): WorkflowUi = WorkflowUi(
    id = id,
    name = name,
    enabled = enabled,
    triggerSummary = TriggerSpec.parse(trigger).summary(),
    steps = steps,
    lastRun = lastRun
)

internal fun AuditEntry.toArsenalUi(): AuditUi = AuditUi(
    id = id,
    category = category,
    action = action,
    detail = detail,
    ts = ts
)

internal fun IndustryCardRepository.Card.toArsenalUi(): IndustryCardUi = IndustryCardUi(
    code = code,
    section = section,
    name = name,
    title = title,
    goal = goal,
    sop = sop,
    metrics = metrics,
    deliverables = deliverables,
    keywords = keywords,
    discipline = discipline,
    careerIndustry = careerIndustry
)

internal fun DexEntry.toArsenalUi(): DexCardUi = DexCardUi(
    id = id,
    name = name,
    cat = cat,
    sourceLabel = sourceLabel,
    desc = desc,
    blocked = blocked,
    warned = warned,
    hits = hits,
    body = body,
    url = url
)

internal fun DexStats.toArsenalUi(): DexStatsUi = DexStatsUi(
    total = total,
    domains = domains,
    blocked = blocked,
    fts5 = fts5
)

internal fun CareerCard.toArsenalUi(): CareerCardUi = CareerCardUi(
    id = id,
    kind = kind,
    name = name,
    industry = industry,
    position = position,
    goal = goal,
    keywords = keywords,
    sop = sop
)

internal fun ShadowTool.toArsenalUi(): ShadowToolUi = ShadowToolUi(
    id = id,
    name = name,
    domain = domain,
    kindLabel = kind.label,
    hint = hint,
    needsPrivilege = needsPrivilege
)

internal fun PrivilegeChannel.Status.toArsenalUi(): PrivilegeUi = PrivilegeUi(
    modeLabel = mode.label,
    enabled = enabled,
    shizukuInstalled = shizukuInstalled,
    shizukuRunning = shizukuRunning,
    shizukuGranted = shizukuGranted,
    rootAvailable = rootAvailable,
    note = note
)

internal fun TemplateStore.Template.toArsenalUi(): TemplateUi = TemplateUi(name = name)

internal fun TemplateMatcher.Hit.toArsenalUi(): TemplateHitUi = TemplateHitUi(
    centerX = centerX,
    centerY = centerY,
    score = score
)

internal fun VisionFrame.toArsenalUi(): VisionFrameUi = VisionFrameUi(
    width = width,
    height = height,
    blocks = blocks.map { VisionBlockUi(it.text, it.left, it.top, it.right, it.bottom) },
    packageName = packageName
)

internal fun HatKind.toArsenalUi(): HatKindUi = HatKindUi(
    key = key,
    label = label,
    risk = risk.name
)

internal fun HatCapability.toArsenalUi(): HatCapUi = HatCapUi(
    kindLabel = kind.label,
    kindRisk = kind.risk.name,
    actions = actions,
    scopeRule = scopeRule,
    banned = banned
)

internal fun HatOutcome.toArsenalUi(): HatOutcomeUi = HatOutcomeUi(
    status = status.name,
    detail = detail,
    evidence = evidence,
    trail = trail
)

/** 五客身份选项（顺序与 HatKind.entries 一致）。 */
internal fun arsenalHatKinds(): List<HatKindUi> = HatKind.entries.map { it.toArsenalUi() }

/** 五客受控能力目录。 */
internal fun arsenalHatCatalog(): List<HatCapUi> = FiveHats.catalog().map { it.toArsenalUi() }
