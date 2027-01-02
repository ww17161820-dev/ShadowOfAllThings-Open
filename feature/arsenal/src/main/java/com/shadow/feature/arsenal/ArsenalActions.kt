package com.shadow.feature.arsenal

import android.net.Uri

/**
 * 批次 F4：军械库页对外动作契约，由 app 侧 ViewModel 实现。
 * feature 只声明意图，不直接持有 ViewModel / 运行时 / 持久化实现；
 * 跨页模型一律用 id / code / key 这类稳定标识回传给 app 侧解析真实实体。
 */
interface ArsenalActions {
    /** 切换军械库页签（0..11）。 */
    fun selectArsenalTab(index: Int)

    // ---------- 技能卡 ----------
    /** 执行一张技能卡。 */
    fun runSkill(cardId: Long)

    /** 删除一张技能卡。 */
    fun deleteSkill(id: Long)

    // ---------- 沙箱工具 ----------
    /** 运行一个沙箱工具。 */
    fun runTool(toolId: Long)

    /** 删除一个沙箱工具。 */
    fun deleteTool(id: Long)

    /** 开始演示造卡（录制真实操作步骤）。 */
    fun startDemoRecord()

    /** 结束演示造卡。 */
    fun stopDemoRecord()

    /** 新建工具并立即运行保存。 */
    fun runAndSaveTool(name: String, runtime: String, code: String, description: String)

    /** 按内置规则模板合成并运行脚本。 */
    fun synthesizeScript(goal: String)

    // ---------- 定时工作流 ----------
    /** 切换工作流启用状态。 */
    fun toggleWorkflow(workflowId: Long, enabled: Boolean)

    /** 立即执行一条工作流。 */
    fun runWorkflowNow(workflowId: Long)

    /** 删除一条工作流。 */
    fun deleteWorkflow(workflowId: Long)

    /** 新建定时工作流。 */
    fun createWorkflow(time: String, goal: String, daily: Boolean, condition: String)

    // ---------- 游戏挂机 / 视觉模板 ----------
    fun onGameMaxRoundsChange(rounds: Int)

    fun onGamePlanTextChange(value: String)

    fun onGameGoalSceneChange(value: String)

    fun startGame()

    fun stopGame()

    fun detectGameSceneNow()

    /** 把场景计划恢复为内置示例。 */
    fun restoreGamePlanSample()

    /** 从相册 / 文件导入图标模板。 */
    fun importTemplate(uri: Uri)

    fun matchTemplate(name: String)

    fun tapTemplate(name: String)

    fun deleteTemplate(name: String)

    // ---------- 真视觉 ----------
    fun authorizeVision()

    fun captureVision()

    fun stopVision()

    fun onVisionQueryChange(value: String)

    /** 按当前输入框的检索词点击画面文字。 */
    fun tapVisionText()

    /** 按指定画面文字点击。 */
    fun tapVisionText(text: String)

    // ---------- 全网技能库 ----------
    fun onDexQuery(value: String)

    fun pickDexDomain(domain: String?)

    fun forgeDexBatch()

    fun forgeDexDomainPack()

    fun webSearchSkills(query: String)

    fun runDexCard(entryId: Long)

    fun showDexDetail(entryId: Long)

    fun clearDexDetail()

    fun forgeDexCard(entryId: Long)

    // ---------- 审计 / 行业卡 ----------
    fun runIndustryCoverageAudit()

    fun runIndustryCardAudit()

    fun loadIndustryCards()

    fun runIndustryCard(code: String)

    // ---------- 职业卡 ----------
    fun refreshCareers()

    fun onCareerQuery(text: String)

    fun pickCareerKind(kind: String?)

    fun runCareerCard(cardId: Long)

    fun askCareerCard(cardId: Long)

    // ---------- 工具箱 ----------
    fun onToolArgChange(value: String)

    fun runShadowTool(toolId: Int)

    fun togglePrivilege(enabled: Boolean)

    // ---------- 五客 ----------
    fun selectHatKind(key: String)

    fun onHatTargetChange(value: String)

    fun onHatActionChange(value: String)

    fun onHatScopeNoteChange(value: String)

    fun onHatMinutesTextChange(value: String)

    fun onHatDrillChange(value: Boolean)

    fun onHatConsentChange(value: Boolean)

    fun runHat(adminConfirmed: Boolean)
}
