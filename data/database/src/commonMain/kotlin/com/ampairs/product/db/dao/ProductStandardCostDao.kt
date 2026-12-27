package com.ampairs.product.db.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction
import com.ampairs.product.db.entity.ProductStandardCostEntity

@Dao
interface ProductStandardCostDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(cost: ProductStandardCostEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(costs: List<ProductStandardCostEntity>)

    /** All active cost versions for a product (every variant + base) — the resolver filters in memory. */
    @Query("SELECT * FROM product_standard_cost WHERE product_id = :productId AND active = 1")
    suspend fun getByProductId(productId: String): List<ProductStandardCostEntity>

    @Query("SELECT * FROM product_standard_cost")
    suspend fun getAll(): List<ProductStandardCostEntity>

    @Query("SELECT * FROM product_standard_cost WHERE id = :id")
    suspend fun getById(id: String): ProductStandardCostEntity?

    /** Unsynced rows (active upserts AND soft-deletes) for the bulk push. */
    @Query("SELECT * FROM product_standard_cost WHERE synced = 0")
    suspend fun getUnsynced(): List<ProductStandardCostEntity>

    @Query("UPDATE product_standard_cost SET synced = 1 WHERE id = :id")
    suspend fun markAsSynced(id: String)

    @Query("DELETE FROM product_standard_cost WHERE id = :id")
    suspend fun deleteByUid(id: String)

    /**
     * Settle a row after the server accepted [pushed]: mark it synced, or drop it if it was soft-deleted.
     * Does nothing if the row was edited while the push was in flight — the edit stays unsynced.
     */
    @Transaction
    suspend fun markPushed(pushed: ProductStandardCostEntity) {
        if (getById(pushed.id) != pushed) return
        if (pushed.active) markAsSynced(pushed.id) else deleteByUid(pushed.id)
    }
}
