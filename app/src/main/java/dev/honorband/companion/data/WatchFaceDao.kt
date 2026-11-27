package dev.honorband.companion.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface WatchFaceDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProject(project: WatchFaceProjectEntity)

    @Query("DELETE FROM watchface_projects WHERE projectId = :projectId")
    suspend fun deleteProject(projectId: String)

    @Query("SELECT * FROM watchface_projects ORDER BY updatedAtEpochSec DESC")
    fun observeAllProjects(): Flow<List<WatchFaceProjectEntity>>

    @Query("SELECT * FROM watchface_projects WHERE projectId = :projectId LIMIT 1")
    suspend fun getProject(projectId: String): WatchFaceProjectEntity?

    @Query("UPDATE watchface_projects SET slotName = :slotName, lastUploadedAtEpochSec = :uploadedAtSec WHERE projectId = :projectId")
    suspend fun markUploaded(projectId: String, slotName: String, uploadedAtSec: Long)
}
