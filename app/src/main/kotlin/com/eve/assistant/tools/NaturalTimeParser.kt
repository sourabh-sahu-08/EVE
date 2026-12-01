package com.eve.assistant.tools

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

data class ParsedReminder(val text: String, val atMillis: Long)

/**
 * Deterministic natural-language reminder time parser for English voice commands.
 */
object NaturalTimeParser {

    private val RELATIVE_TAIL = Regex(
        """^(?:remind me to|set a reminder to|set reminder to|create a reminder to)\s+(.+?)\s+in\s+(\d+)\s+(minute|minutes|min|mins|hour|hours|hr|hrs)$""",
        RegexOption.IGNORE_CASE
    )
    private val RELATIVE_HEAD = Regex(
        """^(?:remind me|set a reminder|set reminder|create a reminder)\s+in\s+(\d+)\s+(minute|minutes|min|mins|hour|hours|hr|hrs)\s+to\s+(.+)$""",
        RegexOption.IGNORE_CASE
    )
    private val ABSOLUTE_ISO = Regex(
        """^(?:remind me to|set a reminder to|create a reminder to)\s+(.+?)\s+on\s+(\d{4}-\d{2}-\d{2})\s+at\s+(\d{1,2}:\d{2})$""",
        RegexOption.IGNORE_CASE
    )
    private val CLOCK_TAIL = Regex(
        """^(?:remind me to|set a reminder to|set reminder to|create a reminder to)\s+(.+?)(?:\s+(today|tomorrow))?\s+(?:at|for)\s+(\d{1,2})(?:[:.](\d{2}))?\s*(a\.?m\.?|p\.?m\.?)?(?:\s+(today|tomorrow))?$""",
        RegexOption.IGNORE_CASE
    )
    private val CLOCK_HEAD = Regex(
        """^(?:remind me|set a reminder|set reminder|create a reminder)(?:\s+(today|tomorrow))?\s+(?:at|for)\s+(\d{1,2})(?:[:.](\d{2}))?\s*(a\.?m\.?|p\.?m\.?)?(?:\s+(today|tomorrow))?\s+to\s+(.+)$""",
        RegexOption.IGNORE_CASE
    )

    fun parseReminder(
        rawNormalized: String,
        nowMillis: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): ParsedReminder? {
        val clean = rawNormalized.trim().replace(Regex("""[?!.,]+$"""), "").trim()

        RELATIVE_TAIL.matchEntire(clean)?.let { m ->
            val task = m.groupValues[1].trim()
            val amount = m.groupValues[2].toIntOrNull()
            val unit = m.groupValues[3].lowercase(Locale.US)
            if (task.isNotBlank() && amount != null && amount in 1..10080) {
                val mult = if (unit.startsWith("h")) 3_600_000L else 60_000L
                return ParsedReminder(task, nowMillis + amount * mult)
            }
        }

        RELATIVE_HEAD.matchEntire(clean)?.let { m ->
            val amount = m.groupValues[1].toIntOrNull()
            val unit = m.groupValues[2].lowercase(Locale.US)
            val task = m.groupValues[3].trim()
            if (task.isNotBlank() && amount != null && amount in 1..10080) {
                val mult = if (unit.startsWith("h")) 3_600_000L else 60_000L
                return ParsedReminder(task, nowMillis + amount * mult)
            }
        }

        ABSOLUTE_ISO.matchEntire(clean)?.let { m ->
            val task = m.groupValues[1].trim()
            val dateStr = "${m.groupValues[2]} ${m.groupValues[3]}"
            val date = runCatching {
                SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).apply {
                    isLenient = false
                    this.timeZone = timeZone
                }.parse(dateStr)?.time
            }.getOrNull()
            if (task.isNotBlank() && date != null && date > nowMillis) {
                return ParsedReminder(task, date)
            }
        }

        CLOCK_TAIL.matchEntire(clean)?.let { m ->
            val task = m.groupValues[1].trim()
            val dayHint = m.groupValues[2].ifBlank { m.groupValues[6] }
            val millis = resolveClockTime(
                rawHourStr = m.groupValues[3],
                rawMinuteStr = m.groupValues[4],
                rawAmPm = m.groupValues[5],
                dayHint = dayHint,
                nowMillis = nowMillis,
                timeZone = timeZone
            )
            if (task.isNotBlank() && millis != null) {
                return ParsedReminder(task, millis)
            }
        }

        CLOCK_HEAD.matchEntire(clean)?.let { m ->
            val dayHint = m.groupValues[1].ifBlank { m.groupValues[5] }
            val task = m.groupValues[6].trim()
            val millis = resolveClockTime(
                rawHourStr = m.groupValues[2],
                rawMinuteStr = m.groupValues[3],
                rawAmPm = m.groupValues[4],
                dayHint = dayHint,
                nowMillis = nowMillis,
                timeZone = timeZone
            )
            if (task.isNotBlank() && millis != null) {
                return ParsedReminder(task, millis)
            }
        }

        return null
    }

    private fun resolveClockTime(
        rawHourStr: String,
        rawMinuteStr: String,
        rawAmPm: String,
        dayHint: String,
        nowMillis: Long,
        timeZone: TimeZone
    ): Long? {
        val rawHour = rawHourStr.toIntOrNull() ?: return null
        val minute = if (rawMinuteStr.isBlank()) 0 else (rawMinuteStr.toIntOrNull() ?: return null)
        if (minute !in 0..59) return null

        val amPm = rawAmPm.replace(".", "").lowercase(Locale.US)
        val hour24 = when {
            amPm == "pm" -> {
                if (rawHour !in 1..12) return null
                if (rawHour == 12) 12 else rawHour + 12
            }
            amPm == "am" -> {
                if (rawHour !in 1..12) return null
                if (rawHour == 12) 0 else rawHour
            }
            else -> {
                if (rawHour !in 0..23) return null
                rawHour
            }
        }

        val cal = Calendar.getInstance(timeZone).apply {
            timeInMillis = nowMillis
            set(Calendar.HOUR_OF_DAY, hour24)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }

        when (dayHint.lowercase(Locale.US)) {
            "tomorrow" -> cal.add(Calendar.DAY_OF_YEAR, 1)
            "today" -> {
                if (cal.timeInMillis <= nowMillis) return null
            }
            else -> {
                if (cal.timeInMillis <= nowMillis) {
                    cal.add(Calendar.DAY_OF_YEAR, 1)
                }
            }
        }
        return cal.timeInMillis
    }
}
