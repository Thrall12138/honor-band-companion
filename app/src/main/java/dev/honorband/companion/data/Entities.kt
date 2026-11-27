package dev.honorband.companion.data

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
