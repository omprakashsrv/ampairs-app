package com.ampairs.sequence.data.db.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction
import com.ampairs.sequence.data.db.entity.SequenceAllocationEntity

@Dao
interface SequenceAllocationDao {

    /** Oldest usable block for an entity type on this device (capacity remaining). */
    @Query(
        """
        SELECT * FROM sequence_allocations
        WHERE entity_type = :entityType AND device_id = :deviceId
          AND status = 'ACTIVE' AND next_available <= range_end
        ORDER BY range_start ASC
        LIMIT 1
        """
    )
    suspend fun getUsableAllocation(entityType: String, deviceId: String): SequenceAllocationEntity?

    @Query("SELECT * FROM sequence_allocations WHERE uid = :uid")
    suspend fun getByUid(uid: String): SequenceAllocationEntity?

    /** Allocations whose consumption progress has not been reported to the server yet. */
    @Query("SELECT * FROM sequence_allocations WHERE synced = 0")
    suspend fun getUnsyncedAllocations(): List<SequenceAllocationEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllocation(allocation: SequenceAllocationEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllocations(allocations: List<SequenceAllocationEntity>)

    /**
     * Settle an allocation after its progress report was accepted, taking the server's [status].
     * Does nothing if a number was issued while the report was in flight — that progress stays unsynced.
     */
    @Transaction
    suspend fun markReported(reported: SequenceAllocationEntity, status: String) {
        if (getByUid(reported.uid) != reported) return
        insertAllocation(reported.copy(status = status, synced = true))
    }
}
