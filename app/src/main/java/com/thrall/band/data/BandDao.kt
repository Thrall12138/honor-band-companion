package com.thrall.band.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface BandDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDailySummary(entity: DailySummaryEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMinuteSamples(samples: List<MinuteSampleEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSleepSession(session: SleepSessionEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSleepSegments(segments: List<SleepSegmentEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertWorkouts(workouts: List<WorkoutSummaryEntity>)

    @Query("SELECT * FROM daily_summary ORDER BY dayEpochSec DESC LIMIT 1")
    fun observeLatestDailySummary(): Flow<DailySummaryEntity?>

    @Query("SELECT * FROM minute_samples WHERE epochMinuteSec >= :startSec AND epochMinuteSec <= :endSec ORDER BY epochMinuteSec ASC")
    fun observeMinuteSamples(startSec: Long, endSec: Long): Flow<List<MinuteSampleEntity>>

    @Query("SELECT * FROM sleep_sessions ORDER BY sessionDaySec DESC LIMIT 1")
    fun observeLatestSleepSession(): Flow<SleepSessionEntity?>

    @Query("SELECT * FROM sleep_segments WHERE sessionDaySec = :daySec ORDER BY startEpochSec ASC")
    fun observeSleepSegments(daySec: Long): Flow<List<SleepSegmentEntity>>

    @Query("SELECT * FROM workout_summaries ORDER BY recordId DESC LIMIT 20")
    fun observeWorkouts(): Flow<List<WorkoutSummaryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertHrvSamples(samples: List<HrvSampleEntity>)

    @Query("SELECT * FROM hrv_samples ORDER BY startEpochSec DESC LIMIT :limit")
    fun observeRecentHrvSamples(limit: Int = 200): Flow<List<HrvSampleEntity>>

    @Query("DELETE FROM hrv_samples WHERE sdnn <= 0 OR sdnn > 500 OR rmssd <= 0 OR rmssd > 500")
    suspend fun deleteInvalidHrvSamples()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertIntensityStates(states: List<IntensityStateEntity>)

    @Query("SELECT * FROM intensity_states WHERE startEpochSec >= :startSec AND startEpochSec <= :endSec ORDER BY startEpochSec ASC")
    fun observeIntensityStates(startSec: Long, endSec: Long): Flow<List<IntensityStateEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertWorkoutPaces(paces: List<WorkoutPaceEntity>)

    @Query("SELECT * FROM workout_paces WHERE recordId = :recordId ORDER BY pointIndex ASC")
    fun observeWorkoutPaces(recordId: Int): Flow<List<WorkoutPaceEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertWorkoutDetailPoints(points: List<WorkoutDetailPointEntity>)

    @Query("SELECT * FROM workout_detail_points WHERE recordId = :recordId ORDER BY epochSec ASC")
    fun observeWorkoutDetailPoints(recordId: Int): Flow<List<WorkoutDetailPointEntity>>
}
