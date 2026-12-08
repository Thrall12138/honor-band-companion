package com.thrall.band.calendar

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import com.thrall.band.ble.protocol.DailyScheduleSummary
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlin.math.abs

internal data class CalendarScheduleEvent(
    val eventId: Long,
    val title: String?,
    val location: String?,
    val dtStartMillis: Long,
    val dtEndMillis: Long,
    val allDay: Boolean,
    val conflictTag: Int = 0,
    val reminderMinutes: List<Int> = emptyList()
)

internal object CalendarScheduleBuilder {
    private val basicDate: DateTimeFormatter = DateTimeFormatter.BASIC_ISO_DATE
    private val utcStamp: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")
        .withZone(ZoneOffset.UTC)
    private const val SCHEDULE_PREFIX = "HonorCalendarSchedule"

    fun formatDate(date: LocalDate): String = date.format(basicDate)

    fun foldIcsString(value: String): String =
        value.replace("\r\n", "\n").replace("\n", "\r\n ")

    fun formatAlarmTrigger(minutes: Int): String = when {
        minutes == 0 -> "P"
        minutes > 0 -> "-${minutes}M"
        else -> "+${abs(minutes)}M"
    }

    fun buildEmptyVCalendarBytes(): ByteArray =
        "BEGIN:VCALENDAR\nVERSION:2.0\nEND:VCALENDAR".encodeToByteArray()

    fun buildIcsBytes(events: List<CalendarScheduleEvent>): ByteArray {
        if (events.isEmpty()) return ByteArray(0)
        val out = StringBuilder()
        out.append("BEGIN:VCALENDAR\n")
        out.append("VERSION:2.0\n")
        for (event in events) {
            out.append("BEGIN:VEVENT\n")
            if (!event.title.isNullOrEmpty()) {
                out.append("SUMMARY:").append(foldIcsString(event.title)).append('\n')
            }
            out.append("EVENTID:").append(event.eventId).append('\n')
            if (event.allDay) {
                out.append("DTSTART;VALUE=DATE:")
                    .append(formatDate(Instant.ofEpochMilli(event.dtStartMillis).atZone(ZoneOffset.UTC).toLocalDate()))
                    .append('\n')
                if (event.dtEndMillis > 0L) {
                    out.append("DTEND;VALUE=DATE:")
                        .append(formatDate(Instant.ofEpochMilli(event.dtEndMillis).atZone(ZoneOffset.UTC).toLocalDate()))
                        .append('\n')
                }
            } else {
                out.append("DTSTART:")
                    .append(utcStamp.format(Instant.ofEpochMilli(event.dtStartMillis)))
                    .append('\n')
                if (event.dtEndMillis > 0L) {
                    out.append("DTEND:")
                        .append(utcStamp.format(Instant.ofEpochMilli(event.dtEndMillis)))
                        .append('\n')
                }
            }
            if (!event.location.isNullOrEmpty()) {
                out.append("LOCATION:").append(foldIcsString(event.location)).append('\n')
            }
            out.append("PRIORITY:").append(event.conflictTag).append('\n')
            if (event.reminderMinutes.isNotEmpty()) {
                out.append("BEGIN:VALARM\n")
                out.append("ACTION:AUDIO\n")
                for (minutes in event.reminderMinutes) {
                    out.append("TRIGGER:").append(formatAlarmTrigger(minutes)).append('\n')
                }
                out.append("END:VALARM\n")
            }
            out.append("END:VEVENT\n")
        }
        out.append("END:VCALENDAR")
        return out.toString().encodeToByteArray()
    }

    fun buildDailyScheduleSummary(date: LocalDate, events: List<CalendarScheduleEvent>): DailyScheduleSummary {
        val dateStr = formatDate(date)
        if (events.isEmpty()) return DailyScheduleSummary(dateStr, 0)
        val icsBytes = buildIcsBytes(events)
        val digest = MessageDigest.getInstance("SHA-256").digest(icsBytes)
        return DailyScheduleSummary(dateStr, events.size, icsBytes, digest)
    }

    /**
     * Maps a band `28 01` filename (`"yyyyMMdd.ics"`, `"yyyyMMdd"`, or `"HonorCalendarSchedule<index>.ics"`)
     * to a 0..6 day offset relative to [today].
     */
    fun resolveScheduleDayIndex(requestedName: String, today: LocalDate): Pair<Int, LocalDate>? {
        val stem = requestedName.trim().removeSuffix(".ics")
        if (stem.startsWith(SCHEDULE_PREFIX)) {
            val idx = stem.removePrefix(SCHEDULE_PREFIX).toIntOrNull() ?: return null
            return if (idx in 0..6) idx to today.plusDays(idx.toLong()) else null
        }
        if (stem.length == 8 && stem.all(Char::isDigit)) {
            val targetDate = runCatching { LocalDate.parse(stem, basicDate) }.getOrNull() ?: return null
            val idx = ChronoUnit.DAYS.between(today, targetDate).toInt()
            return if (idx in 0..6) idx to targetDate else null
        }
        return null
    }

    /**
     * Checks whether a calendar instance overlaps [date]. Android `CalendarContract` stores
     * all-day event bounds in UTC midnight, whereas timed events use instant epoch millis.
     */
    fun eventMatchesDate(
        beginMillis: Long,
        endMillis: Long,
        allDay: Boolean,
        date: LocalDate,
        zone: ZoneId
    ): Boolean {
        val zoneId = if (allDay) ZoneOffset.UTC else zone
        val dayStart = date.atStartOfDay(zoneId).toInstant().toEpochMilli()
        val dayEndExclusive = date.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
        return if (endMillis > beginMillis) {
            beginMillis < dayEndExclusive && endMillis > dayStart
        } else {
            beginMillis in dayStart until dayEndExclusive
        }
    }

    fun queryDailyEvents(
        context: Context,
        date: LocalDate,
        zone: ZoneId = ZoneId.systemDefault()
    ): List<CalendarScheduleEvent> {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return emptyList()
        }
        val localStart = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val localEnd = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1L
        val utcStart = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val utcEnd = date.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() - 1L
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().apply {
            ContentUris.appendId(this, minOf(localStart, utcStart))
            ContentUris.appendId(this, maxOf(localEnd, utcEnd))
        }.build()

        val resolver = context.contentResolver
        val baseProjection = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.EVENT_LOCATION,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.HAS_ALARM
        )
        val extendedProjection = baseProjection + "conflict_tag"

        val cursor = try {
            resolver.query(uri, extendedProjection, null, null, "${CalendarContract.Instances.BEGIN} ASC")
        } catch (_: RuntimeException) {
            runCatching {
                resolver.query(uri, baseProjection, null, null, "${CalendarContract.Instances.BEGIN} ASC")
            }.getOrNull()
        } ?: return emptyList()

        val rawEvents = mutableListOf<Pair<CalendarScheduleEvent, Boolean>>()
        val seenKeys = HashSet<Triple<Long, Long, Long>>()
        cursor.use { c ->
            val idxId = c.getColumnIndex(CalendarContract.Instances.EVENT_ID)
            val idxTitle = c.getColumnIndex(CalendarContract.Instances.TITLE)
            val idxLocation = c.getColumnIndex(CalendarContract.Instances.EVENT_LOCATION)
            val idxBegin = c.getColumnIndex(CalendarContract.Instances.BEGIN)
            val idxEnd = c.getColumnIndex(CalendarContract.Instances.END)
            val idxAllDay = c.getColumnIndex(CalendarContract.Instances.ALL_DAY)
            val idxHasAlarm = c.getColumnIndex(CalendarContract.Instances.HAS_ALARM)
            val idxConflict = c.getColumnIndex("conflict_tag")
            if (idxId < 0 || idxBegin < 0) return emptyList()

            while (c.moveToNext()) {
                val eventId = c.getLong(idxId)
                val begin = c.getLong(idxBegin)
                val end = if (idxEnd >= 0) c.getLong(idxEnd) else 0L
                val allDay = idxAllDay >= 0 && c.getInt(idxAllDay) == 1
                if (!eventMatchesDate(begin, end, allDay, date, zone)) continue
                if (!seenKeys.add(Triple(eventId, begin, end))) continue

                val title = idxTitle.takeIf { it >= 0 }?.let { c.getStringOrNull(it) }
                val location = idxLocation.takeIf { it >= 0 }?.let { c.getStringOrNull(it) }
                val hasAlarm = idxHasAlarm >= 0 && c.getInt(idxHasAlarm) == 1
                val conflictTag = idxConflict.takeIf { it >= 0 }?.let { c.getInt(it) } ?: 0
                rawEvents += CalendarScheduleEvent(
                    eventId = eventId,
                    title = title,
                    location = location,
                    dtStartMillis = begin,
                    dtEndMillis = end,
                    allDay = allDay,
                    conflictTag = conflictTag
                ) to hasAlarm
            }
        }

        val reminderCache = mutableMapOf<Long, List<Int>>()
        return rawEvents.map { (event, hasAlarm) ->
            if (!hasAlarm) event
            else {
                val reminders = reminderCache.getOrPut(event.eventId) { queryReminders(resolver, event.eventId) }
                event.copy(reminderMinutes = reminders)
            }
        }.sortedWith(compareBy<CalendarScheduleEvent> { it.dtStartMillis }.thenBy { it.eventId })
    }

    private fun queryReminders(resolver: android.content.ContentResolver, eventId: Long): List<Int> {
        val projection = arrayOf(CalendarContract.Reminders.MINUTES)
        val cursor = runCatching {
            resolver.query(
                CalendarContract.Reminders.CONTENT_URI,
                projection,
                "${CalendarContract.Reminders.EVENT_ID}=?",
                arrayOf(eventId.toString()),
                "${CalendarContract.Reminders.MINUTES} ASC"
            )
        }.getOrNull() ?: return emptyList()
        return cursor.use { c ->
            val idxMinutes = c.getColumnIndex(CalendarContract.Reminders.MINUTES)
            if (idxMinutes < 0) return@use emptyList()
            buildList {
                while (c.moveToNext()) add(c.getInt(idxMinutes))
            }
        }
    }

    private fun Cursor.getStringOrNull(index: Int): String? =
        if (isNull(index)) null else getString(index)
}
