package com.sorex.assistant

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters

object ReminderScheduler {
    private const val PREFS = "sorex_saved_reminders"
    private const val PREFIX = "reminder_"

    private data class Plan(
        val task: String,
        val time: ZonedDateTime,
        val repeatType: String = "",
        val repeatDay: Int = -1,
        val repeatMonthDay: Int = -1
    )

    fun create(context: Context, rawCommand: String): String {
        val command = canonicalizeReminder(rawCommand)
        val parts = command.split(Regex("\\s+to\\s+"), limit = 2)

        if (!command.startsWith("remind me") ||
            parts.size != 2 || parts[1].isBlank()
        ) return helpMessage()

        val task = parts[1].trim()
        val plan = parsePlan(parts[0].trim(), task, ZonedDateTime.now())
            ?: return helpMessage()

        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        var id = (System.currentTimeMillis() and 0x7fffffff).toInt()
        while (prefs.contains(PREFIX + id)) {
            id = if (id == Int.MAX_VALUE) 1 else id + 1
        }

        val record = JSONObject()
            .put("id", id)
            .put("task", task)
            .put("triggerAt", plan.time.toInstant().toEpochMilli())
            .put("repeatType", plan.repeatType)
            .put("repeatDay", plan.repeatDay)
            .put("repeatMonthDay", plan.repeatMonthDay)
            .put("repeatHour", plan.time.hour)
            .put("repeatMinute", plan.time.minute)

        return try {
            prefs.edit().putString(PREFIX + id, record.toString()).apply()
            val exact = scheduleRecord(context, id, record)
            val formatted = DateFormat.getDateTimeInstance(
                DateFormat.MEDIUM,
                DateFormat.SHORT
            ).format(Date(plan.time.toInstant().toEpochMilli()))

            val repeatText = when (plan.repeatType) {
                "daily" -> "It will repeat every day."
                "weekly" -> "It will repeat every week."
                "monthly" -> "It will repeat every month."
                else -> "It is a one-time reminder."
            }
            val timingText = if (exact) {
                "Exact alarm access is available."
            } else {
                "Android may delay it slightly because exact-alarm access is not enabled."
            }

            "Reminder saved: $task. Time: $formatted. $repeatText $timingText " +
                "You can say show my reminders or cancel reminder followed by the task."
        } catch (e: Exception) {
            prefs.edit().remove(PREFIX + id).apply()
            "I couldn't save that reminder. Please try again."
        }
    }

    fun list(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val entries = prefs.all.entries
            .filter { it.key.startsWith(PREFIX) && it.value is String }
            .mapNotNull { entry ->
                try {
                    JSONObject(entry.value as String)
                } catch (_: Exception) {
                    null
                }
            }
            .sortedBy { it.optLong("triggerAt", Long.MAX_VALUE) }

        if (entries.isEmpty()) return "You don't have any saved reminders."

        val lines = entries.take(8).mapIndexed { index, item ->
            val date = DateFormat.getDateTimeInstance(
                DateFormat.MEDIUM,
                DateFormat.SHORT
            ).format(Date(item.optLong("triggerAt")))
            val repeat = when (item.optString("repeatType")) {
                "daily" -> " (repeats daily)"
                "weekly" -> " (repeats weekly)"
                "monthly" -> " (repeats monthly)"
                else -> ""
            }
            "${index + 1}. ${item.optString("task")} — $date$repeat"
        }

        val remaining = entries.size - lines.size
        return "Your saved reminders: " + lines.joinToString(". ") +
            if (remaining > 0) ". And $remaining more." else "."
    }

    fun cancel(context: Context, rawCommand: String): String {
        val command = normalize(rawCommand)
        val target = command.removePrefix("cancel reminder").trim()

        if (target.isBlank()) {
            return "Tell me which reminder to cancel. For example, cancel reminder to call Mum."
        }

        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val matches = prefs.all.entries.filter { entry ->
            if (!entry.key.startsWith(PREFIX) || entry.value !is String) {
                false
            } else {
                try {
                    val item = JSONObject(entry.value as String)
                    val id = item.optInt("id").toString()
                    val task = item.optString("task").lowercase(Locale.ROOT)
                    target == id || task.contains(target)
                } catch (_: Exception) {
                    false
                }
            }
        }

        if (matches.isEmpty()) return "I couldn't find a matching reminder."

        if (matches.size > 1) {
            return "I found more than one matching reminder. Say show my reminders and cancel using a more specific task."
        }

        val key = matches.first().key
        val id = key.removePrefix(PREFIX).toIntOrNull()
            ?: return "I couldn't identify that reminder."

        cancelAlarm(context, id)
        prefs.edit().remove(key).apply()
        return "Reminder cancelled."
    }

    fun cancelAll(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val keys = prefs.all.keys.filter { it.startsWith(PREFIX) }

        if (keys.isEmpty()) return "You don't have any reminders to cancel."

        keys.forEach { key ->
            key.removePrefix(PREFIX).toIntOrNull()?.let {
                cancelAlarm(context, it)
            }
        }

        prefs.edit().apply {
            keys.forEach { remove(it) }
        }.apply()

        return "All saved reminders have been cancelled."
    }

    fun openExactAlarmSettings(context: Context): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return "Your Android version does not require special exact-alarm access."
        }

        val alarm = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        if (alarm.canScheduleExactAlarms()) {
            return "Exact reminders are already enabled."
        }

        return try {
            val intent = Intent(
                Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            "Please allow HEY SOREX to schedule exact alarms in Android settings."
        } catch (_: Exception) {
            "Please open Android Settings, find HEY SOREX, and check its Alarms and reminders access."
        }
    }

    fun restoreAll(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.all.forEach { (key, value) ->
            if (key.startsWith(PREFIX) && value is String) {
                try {
                    val item = JSONObject(value)
                    val id = item.optInt("id")
                    if (id > 0) scheduleRecord(context, id, item)
                } catch (_: Exception) {
                    // Ignore a damaged reminder entry and continue restoring others.
                }
            }
        }
    }

    fun onTriggered(context: Context, id: Int): String? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = PREFIX + id
        val saved = prefs.getString(key, null) ?: return null

        return try {
            val item = JSONObject(saved)
            val task = item.optString("task", "Your reminder is due.")
            val repeat = item.optString("repeatType")

            if (repeat.isBlank()) {
                prefs.edit().remove(key).apply()
            } else {
                val next = nextRepeatTime(item, ZonedDateTime.now())
                    ?: run {
                        prefs.edit().remove(key).apply()
                        return task
                    }

                item.put("triggerAt", next.toInstant().toEpochMilli())
                prefs.edit().putString(key, item.toString()).apply()
                scheduleRecord(context, id, item)
            }
            task
        } catch (_: Exception) {
            prefs.edit().remove(key).apply()
            null
        }
    }

    private fun scheduleRecord(
        context: Context,
        id: Int,
        item: JSONObject
    ): Boolean {
        val intent = Intent(context, ReminderReceiver::class.java)
            .putExtra("reminder_id", id)

        val pending = PendingIntent.getBroadcast(
            context,
            id,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val alarm = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val triggerAt = item.optLong("triggerAt")
        val exactAllowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            alarm.canScheduleExactAlarms()

        if (exactAllowed) {
            alarm.setExactAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                triggerAt,
                pending
            )
        } else {
            alarm.setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                triggerAt,
                pending
            )
        }
        return exactAllowed
    }

    private fun cancelAlarm(context: Context, id: Int) {
        val intent = Intent(context, ReminderReceiver::class.java)
        val pending = PendingIntent.getBroadcast(
            context,
            id,
            intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (pending != null) {
            val alarm = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            alarm.cancel(pending)
            pending.cancel()
        }
    }

    private fun nextRepeatTime(
        item: JSONObject,
        now: ZonedDateTime
    ): ZonedDateTime? {
        val hour = item.optInt("repeatHour", -1)
        val minute = item.optInt("repeatMinute", -1)
        if (hour !in 0..23 || minute !in 0..59) return null

        return when (item.optString("repeatType")) {
            "daily" -> {
                var next = now.withHour(hour).withMinute(minute)
                    .withSecond(0).withNano(0)
                if (!next.isAfter(now)) next = next.plusDays(1)
                next
            }

            "weekly" -> {
                val day = item.optInt("repeatDay", -1)
                if (day !in 1..7) return null
                var next = now.with(
                    TemporalAdjusters.nextOrSame(DayOfWeek.of(day))
                ).withHour(hour).withMinute(minute).withSecond(0).withNano(0)
                if (!next.isAfter(now)) next = next.plusWeeks(1)
                next
            }

            "monthly" -> {
                val day = item.optInt("repeatMonthDay", -1)
                if (day !in 1..31) return null
                var month = YearMonth.from(now)
                var next = monthDate(month, day, hour, minute)
                if (!next.isAfter(now)) {
                    month = month.plusMonths(1)
                    next = monthDate(month, day, hour, minute)
                }
                next
            }

            else -> null
        }
    }

    private fun parsePlan(
        prefix: String,
        task: String,
        now: ZonedDateTime
    ): Plan? {
        val relative = Regex(
            """^remind me in (\d+) (seconds?|minutes?|hours?|days?)$"""
        ).find(prefix)

        if (relative != null) {
            val amount = relative.groupValues[1].toLongOrNull() ?: return null
            if (amount !in 1..36500) return null
            val unit = relative.groupValues[2]
            val seconds = when {
                unit.startsWith("second") -> amount
                unit.startsWith("minute") -> amount * 60
                unit.startsWith("hour") -> amount * 3600
                else -> amount * 86400
            }
            return Plan(task, now.plusSeconds(seconds))
        }

        Regex("""^remind me (?:every day|daily) at (.+)$""")
            .find(prefix)?.let { match ->
                val time = parseTime(match.groupValues[1]) ?: return null
                var next = now.withHour(time.first).withMinute(time.second)
                    .withSecond(0).withNano(0)
                if (!next.isAfter(now)) next = next.plusDays(1)
                return Plan(task, next, "daily")
            }

        val weekly = Regex(
            """^remind me (?:every |every week on )(monday|tuesday|wednesday|thursday|friday|saturday|sunday) at (.+)$"""
        ).find(prefix)

        if (weekly != null) {
            val day = dayNumber(weekly.groupValues[1]) ?: return null
            val time = parseTime(weekly.groupValues[2]) ?: return null
            var next = now.with(TemporalAdjusters.nextOrSame(DayOfWeek.of(day)))
                .withHour(time.first).withMinute(time.second)
                .withSecond(0).withNano(0)
            if (!next.isAfter(now)) next = next.plusWeeks(1)
            return Plan(task, next, "weekly", repeatDay = day)
        }

        val monthly = Regex(
            """^remind me every month on the (\d{1,2})(?:st|nd|rd|th)? at (.+)$"""
        ).find(prefix)

        if (monthly != null) {
            val day = monthly.groupValues[1].toIntOrNull() ?: return null
            if (day !in 1..31) return null
            val time = parseTime(monthly.groupValues[2]) ?: return null
            var month = YearMonth.from(now)
            var next = monthDate(month, day, time.first, time.second)
            if (!next.isAfter(now)) {
                month = month.plusMonths(1)
                next = monthDate(month, day, time.first, time.second)
            }
            return Plan(task, next, "monthly", repeatMonthDay = day)
        }

        Regex("""^remind me tomorrow at (.+)$""").find(prefix)?.let { match ->
            val time = parseTime(match.groupValues[1]) ?: return null
            return Plan(
                task,
                now.plusDays(1).withHour(time.first)
                    .withMinute(time.second).withSecond(0).withNano(0)
            )
        }

        val weekday = Regex(
            """^remind me on (monday|tuesday|wednesday|thursday|friday|saturday|sunday) at (.+)$"""
        ).find(prefix)

        if (weekday != null) {
            val day = dayNumber(weekday.groupValues[1]) ?: return null
            val time = parseTime(weekday.groupValues[2]) ?: return null
            var next = now.with(TemporalAdjusters.nextOrSame(DayOfWeek.of(day)))
                .withHour(time.first).withMinute(time.second)
                .withSecond(0).withNano(0)
            if (!next.isAfter(now)) next = next.plusWeeks(1)
            return Plan(task, next)
        }

        Regex("""^remind me at (.+)$""").find(prefix)?.let { match ->
            val time = parseTime(match.groupValues[1]) ?: return null
            var next = now.withHour(time.first).withMinute(time.second)
                .withSecond(0).withNano(0)
            if (!next.isAfter(now)) next = next.plusDays(1)
            return Plan(task, next)
        }

        return null
    }

    private fun parseTime(raw: String): Pair<Int, Int>? {
        val cleaned = raw.trim()
            .replace(Regex("""\b(a|p)\s*m\b"""), "$1m")
            .replace(" ", "")

        val match = Regex("""^(\d{1,2})(?::(\d{2}))?(am|pm)?$""")
            .find(cleaned) ?: return null

        var hour = match.groupValues[1].toIntOrNull() ?: return null
        val minute = match.groupValues[2].ifBlank { "0" }.toIntOrNull() ?: return null
        val suffix = match.groupValues[3]

        if (minute !in 0..59) return null
        if (suffix.isNotEmpty()) {
            if (hour !in 1..12) return null
            if (suffix == "am") {
                if (hour == 12) hour = 0
            } else if (hour != 12) {
                hour += 12
            }
        } else if (hour !in 0..23) return null

        return hour to minute
    }

    private fun canonicalizeReminder(raw: String): String {
        var command = normalize(raw)
            .replace("’", "'")
            .replace("don't", "dont")
            .replace("don t", "dont")

        // Preserve relative time after "I need you to remind me".
        val reminderTimeLeadIn = Regex("""^i need you to remind me\s+(in|after)\s+""")
        val reminderTimeMatch = reminderTimeLeadIn.find(command)
        if (reminderTimeMatch != null) {
            command = reminderTimeLeadIn.replaceFirst(
                command,
                "remind me ${reminderTimeMatch.groupValues[1]} "
            )
        }

        // Convert common natural-language reminder introductions.
        val leadIns = listOf(
            Regex("""^i need you to remind me(?:\s+to)?\s+"""),
            Regex("""^(?:dont) let me forget to\s+"""),
            Regex("""^remember to\s+"""),
            Regex("""^i need a reminder to\s+"""),
            Regex("""^set a reminder to\s+"""),
            Regex("""^reminder to\s+""")
        )

        for (pattern in leadIns) {
            if (pattern.containsMatchIn(command)) {
                command = pattern.replaceFirst(command, "remind me to ")
                break
            }
        }

        // Accept the time at the end:
        // "remind me to call Mum in ten minutes".
        val suffixPattern = Regex(
            """^remind me to (.+?)\s+(?:in|after)\s+([a-z0-9]+(?:\s+[a-z0-9]+)?)\s+(seconds?|minutes?|hours?|days?)$"""
        )
        val suffixMatch = suffixPattern.matchEntire(command)

        if (suffixMatch != null) {
            val task = suffixMatch.groupValues[1].trim()
            val amount = spokenNumber(suffixMatch.groupValues[2])
            val unit = suffixMatch.groupValues[3]

            if (task.isNotBlank() && amount != null) {
                return "remind me in $amount $unit to $task"
            }
        }

        // Accept "after ten minutes" as well as "in ten minutes".
        val leadTimePattern = Regex(
            """^remind me (?:in|after)\s+([a-z0-9]+(?:\s+[a-z0-9]+)?)\s+(seconds?|minutes?|hours?|days?)\s+to\s+(.+)$"""
        )
        val leadTimeMatch = leadTimePattern.matchEntire(command)

        if (leadTimeMatch != null) {
            val amount = spokenNumber(leadTimeMatch.groupValues[1])
            val unit = leadTimeMatch.groupValues[2]
            val task = leadTimeMatch.groupValues[3].trim()

            if (amount != null && task.isNotBlank()) {
                return "remind me in $amount $unit to $task"
            }
        }

        return command
    }

    private fun spokenNumber(value: String): Int? {
        value.toIntOrNull()?.let {
            return if (it in 1..999) it else null
        }

        val smallNumbers = mapOf(
            "a" to 1, "an" to 1,
            "one" to 1, "two" to 2, "three" to 3,
            "four" to 4, "five" to 5, "six" to 6,
            "seven" to 7, "eight" to 8, "nine" to 9,
            "ten" to 10, "eleven" to 11, "twelve" to 12,
            "thirteen" to 13, "fourteen" to 14, "fifteen" to 15,
            "sixteen" to 16, "seventeen" to 17, "eighteen" to 18,
            "nineteen" to 19
        )

        val tens = mapOf(
            "twenty" to 20, "thirty" to 30,
            "forty" to 40, "fifty" to 50,
            "sixty" to 60
        )

        val words = value.trim().split(Regex("""\s+"""))

        if (words.size == 1) {
            return smallNumbers[words[0]] ?: tens[words[0]]
        }

        if (words.size == 2) {
            val base = tens[words[0]] ?: return null
            val extra = smallNumbers[words[1]] ?: return null
            if (extra !in 1..9) return null
            return base + extra
        }

        return null
    }

    private fun normalize(value: String): String {
        return value.lowercase(Locale.ROOT)
            .replace(".", "")
            .replace(",", " ")
            .replace(Regex("""\b(a|p)\s*m\b"""), "$1m")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun dayNumber(name: String): Int? = when (name) {
        "monday" -> 1
        "tuesday" -> 2
        "wednesday" -> 3
        "thursday" -> 4
        "friday" -> 5
        "saturday" -> 6
        "sunday" -> 7
        else -> null
    }

    private fun monthDate(
        month: YearMonth,
        requestedDay: Int,
        hour: Int,
        minute: Int
    ): ZonedDateTime {
        return month.atDay(requestedDay.coerceAtMost(month.lengthOfMonth()))
            .atTime(LocalTime.of(hour, minute))
            .atZone(java.time.ZoneId.systemDefault())
    }

    private fun helpMessage(): String {
        return "Try: remind me in 20 minutes to call Mum; " +
            "remind me tomorrow at 8 AM to call Mum; " +
            "remind me at 6 PM to take my medicine; " +
            "remind me on Friday at 4 PM to attend a meeting; " +
            "remind me every day at 7 AM to exercise; " +
            "remind me every Monday at 9 AM to attend a meeting; " +
            "or remind me every month on the 5th at 8 AM to pay rent."
    }
}
