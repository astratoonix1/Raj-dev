package com.example.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.AlarmClock
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val TAG = "DeviceActionHelper"

data class ParsedAlarmRequest(
    val hour24: Int,
    val minute: Int,
    val label: String
)

object DeviceActionHelper {

    fun getFormattedLocalDateTime(): String {
        val sdf = SimpleDateFormat("EEEE, dd MMM yyyy, hh:mm a z", Locale.getDefault())
        return sdf.format(Date())
    }

    /**
     * Parses natural English/Hinglish alarm commands such as:
     * - "set alarm for 7:30 am"
     * - "set an alarm at 6 pm for gym"
     * - "alarm laga do 6:15 baje"
     * - "subah 7 baje ka alarm lagao"
     * - "wake me up at 8:00 am"
     */
    fun parseAlarmCommand(raw: String): ParsedAlarmRequest? {
        val text = raw.trim()
        val lower = text.lowercase(Locale.ROOT)
        val hasAlarmKeyword = lower.contains("alarm") ||
            lower.contains("wake me") ||
            lower.contains("uthana") ||
            lower.contains("utha dena") ||
            lower.contains("jagna")
        if (!hasAlarmKeyword) return null

        // Match HH:mm (optional am/pm) OR HH (with am/pm or "baje")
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

        val label = when {
            lower.contains("gym") || lower.contains("workout") -> "Workout"
            lower.contains("study") || lower.contains("padhai") -> "Study"
            lower.contains("office") || lower.contains("work") || lower.contains("kaam") -> "Work"
            lower.contains("medicine") || lower.contains("dawai") -> "Medicine"
            lower.contains("meeting") -> "Meeting"
            else -> "Raj Dev Alarm"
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
        return String.format(Locale.getDefault(), "%d:%02d %s", h12, minute, amPm)
    }

    fun launchSystemAlarm(context: Context, req: ParsedAlarmRequest): Boolean {
        return try {
            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, req.hour24)
                putExtra(AlarmClock.EXTRA_MINUTES, req.minute)
                putExtra(AlarmClock.EXTRA_MESSAGE, req.label)
                putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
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
