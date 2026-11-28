package com.thrall.band.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "daily_summary")
data class DailySummaryEntity(
    @PrimaryKey val dayEpochSec: Long,
    val totalSteps: Int,
    val totalCalories: Int,
    val totalDistanceMeters: Int,
    val activeMinutes: Int,
    val climbHeightMeters: Int,
    val restingHr: Int?,
    val updatedAtEpochSec: Long
)

@Entity(
    tableName = "minute_samples",
    primaryKeys = ["epochMinuteSec", "metricCode"]
)
data class MinuteSampleEntity(
    val epochMinuteSec: Long,
    val metricCode: String,
    val valueInt: Int,
    val frameIndex: Int
)

@Entity(tableName = "sleep_sessions")
data class SleepSessionEntity(
    @PrimaryKey val sessionDaySec: Long,
    val sleepStartSec: Long,
    val sleepEndSec: Long,
    val sleepScore: Int,
    val breathingScore: Int,
    val continuityScore: Int,
    val deepMinutes: Int,
    val lightMinutes: Int,
    val remMinutes: Int,
    val awakeMinutes: Int,
    val napMinutes: Int
)

@Entity(
    tableName = "sleep_segments",
    primaryKeys = ["sessionDaySec", "startEpochSec"]
)
data class SleepSegmentEntity(
    val sessionDaySec: Long,
    val startEpochSec: Long,
    val durationSec: Int,
    val stageCode: Int
)

@Entity(tableName = "workout_summaries")
data class WorkoutSummaryEntity(
    @PrimaryKey val recordId: Int,
    val sportType: Int,
    val startEpochSec: Long,
    val durationSec: Int,
    val distanceMeters: Int,
    val calories: Int,
    val avgHr: Int,
    val paceIndex: Int
)

@Entity(tableName = "hrv_samples")
data class HrvSampleEntity(
    @PrimaryKey val startEpochSec: Long,
    val endEpochSec: Long,
    val algVersion: Int,
    val sdnn: Float,
    val rmssd: Float,
    val frameIndex: Int
)

@Entity(tableName = "intensity_states")
data class IntensityStateEntity(
    @PrimaryKey val startEpochSec: Long,
    val endEpochSec: Long,
    val motionType: Int
)

@Entity(
    tableName = "workout_paces",
    primaryKeys = ["recordId", "pointIndex"]
)
data class WorkoutPaceEntity(
    val recordId: Int,
    val pointIndex: Int,
    val distanceMeters: Int,
    val unit: Int,
    val paceSeconds: Int
)

@Entity(
    tableName = "workout_detail_points",
    primaryKeys = ["recordId", "epochSec"]
)
data class WorkoutDetailPointEntity(
    val recordId: Int,
    val epochSec: Long,
    val heartRate: Int?,
    val speed: Int?,
    val stepFreq: Int?,
    val calorie: Int?,
    val elevation: Int?,
    val strideCm: Int?,
    val groundContactMs: Int?,
    val verticalOscillationMm: Int?,
    val frameIndex: Int
)

@Entity(tableName = "band_sync_cursors", primaryKeys = ["deviceKey", "dataset"])
data class BandSyncCursorEntity(val deviceKey: String, val dataset: String, val confirmedThrough: Long)

@Entity(tableName = "workout_recovery_hr", primaryKeys = ["recordId", "startEpochSec"])
data class WorkoutRecoveryEntity(
    val recordId: Int,
    val startEpochSec: Long,
    val endEpochSec: Long,
    val oneMinute: Int,
    val twoMinutes: Int
)

@Entity(tableName = "watchface_projects")
data class WatchFaceProjectEntity(
    @PrimaryKey val projectId: String,
    val title: String,
    val slotName: String,
    val widthPx: Int,
    val heightPx: Int,
    val configJson: String,
    val previewPath: String,
    val bgPath: String,
    val foregroundPath: String?,
    val fontPath: String?,
    val depthEnabled: Boolean,
    val updatedAtEpochSec: Long,
    val lastUploadedAtEpochSec: Long?
)
