package com.ampairs.pricing.data.db.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction
import com.ampairs.pricing.data.db.entity.OfferEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface OfferDao {

    @Query("SELECT * FROM offers WHERE active = 1 ORDER BY updated_at DESC")
    fun getAllOffers(): Flow<List<OfferEntity>>

    @Query("SELECT * FROM offers WHERE id = :id")
    suspend fun getOfferById(id: String): OfferEntity?

    @Query("SELECT * FROM offers WHERE synced = 0")
    suspend fun getUnsyncedOffers(): List<OfferEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOffer(offer: OfferEntity)

    @Query("DELETE FROM offers WHERE id = :id")
    suspend fun hardDeleteOffer(id: String)

    @Query("DELETE FROM offers")
    suspend fun clearAll()

    /**
     * Settle a row after the server accepted [pushed]: mark it synced, or drop it if it was soft-deleted.
     * Does nothing if the row was edited while the push was in flight — the edit stays unsynced.
     */
    @Transaction
    suspend fun markPushed(pushed: OfferEntity) {
        if (getOfferById(pushed.id) != pushed) return
        if (pushed.active) insertOffer(pushed.copy(synced = true)) else hardDeleteOffer(pushed.id)
    }
}
