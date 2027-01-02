package com.shadow.allthings.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.widget.RemoteViews
import com.shadow.allthings.R
import com.shadow.allthings.core.GlobalUiStateHub
import com.shadow.allthings.core.ShadowRuntime
import com.shadow.allthings.core.runtimeFrom
import com.shadow.allthings.digital.RhythmPhase
import com.shadow.allthings.ui.MainActivity
import java.util.concurrent.atomic.AtomicReference

/**
 * 4.5.0 《万物之影》桌面动态生命小组件：
 *  - 机甲徽章 + 生命相位颜色 + 一句话心声；
 *  - 点击机甲/卡片直达博士议会，点击心声直达语音对话；
 *  - 应用存活时随 GlobalUiStateHub 状态变化近实时刷新；被杀后靠系统周期刷新。
 */
class LifeWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val state = GlobalUiStateHub.current
        appWidgetIds.forEach { id -> updateOne(context, appWidgetManager, id, state) }
    }

    companion object {
        private val lastKey = AtomicReference("")

        fun phaseColor(phase: RhythmPhase?): Int = when (phase) {
            RhythmPhase.MORNING_REFLECTION -> Color.parseColor("#FFB800")
            RhythmPhase.NIGHT_REFLECTION -> Color.parseColor("#8C7CFF")
            RhythmPhase.CHARGING -> Color.parseColor("#38F8B0")
            RhythmPhase.POWER_SAVE -> Color.parseColor("#FF5A6E")
            RhythmPhase.THERMAL_THROTTLE -> Color.parseColor("#FF8A3D")
            RhythmPhase.NORMAL, null -> Color.parseColor("#00F0FF")
        }

        fun phaseText(state: GlobalUiStateHub.State): String =
            state.rhythm?.phase?.let { phaseLabel(it) } ?: "生命待机"

        fun phaseLabel(phase: RhythmPhase): String = when (phase) {
            RhythmPhase.MORNING_REFLECTION -> "晨间反思"
            RhythmPhase.NIGHT_REFLECTION -> "夜间反思"
            RhythmPhase.CHARGING -> "充电回血"
            RhythmPhase.POWER_SAVE -> "省电疲惫"
            RhythmPhase.THERMAL_THROTTLE -> "高温降载"
            RhythmPhase.NORMAL -> "平稳待机"
        }

        fun voiceText(state: GlobalUiStateHub.State): String =
            state.rhythm?.voiceLine?.takeIf { it.isNotBlank() } ?: "万物之影 · 点一下开会"

        /** v5.0.0：35 能力卡 / 89 工具 / 10 验收链路 / 记忆与因果索引状态，接入桌面小组件。 */
        fun organText(runtime: ShadowRuntime): String = com.shadow.allthings.omni.OmniOrganism.snapshot(runtime).widgetLine()

        /** 状态变化时刷新所有桌面小组件；无变化不重复刷新以省电。 */
        fun refresh(context: Context, state: GlobalUiStateHub.State) {
            val runtime = runtimeFrom(context.applicationContext)
            val key = "${phaseText(state)}|${voiceText(state)}|${organText(runtime)}|${phaseColor(state.rhythm?.phase)}"
            if (key == lastKey.get()) return
            lastKey.set(key)
            updateAll(context, state)
        }

        fun updateAll(context: Context, state: GlobalUiStateHub.State = GlobalUiStateHub.current) {
            runCatching {
                val manager = AppWidgetManager.getInstance(context)
                val ids = manager.getAppWidgetIds(ComponentName(context, LifeWidgetProvider::class.java))
                ids.forEach { id -> updateOne(context, manager, id, state) }
            }
        }

        private fun updateOne(
            context: Context,
            manager: AppWidgetManager,
            widgetId: Int,
            state: GlobalUiStateHub.State
        ) {
            val views = RemoteViews(context.packageName, R.layout.widget_life)
            views.setTextViewText(R.id.widget_phase, phaseText(state))
            views.setTextViewText(R.id.widget_voice, voiceText(state))
            views.setTextViewText(R.id.widget_organ, organText(runtimeFrom(context.applicationContext)))
            views.setInt(R.id.widget_phase_dot, "setColorFilter", phaseColor(state.rhythm?.phase))
            views.setInt(R.id.widget_phase, "setTextColor", phaseColor(state.rhythm?.phase))
            views.setInt(R.id.widget_root, "setBackgroundResource", R.drawable.widget_bg)

            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (android.os.Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0
            val councilIntent = Intent(context, MainActivity::class.java).apply {
                action = ACTION_OPEN_COUNCIL
                putExtra(MainActivity.EXTRA_OPEN_COUNCIL, true)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            val voiceIntent = Intent(context, MainActivity::class.java).apply {
                action = ACTION_OPEN_VOICE
                putExtra(MainActivity.EXTRA_OPEN_VOICE, true)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            views.setOnClickPendingIntent(R.id.widget_mecha, PendingIntent.getActivity(context, 1001, councilIntent, flags))
            views.setOnClickPendingIntent(R.id.widget_root, PendingIntent.getActivity(context, 1002, councilIntent, flags))
            views.setOnClickPendingIntent(R.id.widget_voice, PendingIntent.getActivity(context, 1003, voiceIntent, flags))
            manager.updateAppWidget(widgetId, views)
        }

        const val ACTION_OPEN_COUNCIL = "com.shadow.allthings.widget.OPEN_COUNCIL"
        const val ACTION_OPEN_VOICE = "com.shadow.allthings.widget.OPEN_VOICE"
    }
}
