package com.example.util

import android.Manifest
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.AlarmClock
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

private const val TAG = "DeviceActionHelper"
private const val ALARM_PREFS_NAME = "rajdev_alarm_prefs"
private const val KEY_LAST_ALARM_TEXT = "last_alarm_text"
private const val KEY_LAST_ALARM_EPOCH = "last_alarm_epoch"

data class ParsedAlarmRequest(
    val hour24: Int,
    val minute: Int,
    val label: String,
    val triggerAtMillis: Long? = null
)

data class AlarmScheduleResult(
    val scheduledLocally: Boolean,
    val openedClockApp: Boolean,
    val exactAlarmUsed: Boolean,
    val formattedTime: String,
    val needsNotificationPermission: Boolean,
    val needsExactAlarmPermission: Boolean
)

object DeviceActionHelper {

    val IST_TIMEZONE: TimeZone = TimeZone.getTimeZone("Asia/Kolkata")

    fun getCurrentIstCalendar(): Calendar = Calendar.getInstance(IST_TIMEZONE)

    fun getCurrentIstHourMinute(): Pair<Int, Int> {
        val cal = getCurrentIstCalendar()
        return cal.get(Calendar.HOUR_OF_DAY) to cal.get(Calendar.MINUTE)
    }

    fun getFormattedLocalDateTime(): String {
        val sdf = SimpleDateFormat("EEEE, dd MMM yyyy, hh:mm a", Locale.ENGLISH).apply {
            timeZone = IST_TIMEZONE
        }
        return "${sdf.format(Date())} IST (Asia/Kolkata)"
    }

    fun getCurrentIstTimeShort(): String {
        val sdf = SimpleDateFormat("hh:mm a", Locale.ENGLISH).apply {
            timeZone = IST_TIMEZONE
        }
        return "${sdf.format(Date())} IST"
    }

    fun hasNotificationPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun canScheduleExactAlarms(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            am?.canScheduleExactAlarms() == true
        } else {
            true
        }
    }

    fun openExactAlarmSettings(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        return try {
            val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Could not open exact alarm settings: ${e.message}")
            false
        }
    }

    fun getSavedAlarmSummary(context: Context): String? {
        val prefs = context.getSharedPreferences(ALARM_PREFS_NAME, Context.MODE_PRIVATE)
        val epoch = prefs.getLong(KEY_LAST_ALARM_EPOCH, 0L)
        val text = prefs.getString(KEY_LAST_ALARM_TEXT, null)
        return if (epoch > System.currentTimeMillis() - 60_000L && !text.isNullOrBlank()) text else null
    }

    fun clearSavedAlarmSummary(context: Context) {
        val prefs = context.getSharedPreferences(ALARM_PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().clear().apply()
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = PendingIntent.getBroadcast(
            context,
            1001,
            Intent(context, RajDevAlarmReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        am.cancel(pi)
    }

    /**
     * Parses natural English/Hinglish/STT alarm commands in Asia/Kolkata (IST), including:
     * - "set alarm for 7:30 am"
     * - "alarm laga do 6:15 baje"
     * - "subah 7 baje ka alarm lagao"
     * - "clock laga do 8 pm" / "block laga do 8 pm" (common Hindi STT transcription of "clock")
     * - "5 minute baad alarm laga do" / "in 10 minutes alarm"
     */
    fun parseAlarmCommand(raw: String): ParsedAlarmRequest? {
        val lower = raw.trim().lowercase(Locale.ROOT)
        val hasAlarmKeyword = lower.contains("alarm") ||
            lower.contains("wake me") ||
            lower.contains("uthana") ||
            lower.contains("utha dena") ||
            lower.contains("jagna") ||
            lower.contains("clock") ||
            lower.contains("block laga") ||
            lower.contains("reminder")
        if (!hasAlarmKeyword) return null

        val label = when {
            lower.contains("gym") || lower.contains("workout") -> "Workout"
            lower.contains("study") || lower.contains("padhai") -> "Study"
            lower.contains("office") || lower.contains("work") || lower.contains("kaam") -> "Work"
            lower.contains("medicine") || lower.contains("dawai") -> "Medicine"
            lower.contains("meeting") -> "Meeting"
            else -> "Raj Dev Alarm"
        }

        // Relative alarm: e.g. "5 minute baad", "in 10 mins", "2 ghante baad", "in 1 hour"
        val relRegex = Regex("""\b(\d{1,3})\s*(minute|minutes|min|mins|ghante|ghanta|hour|hours|hr|hrs)\b""")
        val relMatch = relRegex.find(lower)
        if (relMatch != null && (lower.contains("baad") || lower.contains("after") || lower.contains("in "))) {
            val amount = relMatch.groupValues[1].toIntOrNull() ?: return null
            val unit = relMatch.groupValues[2]
            val cal = getCurrentIstCalendar()
            if (unit.startsWith("min")) {
                cal.add(Calendar.MINUTE, amount.coerceIn(1, 720))
            } else {
                cal.add(Calendar.HOUR_OF_DAY, amount.coerceIn(1, 48))
            }
            cal.set(Calendar.SECOND, 0)
            cal.set(Calendar.MILLISECOND, 0)
            return ParsedAlarmRequest(
                hour24 = cal.get(Calendar.HOUR_OF_DAY),
                minute = cal.get(Calendar.MINUTE),
                label = label,
                triggerAtMillis = cal.timeInMillis
            )
        }

        val regex = Regex(
            pattern = """\b(\d{1,2})(?::(\d{2}))?\s*(a\.?m\.?|p\.?m\.?|baje)?\b""",
            option = RegexOption.IGNORE_CASE
        )
        val matches = regex.findAll(lower).toList()
        val chosen = matches.firstOrNull { m ->
            val hasColon = !m.groupValues[2].isNullOrEmpty()
            val hasMeridiem = !m.groupValues[3].isNullOrEmpty()
            hasColon || hasMeridiem
        } ?: matches.firstOrNull() ?: return null

        val rawHour = chosen.groupValues[1].toIntOrNull() ?: return null
        val minute = chosen.groupValues[2].toIntOrNull() ?: 0
        if (minute !in 0..59) return null

        val marker = chosen.groupValues[3].lowercase(Locale.ROOT).replace(".", "")
        var hour24 = rawHour

        when {
            marker == "pm" -> {
                hour24 = when {
                    rawHour == 12 -> 12
                    rawHour in 1..11 -> rawHour + 12
                    else -> return null
                }
            }
            marker == "am" -> {
                hour24 = when {
                    rawHour == 12 -> 0
                    rawHour in 1..11 -> rawHour
                    else -> return null
                }
            }
            lower.contains("subah") || lower.contains("morning") -> {
                hour24 = if (rawHour == 12) 0 else rawHour.coerceIn(0, 11)
            }
            lower.contains("raat") || lower.contains("sham") || lower.contains("shaam") ||
                lower.contains("evening") || lower.contains("night") -> {
                hour24 = if (rawHour in 1..11) rawHour + 12 else rawHour.coerceIn(0, 23)
            }
            lower.contains("dopahar") || lower.contains("afternoon") -> {
                hour24 = if (rawHour in 1..11) rawHour + 12 else rawHour.coerceIn(0, 23)
            }
            else -> {
                if (rawHour !in 0..23) return null
            }
        }

        return ParsedAlarmRequest(hour24 = hour24, minute = minute, label = label)
    }

    fun formatTime12Hour(hour24: Int, minute: Int): String {
        val amPm = if (hour24 >= 12) "PM" else "AM"
        val h12 = when {
            hour24 == 0 -> 12
            hour24 > 12 -> hour24 - 12
            else -> hour24
        }
        return String.format(Locale.ENGLISH, "%d:%02d %s IST", h12, minute, amPm)
    }

    /**
     * Schedules a REAL local AlarmManager alarm in Asia/Kolkata (IST) AND attempts
     * to register it with the system Clock app if available.
     */
    fun scheduleRealAlarm(context: Context, req: ParsedAlarmRequest): AlarmScheduleResult {
        val triggerMillis = req.triggerAtMillis ?: run {
            val cal = getCurrentIstCalendar().apply {
                set(Calendar.HOUR_OF_DAY, req.hour24)
                set(Calendar.MINUTE, req.minute)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
                if (timeInMillis <= System.currentTimeMillis() + 5_000L) {
                    add(Calendar.DAY_OF_YEAR, 1)
                }
            }
            cal.timeInMillis
        }

        val formattedTime = formatTime12Hour(req.hour24, req.minute)
        val hasNotif = hasNotificationPermission(context)
        val canExact = canScheduleExactAlarms(context)

        var scheduledLocally = false
        var exactUsed = false
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        if (am != null) {
            val receiverIntent = Intent(context, RajDevAlarmReceiver::class.java).apply {
                putExtra(RajDevAlarmReceiver.EXTRA_ALARM_LABEL, req.label)
                putExtra(RajDevAlarmReceiver.EXTRA_ALARM_TIME, formattedTime)
                putExtra(RajDevAlarmReceiver.EXTRA_ALARM_ID, 1001)
            }
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                1001,
                receiverIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            try {
                if (canExact) {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerMillis, pendingIntent)
                    exactUsed = true
                } else {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerMillis, pendingIntent)
                }
                scheduledLocally = true
                context.getSharedPreferences(ALARM_PREFS_NAME, Context.MODE_PRIVATE).edit()
                    .putString(KEY_LAST_ALARM_TEXT, "$formattedTime · ${req.label}")
                    .putLong(KEY_LAST_ALARM_EPOCH, triggerMillis)
                    .apply()
            } catch (e: Exception) {
                Log.w(TAG, "Local AlarmManager scheduling failed: ${e.message}")
            }
        }

        val openedClockApp = launchSystemAlarm(context, req, skipUi = false)
        return AlarmScheduleResult(
            scheduledLocally = scheduledLocally,
            openedClockApp = openedClockApp,
            exactAlarmUsed = exactUsed,
            formattedTime = formattedTime,
            needsNotificationPermission = !hasNotif,
            needsExactAlarmPermission = !canExact
        )
    }

    fun launchSystemAlarm(context: Context, req: ParsedAlarmRequest, skipUi: Boolean = false): Boolean {
        return try {
            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, req.hour24)
                putExtra(AlarmClock.EXTRA_MINUTES, req.minute)
                putExtra(AlarmClock.EXTRA_MESSAGE, req.label)
                putExtra(AlarmClock.EXTRA_SKIP_UI, skipUi)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (intent.resolveActivity(context.packageManager) != null) {
                context.startActivity(intent)
                true
            } else {
                false
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to launch system Alarm Clock: ${e.message}")
            false
        }
    }

    fun isSafeHttpsUrl(raw: String): Boolean {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("https://", ignoreCase = true)) return false
        return try {
            val uri = Uri.parse(trimmed)
            uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank()
        } catch (_: Exception) {
            false
        }
    }

    fun openSafeHttpsUrl(context: Context, rawUrl: String): Boolean {
        if (!isSafeHttpsUrl(rawUrl)) return false
        return try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(rawUrl.trim())).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Failed to open update URL: ${e.message}")
            false
        }
    }
}
