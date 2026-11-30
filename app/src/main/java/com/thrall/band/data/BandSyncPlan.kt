package com.thrall.band.data

import java.time.Instant
import java.time.ZoneId

internal enum class SyncDataset(
    val label: String, val historyDays: Long = 0, val overlapSeconds: Long = 3_600,
    val firstSyncDays: Long = historyDays
) {
    DAILY("每日活动"), WORKOUT("锻炼记录", 30, 86_400), RECOVERY("恢复心率", 30, 86_400),
    MOTION("活动与健康明细", 30), INTENSITY("活动强度", 30),
    SLEEP("科学睡眠", 7, 86_400), HRV("心率变异性", 30),
    STRESS("压力", 30, firstSyncDays = 1), BODY_ENERGY("身体能量", 30)
}

internal val healthDatasets = setOf(
    SyncDataset.DAILY, SyncDataset.MOTION, SyncDataset.INTENSITY,
    SyncDataset.SLEEP, SyncDataset.HRV, SyncDataset.STRESS, SyncDataset.BODY_ENERGY
)

internal fun datasetsForReport(bits: Long): Set<SyncDataset> = buildSet {
    if (bits and 0x103L != 0L) {
        addAll(setOf(SyncDataset.DAILY, SyncDataset.MOTION, SyncDataset.INTENSITY, SyncDataset.HRV, SyncDataset.STRESS))
    }
    // The 0x03 combination requests ordinary sleep, which uses a separate source.
    if (bits and 0x04L != 0L) add(SyncDataset.SLEEP)
    if (bits and 0x08L != 0L) add(SyncDataset.WORKOUT)
    if (bits and 0x20L != 0L) add(SyncDataset.RECOVERY)
    if (bits and 0x2000L != 0L) add(SyncDataset.STRESS)
    if (bits and 0x10000L != 0L) add(SyncDataset.HRV)
    if (bits and 0x20000L != 0L) add(SyncDataset.MOTION)
    if (bits and 0x0200L != 0L) add(SyncDataset.BODY_ENERGY)
}

internal enum class SyncOutcome { READ, EMPTY, UNSUPPORTED, FAILED }

internal data class SyncReport(
    val connected: Boolean,
    val outcomes: Map<SyncDataset, SyncOutcome> = emptyMap()
)

internal enum class ForegroundStepPull { RECENT, BELOW_STEP_THRESHOLD, STEP_DELTA_MET, ELAPSED_ONLY }

internal fun foregroundStepPull(lastConfirmed: Long?, now: Long, storedSteps: Long?, watchSteps: Long?): ForegroundStepPull {
    if (lastConfirmed == null || now - lastConfirmed < 5_400) return ForegroundStepPull.RECENT
    if (storedSteps == null || watchSteps == null || watchSteps < storedSteps) return ForegroundStepPull.ELAPSED_ONLY
    return if (watchSteps - storedSteps >= 100) ForegroundStepPull.STEP_DELTA_MET
        else ForegroundStepPull.BELOW_STEP_THRESHOLD
}

internal fun incrementalWindows(
    dataset: SyncDataset, confirmedThrough: Long?, now: Long, zone: ZoneId
): Sequence<LongRange> {
    val today = Instant.ofEpochSecond(now).atZone(zone).toLocalDate()
    val usableCursor = confirmedThrough?.takeIf { it <= now }
    val days = if (usableCursor == null) dataset.firstSyncDays else dataset.historyDays
    val first = today.minusDays(days).atStartOfDay(zone).toEpochSecond()
    val start = usableCursor?.let { maxOf(first, it - dataset.overlapSeconds) } ?: first
    val windowSize = when (dataset) {
        SyncDataset.BODY_ENERGY -> 32 * 86_400L
        SyncDataset.WORKOUT, SyncDataset.RECOVERY -> 30 * 86_400L
        SyncDataset.SLEEP, SyncDataset.STRESS -> 2 * 86_400L
        else -> 7 * 86_400L
    }
    return sequence {
        var from = start
        while (from <= now) {
            val until = minOf(now, from + windowSize - 1)
            yield(from..until)
            from = until + 1
        }
    }
}
