package com.example.image_back.data.local

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface FingerprintDao {
    @Query(
        "SELECT * FROM fingerprint_cache WHERE mediaStoreId = :mediaStoreId " +
            "AND dateModifiedMs = :dateModifiedMs AND sizeBytes = :sizeBytes LIMIT 1",
    )
    suspend fun find(mediaStoreId: Long, dateModifiedMs: Long, sizeBytes: Long): FingerprintEntity?

    @Query("SELECT * FROM fingerprint_cache")
    suspend fun getAll(): List<FingerprintEntity>

    @Upsert
    suspend fun upsert(entity: FingerprintEntity)
}

@Dao
interface StatusCacheDao {
    @Query("SELECT * FROM media_status_cache WHERE serverBaseUrl = :serverBaseUrl AND albumName = :albumName")
    suspend fun forAlbum(serverBaseUrl: String, albumName: String): List<StatusCacheEntity>

    @Upsert
    suspend fun upsertAll(entities: List<StatusCacheEntity>)
}

@Dao
interface OperationDao {
    @Transaction
    @Query("SELECT * FROM pending_operations WHERE localId = :localId LIMIT 1")
    suspend fun getWithItems(localId: String): PendingOperationWithItems?

    @Transaction
    @Query("SELECT * FROM pending_operations WHERE serverOperationId = :serverId LIMIT 1")
    suspend fun getByServerId(serverId: String): PendingOperationWithItems?

    @Transaction
    @Query("SELECT * FROM pending_operations ORDER BY createdAtMs DESC")
    fun observeAll(): Flow<List<PendingOperationWithItems>>

    @Transaction
    @Query("SELECT * FROM pending_operations ORDER BY createdAtMs DESC")
    suspend fun getAll(): List<PendingOperationWithItems>

    @Query(
        "SELECT localId FROM pending_operations WHERE localState IN (:states) AND serverBaseUrl = :baseUrl " +
            "ORDER BY createdAtMs ASC LIMIT 1",
    )
    suspend fun nextLocalId(states: List<String>, baseUrl: String): String?

    @Query("SELECT * FROM pending_operations WHERE localState IN (:states) ORDER BY createdAtMs ASC")
    suspend fun getByStates(states: List<String>): List<PendingOperationEntity>

    @Query("SELECT COUNT(*) FROM pending_operations WHERE localState NOT IN ('TERMINAL', 'FAILED')")
    suspend fun activeCount(): Int

    @Query(
        "SELECT COUNT(*) FROM pending_operations WHERE localState NOT IN ('TERMINAL', 'FAILED') " +
            "AND serverBaseUrl != :baseUrl",
    )
    suspend fun activeCountOnOtherServer(baseUrl: String): Int

    @Query("UPDATE pending_operations SET localState = :toState, updatedAtMs = :now WHERE localState = :fromState")
    suspend fun moveAll(fromState: String, toState: String, now: Long)

    @Query(
        "UPDATE pending_operations SET localState = :toState, updatedAtMs = :now " +
            "WHERE localState = :fromState AND serverBaseUrl = :baseUrl",
    )
    suspend fun moveAllForBase(fromState: String, toState: String, baseUrl: String, now: Long)

    @Query(
        "SELECT COUNT(*) FROM pending_operations WHERE serverBaseUrl = :baseUrl AND localState IN (:states)",
    )
    suspend fun countForBaseInStates(baseUrl: String, states: List<String>): Int

    @Query("UPDATE pending_operations SET localState = :toState, updatedAtMs = :now WHERE localId = :localId")
    suspend fun setLocalState(localId: String, toState: String, now: Long)

    @Query("DELETE FROM pending_operations WHERE localId = :localId")
    suspend fun delete(localId: String)

    @Upsert
    suspend fun upsertOperation(operation: PendingOperationEntity)

    @Upsert
    suspend fun upsertItems(items: List<PendingItemEntity>)
}

@Dao
interface RestoreDao {
    @Transaction
    @Query("SELECT * FROM restore_tasks WHERE state IN ('RUNNING', 'PAUSED_SYSTEM') ORDER BY createdAtMs DESC LIMIT 1")
    fun observeActive(): Flow<RestoreTaskWithItems?>

    @Transaction
    @Query("SELECT * FROM restore_tasks WHERE state NOT IN ('RUNNING', 'PAUSED_SYSTEM') ORDER BY updatedAtMs DESC")
    fun observeFinished(): Flow<List<RestoreTaskWithItems>>

    @Transaction
    @Query("SELECT * FROM restore_tasks WHERE localId = :taskId LIMIT 1")
    suspend fun getTask(taskId: String): RestoreTaskWithItems?

    @Query("SELECT localId FROM restore_tasks WHERE serverBaseUrl = :baseUrl AND state IN ('RUNNING', 'PAUSED_SYSTEM') ORDER BY createdAtMs ASC LIMIT 1")
    suspend fun nextRunnableTaskId(baseUrl: String): String?

    @Query("SELECT * FROM restore_tasks WHERE state IN ('RUNNING', 'PAUSED_SYSTEM') ORDER BY createdAtMs ASC")
    suspend fun activeTasks(): List<RestoreTaskEntity>

    @Query("SELECT COUNT(*) FROM restore_tasks WHERE state IN ('RUNNING', 'PAUSED_SYSTEM')")
    suspend fun activeCount(): Int

    @Query("UPDATE restore_tasks SET state = :state, lastError = :lastError, updatedAtMs = :now WHERE localId = :taskId")
    suspend fun updateTask(taskId: String, state: String, lastError: String?, now: Long)

    @Query("UPDATE restore_tasks SET state = 'PAUSED_SYSTEM', updatedAtMs = :now WHERE state = 'RUNNING'")
    suspend fun pauseRunningTasks(now: Long)

    @Upsert
    suspend fun upsertTask(task: RestoreTaskEntity)

    @Upsert
    suspend fun upsertItem(item: RestoreItemEntity)

    @Upsert
    suspend fun upsertItems(items: List<RestoreItemEntity>)

    @Query("DELETE FROM restore_tasks WHERE localId = :taskId")
    suspend fun deleteTask(taskId: String)
}
