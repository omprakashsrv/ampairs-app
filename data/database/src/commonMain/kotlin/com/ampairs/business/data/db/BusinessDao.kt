package com.ampairs.business.data.db

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface BusinessDao {

    @Query("SELECT * FROM business_profile LIMIT 1")
    fun observeBusiness(): Flow<BusinessEntity?>

    @Query("SELECT * FROM business_profile LIMIT 1")
    suspend fun getBusiness(): BusinessEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertBusiness(entity: BusinessEntity)

    @Query("SELECT * FROM business_profile WHERE synced = 0 LIMIT 1")
    suspend fun getPendingBusiness(): BusinessEntity?

    @Query("DELETE FROM business_profile")
    suspend fun clearAll()

    @Query("SELECT COUNT(*) FROM business_profile")
    suspend fun count(): Int

    /**
     * Replace the profile with the [server]'s copy. An unsent local edit wins: nothing is written and
     * false is returned.
     */
    @Transaction
    suspend fun saveFromServer(server: BusinessEntity): Boolean {
        val local = getBusiness()
        if (local?.synced == false) return false
        replace(local, server)
        return true
    }

    /**
     * Settle the profile after the server accepted [pushed] and answered with [server]. If it was
     * edited while the push was in flight, the edit stays unsynced.
     */
    @Transaction
    suspend fun markPushed(pushed: BusinessEntity, server: BusinessEntity) {
        val local = getBusiness()
        if (local == pushed) replace(local, server)
    }

    /** A workspace has one profile, so any other row is stale. Call inside a transaction. */
    private suspend fun replace(local: BusinessEntity?, server: BusinessEntity) {
        clearAll()
        upsertBusiness(server.copy(synced = true, localCreatedAt = local?.localCreatedAt ?: server.localCreatedAt))
    }
}
