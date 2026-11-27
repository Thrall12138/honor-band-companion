package dev.honorband.companion.data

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
}
