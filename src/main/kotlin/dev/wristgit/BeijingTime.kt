package dev.wristgit

import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

private val beijingZone = TimeZone.getTimeZone("Asia/Shanghai")

private val isoInstant = Regex(
    """^(\d{4})-(\d{2})-(\d{2})(?:[T ](\d{2}):(\d{2})(?::(\d{2}))?(?:\.(\d+))?)?\s*(Z|[+-]\d{2}:?\d{2})?$"""
)

/** Parses an ISO-8601 timestamp or date; timestamps without a zone are treated as UTC. */
internal fun parseInstantMillis(value: String): Long? {
    val parts = isoInstant.matchEntire(value.trim())?.groupValues ?: return null
    val calendar = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US).apply { clear() }
    calendar.set(
        parts[1].toInt(), parts[2].toInt() - 1, parts[3].toInt(),
        parts[4].ifEmpty { "0" }.toInt(), parts[5].ifEmpty { "0" }.toInt(), parts[6].ifEmpty { "0" }.toInt()
    )
    if (parts[7].isNotEmpty()) calendar.set(Calendar.MILLISECOND, parts[7].take(3).padEnd(3, '0').toInt())
    val zone = parts[8]
    val offsetMinutes = if (zone.isEmpty() || zone == "Z") 0 else {
        val digits = zone.substring(1).replace(":", "")
        val minutes = digits.take(2).toInt() * 60 + digits.drop(2).toInt()
        if (zone[0] == '-') -minutes else minutes
    }
    return calendar.timeInMillis - offsetMinutes * 60_000L
}

/** UTC timestamp rendered as Beijing time (UTC+8) with minute precision, e.g. 2026-12-28 00:05. */
internal fun beijingStamp(value: String): String {
    val millis = parseInstantMillis(value) ?: return value.take(16).replace('T', ' ')
    val calendar = Calendar.getInstance(beijingZone, Locale.US).apply { timeInMillis = millis }
    return String.format(
        Locale.ROOT, "%04d-%02d-%02d %02d:%02d",
        calendar.get(Calendar.YEAR), calendar.get(Calendar.MONTH) + 1, calendar.get(Calendar.DAY_OF_MONTH),
        calendar.get(Calendar.HOUR_OF_DAY), calendar.get(Calendar.MINUTE)
    )
}

/** Date-only rendering in Beijing time (UTC+8), e.g. 2026-12-28. */
internal fun beijingDate(value: String): String {
    val millis = parseInstantMillis(value) ?: return value.take(10)
    val calendar = Calendar.getInstance(beijingZone, Locale.US).apply { timeInMillis = millis }
    return String.format(
        Locale.ROOT, "%04d-%02d-%02d",
        calendar.get(Calendar.YEAR), calendar.get(Calendar.MONTH) + 1, calendar.get(Calendar.DAY_OF_MONTH)
    )
}
