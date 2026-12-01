package com.thrall.band.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        DailySummaryEntity::class,
        MinuteSampleEntity::class,
        SleepSessionEntity::class,
        SleepSegmentEntity::class,
        WorkoutSummaryEntity::class,
        HrvSampleEntity::class,
        IntensityStateEntity::class,
        WorkoutPaceEntity::class,
        WorkoutDetailPointEntity::class,
        WorkoutRecoveryEntity::class,
        BandSyncCursorEntity::class,
        WatchFaceProjectEntity::class
    ],
    version = 4,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun bandDao(): BandDao
    abstract fun watchFaceDao(): WatchFaceDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS hrv_samples (
                        startEpochSec INTEGER NOT NULL PRIMARY KEY,
                        endEpochSec INTEGER NOT NULL,
                        algVersion INTEGER NOT NULL,
                        sdnn REAL NOT NULL,
                        rmssd REAL NOT NULL,
                        frameIndex INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS intensity_states (
                        startEpochSec INTEGER NOT NULL PRIMARY KEY,
                        endEpochSec INTEGER NOT NULL,
                        motionType INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS workout_paces (
                        recordId INTEGER NOT NULL,
                        pointIndex INTEGER NOT NULL,
                        distanceMeters INTEGER NOT NULL,
                        unit INTEGER NOT NULL,
                        paceSeconds INTEGER NOT NULL,
                        PRIMARY KEY(recordId, pointIndex)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS watchface_projects (
                        projectId TEXT NOT NULL PRIMARY KEY,
                        title TEXT NOT NULL,
                        slotName TEXT NOT NULL,
                        widthPx INTEGER NOT NULL,
                        heightPx INTEGER NOT NULL,
                        configJson TEXT NOT NULL,
                        previewPath TEXT NOT NULL,
                        bgPath TEXT NOT NULL,
                        foregroundPath TEXT,
                        fontPath TEXT,
                        depthEnabled INTEGER NOT NULL,
                        updatedAtEpochSec INTEGER NOT NULL,
                        lastUploadedAtEpochSec INTEGER
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS workout_detail_points (
                        recordId INTEGER NOT NULL,
                        epochSec INTEGER NOT NULL,
                        heartRate INTEGER,
                        speed INTEGER,
                        stepFreq INTEGER,
                        calorie INTEGER,
                        elevation INTEGER,
                        strideCm INTEGER,
                        groundContactMs INTEGER,
                        verticalOscillationMm INTEGER,
                        frameIndex INTEGER NOT NULL,
                        PRIMARY KEY(recordId, epochSec)
                    )
                    """.trimIndent()
                )
                db.execSQL("DELETE FROM hrv_samples WHERE sdnn <= 0 OR sdnn > 500 OR rmssd <= 0 OR rmssd > 500")
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS band_sync_cursors (
                        deviceKey TEXT NOT NULL, dataset TEXT NOT NULL, confirmedThrough INTEGER NOT NULL,
                        PRIMARY KEY(deviceKey, dataset)
                    )
                """.trimIndent())
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS workout_recovery_hr (
                        recordId INTEGER NOT NULL, startEpochSec INTEGER NOT NULL, endEpochSec INTEGER NOT NULL,
                        oneMinute INTEGER NOT NULL, twoMinutes INTEGER NOT NULL,
                        PRIMARY KEY(recordId, startEpochSec)
                    )
                """.trimIndent())
            }
        }

        @Volatile
        private var instance: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase =
            instance ?: synchronized(this) {
                instance ?: open(context, "honor_band_companion.db").also { instance = it }
            }

        internal fun open(context: Context, name: String): AppDatabase =
            Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, name)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                .build()
    }
}
