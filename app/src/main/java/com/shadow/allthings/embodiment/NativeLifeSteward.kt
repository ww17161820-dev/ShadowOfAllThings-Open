package com.shadow.allthings.embodiment

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.AlarmClock
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

data class ParsedTime(
    val triggerAtMillis: Long? = null,
    val missing: Boolean = true,
    val relativeMinutes: Int = 0,
    val note: String = ""
)

data class ReminderPlan(
    val title: String,
    val kind: ReminderKind,
    val triggerAtMillis: Long? = null,
    val durationMinutes: Int = 60,
    val relativeMinutes: Int = 0,
    val missing: String = "",
    val clarification: String = ""
)

enum class ReminderKind(val label: String) {
    CALENDAR("系统日历日程"),
    ALARM("系统闹钟"),
    TIMER("倒计时")
}

/** 纯规则中文时间/提醒解析：零模型、可单测；缺时间只给一句最简短追问。 */
object ChineseTimeParser {

    fun parse(input: String, nowMillis: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): ParsedTime {
        val text = input.trim()
        if (text.isBlank()) return ParsedTime(missing = true, note = "请说明时间")
        val now = ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(nowMillis), zone)

        // 相对时间：半小时后 / 10分钟后 / 2小时后
        Regex("(半|\\d+|[一二两三四五六七八九十]+)\\s*个?\\s*(分钟|分|小时|钟头)\\s*(?:之?后|以后)").find(text)?.let { m ->
            val raw = m.groupValues[1]
            val num = if (raw == "半") 0.5 else ChineseNumber.toDouble(raw)
            if (num > 0) {
                val minutes = if (m.groupValues[2].contains("小时") || m.groupValues[2] == "钟头") (num * 60).toInt() else num.toInt()
                if (minutes in 1..60 * 24 * 30) {
                    return ParsedTime(
                        triggerAtMillis = nowMillis + minutes * 60_000L,
                        missing = false,
                        relativeMinutes = minutes,
                        note = "相对时间 ${minutes} 分钟后"
                    )
                }
            }
        }

        // 明确时刻
        val timeRegex = Regex("(凌晨|早上|上午|中午|下午|傍晚|晚上|夜里)?\\s*(\\d{1,2}|[零一二两三四五六七八九十]{1,3})\\s*(?:[:：点时])\\s*(半|\\d{1,2}|[零一二两三四五六七八九十]{1,3})?\\s*分?")
        val tm = timeRegex.find(text) ?: return ParsedTime(missing = true, note = "请补充具体时间，例如明天早上7点")
        val period = tm.groupValues[1]
        val hourRaw = ChineseNumber.toInt(tm.groupValues[2])
        val minuteRaw = tm.groupValues[3].let { if (it.isBlank()) 0 else if (it == "半") 30 else ChineseNumber.toInt(it) }
        if (hourRaw !in 0..23 || minuteRaw !in 0..59) return ParsedTime(missing = true, note = "时间格式无效")
        var hour = hourRaw
        when (period) {
            "下午", "傍晚", "晚上", "夜里" -> if (hour in 1..11) hour += 12
            "中午" -> if (hour in 1..10) hour += 12
            "凌晨", "早上", "上午" -> if (hour == 12) hour = 0
        }
        if (hour !in 0..23) return ParsedTime(missing = true, note = "时间格式无效")

        // v4.0.0：相对日期必须以 nowMillis 所在日期为基准，而不是系统当前日期（否则跨天/固定时钟单测会漂移）
        val baseDate = now.toLocalDate()
        val dayText = when {
            text.contains("后天") -> baseDate.plusDays(2)
            text.contains("明天") || text.contains("明日") -> baseDate.plusDays(1)
            text.contains("今天") || text.contains("今晚") || text.contains("今早") -> baseDate
            text.contains("下周") -> baseDate.plusWeeks(1)
            else -> baseDate
        }
        var target = ZonedDateTime.of(LocalDateTime.of(dayText, LocalTime.of(hour, minuteRaw)), zone)
        // 没写“今天/明天”且时间已过，则定为明天；写了“今天”但已过，保持今天并提示
        if (!text.contains("今天") && !text.contains("今晚") && !text.contains("今早") && target.toInstant().toEpochMilli() <= nowMillis) {
            target = target.plusDays(1)
        }
        return ParsedTime(
            triggerAtMillis = target.toInstant().toEpochMilli(),
            missing = false,
            note = "解析为 ${target.format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))}"
        )
    }

    fun extractTitle(input: String): String {
        var t = input
        val strip = listOf(
            "帮我", "请", "能不能", "可不可以", "顺便", "记得", "提醒我", "提醒", "设置", "设个", "定个", "安排", "记到", "记一下",
            "系统日历", "日历", "日程", "闹钟", "倒计时", "计时器", "计时", "明天", "后天", "今天", "今晚", "今早", "早上", "上午",
            "中午", "下午", "傍晚", "晚上", "凌晨", "一点", "一下", "一个", "半个", "半小时", "之后", "以后", "在", "的", "把"
        )
        for (s in strip) t = t.replace(s, " ")
        t = t.replace(Regex("(\\d{1,2}|[零一二两三四五六七八九十]{1,3})\\s*(?:[:：点时]|个?\\s*(?:分钟|分|小时|钟头))\\s*(半|\\d{1,2}|[零一二两三四五六七八九十]{1,3})?\\s*分?"), " ")
        t = t.replace(Regex("[，。,.!?！？、;；]+"), " ")
        t = t.replace(Regex("\\s+"), " ").trim()
        return t.take(40).ifBlank { "提醒" }
    }

    fun parsePlan(input: String, nowMillis: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): ReminderPlan {
        val text = input.trim()
        val time = parse(text, nowMillis, zone)
        val kind = when {
            text.contains("倒计时") || (text.contains("计时") && !text.contains("日历")) -> ReminderKind.TIMER
            text.contains("闹钟") || text.contains("叫醒") || text.contains("叫我起床") -> ReminderKind.ALARM
            else -> ReminderKind.CALENDAR
        }
        val title = extractTitle(text)
        if (time.missing) {
            return ReminderPlan(
                title = title,
                kind = kind,
                missing = "时间",
                clarification = "什么时间提醒你？比如“明天早上7点”"
            )
        }
        return ReminderPlan(
            title = title,
            kind = kind,
            triggerAtMillis = time.triggerAtMillis,
            durationMinutes = 60,
            relativeMinutes = time.relativeMinutes
        )
    }
}

object ChineseNumber {
    private val digits = mapOf(
        '零' to 0, '一' to 1, '二' to 2, '两' to 2, '三' to 3, '四' to 4,
        '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9
    )

    fun toInt(raw: String): Int {
        val s = raw.trim()
        s.toIntOrNull()?.let { return it }
        if (s.isEmpty()) return -1
        if (s == "十") return 10
        if (s.contains('十')) {
            val parts = s.split('十')
            val tens = if (parts[0].isBlank()) 1 else digits[parts[0].last()] ?: return -1
            val ones = if (parts.size > 1 && parts[1].isNotBlank()) digits[parts[1].last()] ?: return -1 else 0
            return tens * 10 + ones
        }
        var total = 0
        for (c in s) total = total * 10 + (digits[c] ?: return -1)
        return total
    }

    fun toDouble(raw: String): Double = toInt(raw).toDouble().takeIf { it > 0 } ?: raw.toDoubleOrNull() ?: -1.0
}

data class CalendarEventDraft(
    val title: String,
    val startAtMillis: Long,
    val endAtMillis: Long,
    val location: String = "",
    val notes: String = "",
    val allDay: Boolean = false
) {
    fun validate(): String? = when {
        title.isBlank() -> "日程标题为空"
        startAtMillis <= 0 -> "开始时间无效"
        endAtMillis <= startAtMillis -> "结束时间必须晚于开始时间"
        else -> null
    }
}

class NativeLifeSteward(private val context: Context?) {

    private fun granted(permission: String): Boolean =
        context != null && ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    fun calendarStatus(): HardwareStatus = when {
        context == null -> HardwareStatus(HardwareKind.CALENDAR, HardwareState.DEGRADED, "未绑定 Context")
        !granted(Manifest.permission.READ_CALENDAR) || !granted(Manifest.permission.WRITE_CALENDAR) ->
            HardwareStatus(HardwareKind.CALENDAR, HardwareState.NEEDS_PERMISSION, "需要读取/写入日历权限")
        else -> HardwareStatus(HardwareKind.CALENDAR, HardwareState.READY, "系统日历可读写")
    }

    fun alarmStatus(): HardwareStatus {
        val ctx = context ?: return HardwareStatus(HardwareKind.ALARM, HardwareState.DEGRADED, "未绑定 Context")
        val alarm = Intent(AlarmClock.ACTION_SET_ALARM).also { it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        val timer = Intent(AlarmClock.ACTION_SET_TIMER).also { it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        val ok = alarm.resolveActivity(ctx.packageManager) != null
        return if (ok) HardwareStatus(HardwareKind.ALARM, HardwareState.READY, "系统闹钟/计时器接口可用（部分厂商可能要求界面确认）")
        else HardwareStatus(HardwareKind.ALARM, HardwareState.UNSUPPORTED, "系统没有可响应的闹钟应用")
    }

    fun pickWritableCalendarId(): Long? {
        val ctx = context ?: return null
        if (!(granted(Manifest.permission.READ_CALENDAR) && granted(Manifest.permission.WRITE_CALENDAR))) return null
        val projection = arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.IS_PRIMARY, CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL)
        val uri = CalendarContract.Calendars.CONTENT_URI
        return runCatching {
            ctx.contentResolver.query(uri, projection, null, null, null)?.use { c ->
                var fallback: Long? = null
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    val access = c.getInt(2)
                    if (access >= CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR) {
                        if (c.getInt(1) == 1) return@use id
                        if (fallback == null) fallback = id
                    }
                }
                fallback
            }
        }.getOrNull()
    }

    /** 写入系统日历并回读校验；返回真实成功/失败原因，权限拒绝不假装成功。 */
    fun createCalendarEvent(draft: CalendarEventDraft): Pair<Boolean, String> {
        val err = draft.validate()
        if (err != null) return false to err
        val ctx = context ?: return false to "未绑定 Context"
        if (!(granted(Manifest.permission.READ_CALENDAR) && granted(Manifest.permission.WRITE_CALENDAR))) {
            return false to "缺少日历读写权限（NEEDS_PERMISSION）"
        }
        val calId = pickWritableCalendarId() ?: return false to "没有找到可写系统日历账户"
        return runCatching {
            val zone = ZoneId.systemDefault().id
            val values = ContentValues().apply {
                put(CalendarContract.Events.CALENDAR_ID, calId)
                put(CalendarContract.Events.TITLE, draft.title)
                put(CalendarContract.Events.DTSTART, draft.startAtMillis)
                put(CalendarContract.Events.DTEND, draft.endAtMillis)
                put(CalendarContract.Events.EVENT_TIMEZONE, zone)
                put(CalendarContract.Events.ALL_DAY, if (draft.allDay) 1 else 0)
                if (draft.location.isNotBlank()) put(CalendarContract.Events.EVENT_LOCATION, draft.location)
                if (draft.notes.isNotBlank()) put(CalendarContract.Events.DESCRIPTION, draft.notes)
            }
            val uri = ctx.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values)
                ?: return false to "系统日历写入返回空 URI，写入失败"
            // 回读校验
            val readBack = ctx.contentResolver.query(uri, arrayOf(CalendarContract.Events._ID, CalendarContract.Events.TITLE), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(1) else null
            }
            if (readBack == null) return false to "日历写入后回读失败"
            true to "已写入系统日历：$readBack"
        }.getOrElse { false to "写入系统日历失败：${it.message}" }
    }

    fun setSystemAlarm(hour: Int, minute: Int, label: String = "万物之影提醒"): Pair<Boolean, String> {
        val ctx = context ?: return false to "未绑定 Context"
        if (hour !in 0..23 || minute !in 0..59) return false to "闹钟时间无效"
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(AlarmClock.EXTRA_HOUR, hour)
            putExtra(AlarmClock.EXTRA_MINUTES, minute)
            putExtra(AlarmClock.EXTRA_MESSAGE, label)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        }
        if (intent.resolveActivity(ctx.packageManager) == null) return false to "系统无时钟应用，无法设置闹钟"
        return runCatching {
            ctx.startActivity(intent)
            true to "已提交系统闹钟 ${"%02d:%02d".format(hour, minute)}（$label；部分机型需在时钟页确认）"
        }.getOrElse { false to "设置系统闹钟失败：${it.message}" }
    }

    fun setSystemTimer(seconds: Int, label: String = "万物之影计时"): Pair<Boolean, String> {
        val ctx = context ?: return false to "未绑定 Context"
        if (seconds !in 1..86_400) return false to "倒计时需在 1 秒到 24 小时之间"
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            putExtra(AlarmClock.EXTRA_MESSAGE, label)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        }
        if (intent.resolveActivity(ctx.packageManager) == null) return false to "系统无计时器应用，无法设置倒计时"
        return runCatching {
            ctx.startActivity(intent)
            true to "已提交系统倒计时 ${seconds} 秒（$label；部分机型需在时钟页确认）"
        }.getOrElse { false to "设置系统倒计时失败：${it.message}" }
    }

    fun applyPlan(plan: ReminderPlan, nowMillis: Long = System.currentTimeMillis()): Pair<Boolean, String> {
        if (plan.missing.isNotBlank() || plan.clarification.isNotBlank()) return false to plan.clarification
        return when (plan.kind) {
            ReminderKind.TIMER -> {
                val seconds = when {
                    plan.relativeMinutes > 0 -> plan.relativeMinutes * 60
                    plan.triggerAtMillis != null -> ((plan.triggerAtMillis - nowMillis).coerceAtLeast(1000L) / 1000L).toInt()
                    else -> 0
                }
                setSystemTimer(seconds, plan.title)
            }
            ReminderKind.ALARM -> {
                val at = plan.triggerAtMillis ?: return false to "缺少闹钟时间"
                val z = java.time.ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(at), ZoneId.systemDefault())
                setSystemAlarm(z.hour, z.minute, plan.title)
            }
            ReminderKind.CALENDAR -> {
                val start = plan.triggerAtMillis ?: return false to "缺少日程时间"
                val draft = CalendarEventDraft(plan.title, start, start + plan.durationMinutes * 60_000L)
                createCalendarEvent(draft)
            }
        }
    }
}

/** 蓝牙 HID 一键配对/直连桥：复用现有 BluetoothHidController；无权限/不支持时返回真实状态。 */
enum class HidLinkState(val label: String) {
    IDLE("待命"), NEEDS_PERMISSION("需要蓝牙连接权限"), UNSUPPORTED("设备不支持 HID Device"),
    NO_BONDED_DEVICE("未找到已配对电脑/电视"), CONNECTING("连接中"), CONNECTED("已连接"),
    FAILED("连接失败")
}

class NativeBluetoothHidBridge(private val context: Context?) {
    private val controller = com.shadow.allthings.link.BluetoothHidController(context)
    @Volatile var state: HidLinkState = HidLinkState.IDLE
        private set
    @Volatile var lastNote: String = "蓝牙 HID 待命"
        private set

    private fun hasConnectPermission(): Boolean {
        val ctx = context ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else true
    }

    fun status(): HardwareStatus {
        val ctx = context ?: return HardwareStatus(HardwareKind.BLUETOOTH_HID, HardwareState.DEGRADED, "未绑定 Context")
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || !controller.isSupported()) {
            state = HidLinkState.UNSUPPORTED
            return HardwareStatus(HardwareKind.BLUETOOTH_HID, HardwareState.UNSUPPORTED, "需要 Android 9+ 且厂商支持蓝牙 HID Device Profile")
        }
        if (!hasConnectPermission()) {
            state = HidLinkState.NEEDS_PERMISSION
            return HardwareStatus(HardwareKind.BLUETOOTH_HID, HardwareState.NEEDS_PERMISSION, "需要 BLUETOOTH_CONNECT 权限")
        }
        if (state == HidLinkState.CONNECTED || controller.state == com.shadow.allthings.link.HidState.CONNECTED) {
            return HardwareStatus(HardwareKind.BLUETOOTH_HID, HardwareState.READY, "已连接主机，可作蓝牙键鼠（ASCII；中文需主机输入法/代理）")
        }
        return HardwareStatus(HardwareKind.BLUETOOTH_HID, HardwareState.DEGRADED, "HID 可用，等待在系统蓝牙中配对并一键连接主机")
    }

    fun bondedDevices(): List<android.bluetooth.BluetoothDevice> {
        val ctx = context ?: return emptyList()
        if (!hasConnectPermission()) return emptyList()
        val bm = ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? android.bluetooth.BluetoothManager ?: return emptyList()
        return runCatching { bm.adapter?.bondedDevices?.toList().orEmpty() }.getOrDefault(emptyList())
    }

    /** 一键连接已配对主机；不绕过系统首次配对确认。 */
    fun connectBonded(device: android.bluetooth.BluetoothDevice? = null): Pair<Boolean, String> {
        if (!hasConnectPermission()) {
            state = HidLinkState.NEEDS_PERMISSION
            return false to "缺少 BLUETOOTH_CONNECT 权限"
        }
        val status = status()
        if (status.state == HardwareState.UNSUPPORTED) return false to status.detail
        val target = device ?: bondedDevices().firstOrNull()
            ?: run {
                state = HidLinkState.NO_BONDED_DEVICE
                lastNote = "未找到已配对主机：请先在系统蓝牙中与电脑/电视配对（首次配对确认无法由应用绕过）"
                return false to lastNote
            }
        return if (controller.registerProfile { s, msg ->
                state = when (s.name) {
                    "CONNECTED" -> HidLinkState.CONNECTED
                    "CONNECTING" -> HidLinkState.CONNECTING
                    "FAILED", "ERROR" -> HidLinkState.FAILED
                    else -> state
                }
                lastNote = msg
            } && controller.connectPaired(target)) {
            state = HidLinkState.CONNECTING
            lastNote = "正在连接蓝牙 HID 主机 ${runCatching { target.name }.getOrNull() ?: target.address}"
            true to lastNote
        } else {
            state = HidLinkState.FAILED
            lastNote = "蓝牙 HID 连接失败，请确认主机已配对且未被其他 HID 占用"
            false to lastNote
        }
    }

    fun disconnect() {
        runCatching { controller.disconnect() }
        state = HidLinkState.IDLE
        lastNote = "蓝牙 HID 已断开"
    }
}
