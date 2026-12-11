package com.thrall.band.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.sqlite.db.SupportSQLiteQuery
import kotlinx.coroutines.flow.Flow

@Dao
interface BandDao {
    @Query("SELECT DISTINCT deviceKey FROM band_sync_cursors LIMIT 2")
    suspend fun previousSyncTargets(): List<String>

    @Query("SELECT DISTINCT deviceKey FROM band_sync_cursors")
    suspend fun allSyncTargets(): List<String>

    @Query("SELECT * FROM band_sync_cursors")
    suspend fun getAllSyncCursors(): List<BandSyncCursorEntity>

    @Query("SELECT SUM(valueInt) FROM minute_samples WHERE metricCode = 'STEPS' AND epochMinuteSec BETWEEN :start AND :end")
    suspend fun knownDaySteps(start: Long, end: Long): Long?

    @Query("SELECT MAX(confirmedThrough) FROM band_sync_cursors WHERE deviceKey = :deviceKey COLLATE NOCASE AND dataset = :dataset")
    suspend fun syncCursor(deviceKey: String, dataset: String): Long?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putSyncCursor(cursor: BandSyncCursorEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertWorkoutRecovery(records: List<WorkoutRecoveryEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun restoreWorkoutRecovery(records: List<WorkoutRecoveryEntity>): List<Long>

    @Query("SELECT * FROM workout_recovery_hr")
    suspend fun getAllWorkoutRecovery(): List<WorkoutRecoveryEntity>

    @Query("SELECT * FROM workout_recovery_hr ORDER BY recordId ASC, startEpochSec ASC LIMIT :limit")
    suspend fun getWorkoutRecoveryFirstPage(limit: Int): List<WorkoutRecoveryEntity>

    @Query(
        """SELECT * FROM workout_recovery_hr
        WHERE recordId > :afterRecordId OR (recordId = :afterRecordId AND startEpochSec > :afterStartSec)
        ORDER BY recordId ASC, startEpochSec ASC LIMIT :limit"""
    )
    suspend fun getWorkoutRecoveryAfter(afterRecordId: Int, afterStartSec: Long, limit: Int): List<WorkoutRecoveryEntity>

    @Query("""SELECT * FROM workout_recovery_hr WHERE recordId = :recordId
        AND startEpochSec BETWEEN :startSec AND :endSec ORDER BY startEpochSec DESC LIMIT 1""")
    fun observeWorkoutRecovery(recordId: Int, startSec: Long, endSec: Long): Flow<WorkoutRecoveryEntity?>

    @Query("SELECT * FROM daily_summary WHERE dayEpochSec = :daySec LIMIT 1")
    suspend fun getDailySummary(daySec: Long): DailySummaryEntity?

    @Query("UPDATE daily_summary SET restingHr = :heartRate WHERE dayEpochSec = :daySec")
    suspend fun setDailyRestingHr(daySec: Long, heartRate: Int)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun restoreDailySummaries(records: List<DailySummaryEntity>): List<Long>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun restoreSleepSessions(records: List<SleepSessionEntity>): List<Long>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun restoreHrvSamples(records: List<HrvSampleEntity>): List<Long>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun restoreWorkouts(records: List<WorkoutSummaryEntity>): List<Long>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun restoreMinuteSamples(records: List<MinuteSampleEntity>): List<Long>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun restoreSleepSegments(records: List<SleepSegmentEntity>): List<Long>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun restoreIntensityStates(records: List<IntensityStateEntity>): List<Long>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun restoreWorkoutPaces(records: List<WorkoutPaceEntity>): List<Long>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun restoreWorkoutDetailPoints(records: List<WorkoutDetailPointEntity>): List<Long>

    @Query("SELECT * FROM minute_samples")
    suspend fun getAllMinuteSamples(): List<MinuteSampleEntity>

    @Query("SELECT * FROM minute_samples ORDER BY epochMinuteSec ASC, metricCode ASC LIMIT :limit")
    suspend fun getMinuteSamplesFirstPage(limit: Int): List<MinuteSampleEntity>

    @Query(
        """SELECT * FROM minute_samples
        WHERE epochMinuteSec > :afterEpochSec OR (epochMinuteSec = :afterEpochSec AND metricCode > :afterMetricCode)
        ORDER BY epochMinuteSec ASC, metricCode ASC LIMIT :limit"""
    )
    suspend fun getMinuteSamplesAfter(afterEpochSec: Long, afterMetricCode: String, limit: Int): List<MinuteSampleEntity>

    @Query("SELECT * FROM sleep_segments")
    suspend fun getAllSleepSegments(): List<SleepSegmentEntity>

    @Query("SELECT * FROM sleep_segments ORDER BY sessionDaySec ASC, startEpochSec ASC LIMIT :limit")
    suspend fun getSleepSegmentsFirstPage(limit: Int): List<SleepSegmentEntity>

    @Query(
        """SELECT * FROM sleep_segments
        WHERE sessionDaySec > :afterDaySec OR (sessionDaySec = :afterDaySec AND startEpochSec > :afterStartSec)
        ORDER BY sessionDaySec ASC, startEpochSec ASC LIMIT :limit"""
    )
    suspend fun getSleepSegmentsAfter(afterDaySec: Long, afterStartSec: Long, limit: Int): List<SleepSegmentEntity>

    @Query("SELECT * FROM intensity_states")
    suspend fun getAllIntensityStates(): List<IntensityStateEntity>

    @Query("SELECT * FROM intensity_states ORDER BY startEpochSec ASC LIMIT :limit")
    suspend fun getIntensityStatesFirstPage(limit: Int): List<IntensityStateEntity>

    @Query("SELECT * FROM intensity_states WHERE startEpochSec > :afterStartSec ORDER BY startEpochSec ASC LIMIT :limit")
    suspend fun getIntensityStatesAfter(afterStartSec: Long, limit: Int): List<IntensityStateEntity>

    @Query("SELECT * FROM workout_paces")
    suspend fun getAllWorkoutPaces(): List<WorkoutPaceEntity>

    @Query("SELECT * FROM workout_paces ORDER BY recordId ASC, pointIndex ASC LIMIT :limit")
    suspend fun getWorkoutPacesFirstPage(limit: Int): List<WorkoutPaceEntity>

    @Query(
        """SELECT * FROM workout_paces
        WHERE recordId > :afterRecordId OR (recordId = :afterRecordId AND pointIndex > :afterPointIndex)
        ORDER BY recordId ASC, pointIndex ASC LIMIT :limit"""
    )
    suspend fun getWorkoutPacesAfter(afterRecordId: Int, afterPointIndex: Int, limit: Int): List<WorkoutPaceEntity>

    @Query("SELECT * FROM workout_detail_points")
    suspend fun getAllWorkoutDetailPoints(): List<WorkoutDetailPointEntity>

    @Query("SELECT * FROM workout_detail_points ORDER BY recordId ASC, epochSec ASC LIMIT :limit")
    suspend fun getWorkoutDetailPointsFirstPage(limit: Int): List<WorkoutDetailPointEntity>

    @Query(
        """SELECT * FROM workout_detail_points
        WHERE recordId > :afterRecordId OR (recordId = :afterRecordId AND epochSec > :afterEpochSec)
        ORDER BY recordId ASC, epochSec ASC LIMIT :limit"""
    )
    suspend fun getWorkoutDetailPointsAfter(afterRecordId: Int, afterEpochSec: Long, limit: Int): List<WorkoutDetailPointEntity>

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

    @Query("SELECT * FROM daily_summary WHERE dayEpochSec BETWEEN :startSec AND :endSec ORDER BY dayEpochSec DESC LIMIT 1")
    fun observeDailySummary(startSec: Long, endSec: Long): Flow<DailySummaryEntity?>

    @Query("SELECT * FROM minute_samples WHERE epochMinuteSec >= :startSec AND epochMinuteSec <= :endSec ORDER BY epochMinuteSec ASC")
    fun observeMinuteSamples(startSec: Long, endSec: Long): Flow<List<MinuteSampleEntity>>

    @RawQuery(observedEntities = [MinuteSampleEntity::class])
    fun observeDailyMinuteTotals(query: SupportSQLiteQuery): Flow<List<DailyMinuteTotals>>

    @RawQuery(observedEntities = [DailySummaryEntity::class, MinuteSampleEntity::class, SleepSessionEntity::class,
        HrvSampleEntity::class, WorkoutSummaryEntity::class, IntensityStateEntity::class])
    fun observeRecordedDayStarts(query: SupportSQLiteQuery): Flow<List<Long>>

    @Query("SELECT * FROM daily_summary WHERE dayEpochSec BETWEEN :startSec AND :endSec")
    fun observeSummaries(startSec: Long, endSec: Long): Flow<List<DailySummaryEntity>>

    @Query("""
        SELECT * FROM workout_summaries WHERE startEpochSec <= :endSec
            AND (startEpochSec >= :startSec OR startEpochSec + durationSec > :startSec)
        ORDER BY startEpochSec DESC
    """)
    fun observeWorkoutsOverlapping(startSec: Long, endSec: Long): Flow<List<WorkoutSummaryEntity>>

    @Query("SELECT * FROM sleep_segments WHERE sessionDaySec = :daySec ORDER BY startEpochSec ASC")
    fun observeSleepSegments(daySec: Long): Flow<List<SleepSegmentEntity>>

    @Query("SELECT * FROM workout_summaries WHERE startEpochSec BETWEEN :startSec AND :endSec ORDER BY startEpochSec DESC")
    fun observeWorkouts(startSec: Long, endSec: Long): Flow<List<WorkoutSummaryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertHrvSamples(samples: List<HrvSampleEntity>)

    @Query("DELETE FROM hrv_samples WHERE sdnn <= 0 OR sdnn > 500 OR rmssd <= 0 OR rmssd > 500")
    suspend fun deleteInvalidHrvSamples()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertIntensityStates(states: List<IntensityStateEntity>)

    @Query("SELECT * FROM intensity_states WHERE endEpochSec > :startSec AND startEpochSec <= :endSec ORDER BY startEpochSec ASC")
    fun observeIntensityStates(startSec: Long, endSec: Long): Flow<List<IntensityStateEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertWorkoutPaces(paces: List<WorkoutPaceEntity>)

    @Query("SELECT * FROM workout_paces WHERE recordId = :recordId ORDER BY pointIndex ASC")
    fun observeWorkoutPaces(recordId: Int): Flow<List<WorkoutPaceEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertWorkoutDetailPoints(points: List<WorkoutDetailPointEntity>)

    @Query("SELECT * FROM workout_detail_points WHERE recordId = :recordId ORDER BY epochSec ASC")
    fun observeWorkoutDetailPoints(recordId: Int): Flow<List<WorkoutDetailPointEntity>>

    @Query("SELECT * FROM sleep_sessions WHERE sessionDaySec = :daySec LIMIT 1")
    suspend fun getSleepSessionByDay(daySec: Long): SleepSessionEntity?

    @Query("""
        SELECT * FROM sleep_sessions
        WHERE (CASE WHEN sleepEndSec > 0 THEN sleepEndSec ELSE sessionDaySec END) BETWEEN :startSec AND :endSec
        ORDER BY (deepMinutes + lightMinutes + remMinutes) DESC, sleepEndSec DESC LIMIT 1
    """)
    fun observeSleepSessionInRange(startSec: Long, endSec: Long): Flow<SleepSessionEntity?>

    @Query("""
        SELECT * FROM sleep_sessions
        WHERE (CASE WHEN sleepEndSec > 0 THEN sleepEndSec ELSE sessionDaySec END) BETWEEN :startSec AND :endSec
    """)
    fun observeSleepSessionsInRange(startSec: Long, endSec: Long): Flow<List<SleepSessionEntity>>

    @Query("SELECT * FROM hrv_samples WHERE startEpochSec >= :startSec AND startEpochSec <= :endSec ORDER BY startEpochSec ASC")
    fun observeHrvSamplesInWindow(startSec: Long, endSec: Long): Flow<List<HrvSampleEntity>>

    @Query("SELECT * FROM hrv_samples WHERE startEpochSec < :endSec AND endEpochSec >= :startSec")
    fun observeHrvSamplesOverlapping(startSec: Long, endSec: Long): Flow<List<HrvSampleEntity>>

    @Query("SELECT * FROM daily_summary ORDER BY dayEpochSec DESC")
    suspend fun getAllDailySummaries(): List<DailySummaryEntity>

    @Query("SELECT * FROM daily_summary ORDER BY dayEpochSec DESC LIMIT :limit")
    suspend fun getDailySummariesDescFirstPage(limit: Int): List<DailySummaryEntity>

    @Query("SELECT * FROM daily_summary WHERE dayEpochSec < :beforeDaySec ORDER BY dayEpochSec DESC LIMIT :limit")
    suspend fun getDailySummariesDescBefore(beforeDaySec: Long, limit: Int): List<DailySummaryEntity>

    @Query("SELECT * FROM daily_summary ORDER BY dayEpochSec ASC LIMIT :limit")
    suspend fun getDailySummariesAscFirstPage(limit: Int): List<DailySummaryEntity>

    @Query("SELECT * FROM daily_summary WHERE dayEpochSec > :afterDaySec ORDER BY dayEpochSec ASC LIMIT :limit")
    suspend fun getDailySummariesAscAfter(afterDaySec: Long, limit: Int): List<DailySummaryEntity>

    @Query("SELECT * FROM sleep_sessions ORDER BY sessionDaySec DESC")
    suspend fun getAllSleepSessions(): List<SleepSessionEntity>

    @Query("SELECT * FROM sleep_sessions ORDER BY sessionDaySec DESC LIMIT :limit")
    suspend fun getSleepSessionsDescFirstPage(limit: Int): List<SleepSessionEntity>

    @Query("SELECT * FROM sleep_sessions WHERE sessionDaySec < :beforeDaySec ORDER BY sessionDaySec DESC LIMIT :limit")
    suspend fun getSleepSessionsDescBefore(beforeDaySec: Long, limit: Int): List<SleepSessionEntity>

    @Query("SELECT * FROM hrv_samples ORDER BY startEpochSec DESC")
    suspend fun getAllHrvSamples(): List<HrvSampleEntity>

    @Query("SELECT * FROM hrv_samples ORDER BY startEpochSec DESC LIMIT :limit")
    suspend fun getHrvSamplesDescFirstPage(limit: Int): List<HrvSampleEntity>

    @Query("SELECT * FROM hrv_samples WHERE startEpochSec < :beforeStartSec ORDER BY startEpochSec DESC LIMIT :limit")
    suspend fun getHrvSamplesDescBefore(beforeStartSec: Long, limit: Int): List<HrvSampleEntity>

    @Query("SELECT * FROM workout_summaries ORDER BY startEpochSec DESC")
    suspend fun getAllWorkouts(): List<WorkoutSummaryEntity>

    @Query("SELECT * FROM workout_summaries ORDER BY startEpochSec DESC, recordId DESC LIMIT :limit")
    suspend fun getWorkoutsDescFirstPage(limit: Int): List<WorkoutSummaryEntity>

    @Query(
        """SELECT * FROM workout_summaries
        WHERE startEpochSec < :beforeStartSec OR (startEpochSec = :beforeStartSec AND recordId < :beforeRecordId)
        ORDER BY startEpochSec DESC, recordId DESC LIMIT :limit"""
    )
    suspend fun getWorkoutsDescBefore(beforeStartSec: Long, beforeRecordId: Int, limit: Int): List<WorkoutSummaryEntity>

    @Query(
        """
        SELECT MIN(ts) FROM (
            SELECT MIN(dayEpochSec) AS ts FROM daily_summary WHERE dayEpochSec > 0
            UNION ALL
            SELECT MIN(epochMinuteSec) AS ts FROM minute_samples WHERE epochMinuteSec > 0
            UNION ALL
            SELECT MIN(startEpochSec) AS ts FROM hrv_samples
                WHERE startEpochSec > 0 AND sdnn BETWEEN 0.5 AND 500 AND rmssd BETWEEN 0.5 AND 500
            UNION ALL
            SELECT MIN(CASE WHEN sleepEndSec > 0 THEN sleepEndSec ELSE sessionDaySec END) AS ts
                FROM sleep_sessions
                WHERE (CASE WHEN sleepEndSec > 0 THEN sleepEndSec ELSE sessionDaySec END) > 0
            UNION ALL
            SELECT MIN(startEpochSec) AS ts FROM workout_summaries WHERE startEpochSec > 0
            UNION ALL
            SELECT MIN(startEpochSec) AS ts FROM intensity_states
                WHERE startEpochSec > 0 AND endEpochSec > startEpochSec
        ) WHERE ts IS NOT NULL AND ts > 0
        """
    )
    fun observeEarliestRecordedEpochSec(): Flow<Long?>
}
