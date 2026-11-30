package com.thrall.band.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal val SleepSessionEntity.asleepMinutes: Int
    get() = deepMinutes + lightMinutes + remMinutes

internal data class SleepTimeline(
    val startSec: Long,
    val endSec: Long,
    val segments: List<SleepSegmentEntity>
)

internal fun sleepTimeline(session: SleepSessionEntity, segments: List<SleepSegmentEntity>): SleepTimeline? {
    val stages = segments.filter { it.stageCode in 0..3 && it.durationSec > 0 }
    val start = session.sleepStartSec.takeIf { it > 0 } ?: stages.minOfOrNull { it.startEpochSec } ?: return null
    val end = session.sleepEndSec.takeIf { it > start }
        ?: stages.maxOfOrNull { it.startEpochSec + it.durationSec } ?: return null
    if (end <= start) return null
    val clipped = stages.mapNotNull { segment ->
        val from = maxOf(start, segment.startEpochSec)
        val to = minOf(end, segment.startEpochSec + segment.durationSec)
        if (to <= from) null else segment.copy(startEpochSec = from, durationSec = (to - from).toInt())
    }.sortedBy { it.startEpochSec }
    return SleepTimeline(start, end, clipped)
}

internal data class SleepHrvAverage(val rmssd: Double, val sdnn: Double, val usesStages: Boolean)

internal fun SleepTimeline.averageHrv(samples: List<HrvSampleEntity>): SleepHrvAverage? {
    val asleep = segments.filter { it.stageCode in 1..3 }
    val valid = samples.filter { sample ->
        if (sample.endEpochSec < sample.startEpochSec || sample.rmssd !in 0.5f..500f || sample.sdnn !in 0.5f..500f) {
            return@filter false
        }
        val time = sample.startEpochSec + (sample.endEpochSec - sample.startEpochSec) / 2
        time in startSec until endSec && (segments.isEmpty() ||
            asleep.any { time in it.startEpochSec until (it.startEpochSec + it.durationSec) })
    }
    if (valid.isEmpty()) return null
    return SleepHrvAverage(valid.map { it.rmssd }.average(), valid.map { it.sdnn }.average(), segments.isNotEmpty())
}

internal fun List<SleepSessionEntity>.mainSleepsByWakeDay(zone: ZoneId): Map<LocalDate, SleepSessionEntity> =
    filter { it.asleepMinutes > 0 }.groupBy { session ->
        val wake = session.sleepEndSec.takeIf { it > 0 } ?: session.sessionDaySec
        Instant.ofEpochSecond(wake).atZone(zone).toLocalDate()
    }.mapValues { (_, sessions) -> sessions.maxWith(compareBy({ it.asleepMinutes }, { it.sleepEndSec })) }
