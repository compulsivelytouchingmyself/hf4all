package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ConnectionProfileDao {
    @Query("SELECT * FROM connection_profiles ORDER BY updatedAtMs DESC")
    fun observeAll(): Flow<List<ConnectionProfileEntity>>

    @Query("SELECT * FROM connection_profiles WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): ConnectionProfileEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(profile: ConnectionProfileEntity): Long

    @Update
    suspend fun update(profile: ConnectionProfileEntity)

    @Query("DELETE FROM connection_profiles WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("UPDATE connection_profiles SET hostKeyFingerprint = :fp, hostKeyAlgorithm = :alg, updatedAtMs = :now WHERE id = :id")
    suspend fun updateHostKey(id: Long, fp: String?, alg: String?, now: Long = System.currentTimeMillis())

    @Query(
        "UPDATE connection_profiles SET lastBackend = :backend, lastSpaceId = :spaceId, " +
            "lastGradioPort = :gradioPort, lastFilesPort = :filesPort, lastSharedPath = :sharedPath, " +
            "updatedAtMs = :now WHERE id = :id"
    )
    suspend fun updateLastLaunchDefaults(
        id: Long,
        backend: String,
        spaceId: String,
        gradioPort: Int,
        filesPort: Int,
        sharedPath: String,
        now: Long = System.currentTimeMillis()
    )
}

@Dao
interface SavedDeploymentDao {
    @Query("SELECT * FROM saved_deployments ORDER BY lastLaunchedAtMs DESC")
    fun observeAll(): Flow<List<SavedDeploymentEntity>>

    @Query("SELECT * FROM saved_deployments WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): SavedDeploymentEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(deployment: SavedDeploymentEntity): Long

    @Update
    suspend fun update(deployment: SavedDeploymentEntity)

    @Query("DELETE FROM saved_deployments WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query(
        "UPDATE saved_deployments SET reachedReady = :ready, gradioLocalPort = :gradioLocal, " +
            "filesLocalPort = :filesLocal, lastLaunchedAtMs = :now WHERE id = :id"
    )
    suspend fun updateReadyState(
        id: Long,
        ready: Boolean,
        gradioLocal: Int?,
        filesLocal: Int?,
        now: Long = System.currentTimeMillis()
    )
}
