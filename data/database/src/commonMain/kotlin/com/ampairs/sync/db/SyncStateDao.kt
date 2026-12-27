package com.ampairs.sync.db

import androidx.room3.Dao
import androidx.room3.Query
import androidx.room3.Transaction
import androidx.room3.Upsert
import com.ampairs.sync.SyncEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface SyncStateDao {
    @Query("SELECT * FROM entity_sync_state")
    fun observeAll(): Flow<List<SyncStateEntity>>

    @Query("SELECT * FROM entity_sync_state WHERE entityName = :entity")
    fun observe(entity: SyncEntity): Flow<SyncStateEntity?>

    @Query("SELECT * FROM entity_sync_state")
    suspend fun getAll(): List<SyncStateEntity>

    @Query("SELECT * FROM entity_sync_state WHERE statusName IN ('PENDING_PUSH', 'PENDING_PULL', 'FAILED')")
    suspend fun getPending(): List<SyncStateEntity>

    @Upsert
    suspend fun upsert(state: SyncStateEntity)

    /**
     * Persist status/progress fields only — never touches `lastSyncedAtIso`. Used for every
     * routine status transition (syncing/idle/pending/failed) so the pull checkpoint written by a
     * delegate's `pull()` is never clobbered by a status update that runs right after it.
     *
     * A row that is PENDING_PUSH stays PENDING_PUSH whatever [status] says: only [completePush] may
     * clear it, so a finished pull can't make the app forget local writes. For the same reason an
     * existing row keeps its `updatedAt`, which identifies the latest [markPendingPush].
     */
    @Query(
        """
        INSERT INTO entity_sync_state (entityName, statusName, lastSyncedAt, lastSyncedAtIso, pendingCount, errorMessage, updatedAt)
        VALUES (:entity, :status, :lastSyncedAt, NULL, :pendingCount, :errorMessage, :now)
        ON CONFLICT(entityName) DO UPDATE SET
            statusName = CASE WHEN statusName = 'PENDING_PUSH' THEN 'PENDING_PUSH' ELSE :status END,
            lastSyncedAt = :lastSyncedAt,
            pendingCount = :pendingCount,
            errorMessage = :errorMessage
        """
    )
    suspend fun upsertStatus(
        entity: SyncEntity,
        status: SyncPersistStatus,
        lastSyncedAt: Long?,
        pendingCount: Int,
        errorMessage: String?,
        now: Long,
    )

    @Query("SELECT lastSyncedAtIso FROM entity_sync_state WHERE entityName = :entity")
    suspend fun getLastSyncedAtIso(entity: SyncEntity): String?

    @Query("UPDATE entity_sync_state SET lastSyncedAtIso = :iso WHERE entityName = :entity")
    suspend fun setLastSyncedAtIso(entity: SyncEntity, iso: String)

    /**
     * Mark an entity as PENDING_PUSH so CentralSyncService's reactive observer fires an
     * automatic bulk push. Upsert that preserves `lastSyncedAtIso` (never wipes the pull
     * checkpoint). Repositories call this after any local write instead of touching the API.
     *
     * `updatedAt` always increases, even when the clock doesn't, so every call is a distinct request
     * that the observer sees and that [completePush] can tell apart from an earlier one.
     */
    @Query(
        """
        INSERT INTO entity_sync_state (entityName, statusName, lastSyncedAt, lastSyncedAtIso, pendingCount, errorMessage, updatedAt)
        VALUES (:entity, 'PENDING_PUSH', NULL, NULL, 0, NULL, :now)
        ON CONFLICT(entityName) DO UPDATE SET statusName = 'PENDING_PUSH', updatedAt = MAX(:now, updatedAt + 1)
        """
    )
    suspend fun markPendingPush(entity: SyncEntity, now: Long)

    /** The latest unfulfilled [markPendingPush] of [entity], or null when no push is pending. */
    suspend fun pendingPushRequest(entity: SyncEntity): Long? =
        getAll().firstOrNull { it.entityName == entity && it.statusName == SyncPersistStatus.PENDING_PUSH }?.updatedAt

    /**
     * Record a successful push. [request] is the [pendingPushRequest] read before the push started.
     *
     * @return false, changing nothing, when something was written locally since then: that write may
     * not have been part of the push, so the entity stays PENDING_PUSH.
     */
    @Transaction
    suspend fun completePush(entity: SyncEntity, request: Long?, now: Long): Boolean {
        val current = getAll().firstOrNull { it.entityName == entity }
            ?: SyncStateEntity(entity, SyncPersistStatus.IDLE, updatedAt = now)
        val pushPending = current.statusName == SyncPersistStatus.PENDING_PUSH
        if (pushPending && current.updatedAt != request) return false
        upsert(
            current.copy(
                statusName = if (pushPending) SyncPersistStatus.IDLE else current.statusName,
                lastSyncedAt = now,
                pendingCount = 0,
                errorMessage = null,
            )
        )
        return true
    }

    @Query("DELETE FROM entity_sync_state")
    suspend fun deleteAll()
}
