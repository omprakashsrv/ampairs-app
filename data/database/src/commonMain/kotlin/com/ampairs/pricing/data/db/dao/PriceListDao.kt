package com.ampairs.pricing.data.db.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction
import com.ampairs.pricing.data.db.entity.PriceListEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface PriceListDao {

    @Query("SELECT * FROM price_lists WHERE active = 1 ORDER BY priority DESC, name ASC")
    fun getAllPriceLists(): Flow<List<PriceListEntity>>

    @Query("SELECT * FROM price_lists WHERE id = :id")
    suspend fun getPriceListById(id: String): PriceListEntity?

    @Query("SELECT * FROM price_lists WHERE active = 1")
    suspend fun getActivePriceLists(): List<PriceListEntity>

    @Query("SELECT * FROM price_lists WHERE synced = 0")
    suspend fun getUnsyncedPriceLists(): List<PriceListEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPriceList(priceList: PriceListEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPriceLists(priceLists: List<PriceListEntity>)

    @Query("DELETE FROM price_lists WHERE id = :id")
    suspend fun hardDeletePriceList(id: String)

    @Query("DELETE FROM price_lists")
    suspend fun clearAll()

    /**
     * Settle a row after the server accepted [pushed]: mark it synced, or drop it if it was soft-deleted.
     * Does nothing if the row was edited while the push was in flight — the edit stays unsynced.
     */
    @Transaction
    suspend fun markPushed(pushed: PriceListEntity) {
        if (getPriceListById(pushed.id) != pushed) return
        if (pushed.active) insertPriceList(pushed.copy(synced = true)) else hardDeletePriceList(pushed.id)
    }
}
