package com.searchapk.app.ui.home

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * Short relative timestamp shared by the tabs: "Just now", "5m ago", "3h ago", "Yesterday",
 * "4d ago", then a date ("Mar 12", or "Mar 12, 2024" in another year).
 */
fun relativeTime(
    epochMillis: Long,
    nowMillis: Long,
    zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): String {
    val elapsed = nowMillis - epochMillis
    if (elapsed > -MINUTE_MS && elapsed < MINUTE_MS) return "Just now"
    if (epochMillis > nowMillis) return dateLabel(localDate(epochMillis, zone), localDate(nowMillis, zone), locale)
    val minutes = elapsed / MINUTE_MS
    if (minutes < 60) return "${minutes}m ago"
    val hours = minutes / 60
    if (hours < 24) return "${hours}h ago"
    return dayLabel(localDate(epochMillis, zone), localDate(nowMillis, zone), locale)
}

/**
 * Label for a story's `publishedDate` (ISO 8601: full timestamp, local date-time or bare date),
 * or null when it is missing or unreadable. Exa reports many dates as midnight UTC, which only
 * says which day, so those get day-level labels ("Today", "Yesterday") instead of "15h ago".
 */
fun publishedLabel(
    raw: String?,
    nowMillis: Long,
    zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): String? {
    val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val instant = parseInstant(text)
    if (instant != null) {
        val utc = instant.atOffset(ZoneOffset.UTC)
        if (utc.toLocalTime() != LocalTime.MIDNIGHT) return relativeTime(instant.toEpochMilli(), nowMillis, zone, locale)
        return dayLabel(utc.toLocalDate(), localDate(nowMillis, zone), locale)
    }
    val date = runCatching { LocalDate.parse(text.take(10)) }.getOrNull() ?: return null
    return dayLabel(date, localDate(nowMillis, zone), locale)
}

private fun parseInstant(text: String): Instant? =
    runCatching { OffsetDateTime.parse(text).toInstant() }.getOrNull()
        ?: runCatching { Instant.parse(text) }.getOrNull()
        ?: runCatching { LocalDateTime.parse(text).toInstant(ZoneOffset.UTC) }.getOrNull()

private fun dayLabel(date: LocalDate, today: LocalDate, locale: Locale): String {
    val days = ChronoUnit.DAYS.between(date, today)
    return when {
        days <= 0L && date != today -> dateLabel(date, today, locale)
        days == 0L -> "Today"
        days == 1L -> "Yesterday"
        days < 7L -> "${days}d ago"
        else -> dateLabel(date, today, locale)
    }
}

private fun dateLabel(date: LocalDate, today: LocalDate, locale: Locale): String =
    if (date.year == today.year) {
        date.format(DateTimeFormatter.ofPattern("MMM d", locale))
    } else {
        date.format(DateTimeFormatter.ofPattern("MMM d, yyyy", locale))
}

internal fun localDate(epochMillis: Long, zone: ZoneId): LocalDate =
    Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalDate()

private const val MINUTE_MS = 60_000L
