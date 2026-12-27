package com.ampairs.product.db.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction
import androidx.room3.Update
import com.ampairs.product.db.entity.CategoryEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface CategoryDao {

    @Query("SELECT * FROM categoryEntity WHERE id = :id")
    suspend fun categoryById(id: String): CategoryEntity?

    @Query("SELECT * FROM categoryEntity ORDER BY name ASC, active DESC")
    suspend fun getCategories(): List<CategoryEntity>

    @Query("SELECT * FROM categoryEntity ORDER BY name ASC, active DESC")
    fun observeCategories(): Flow<List<CategoryEntity>>

    @Query("SELECT * FROM categoryEntity WHERE id IN (:ids) ORDER BY name ASC, active DESC")
    suspend fun getCategoriesByIds(ids: List<String>): List<CategoryEntity>

    @Query("SELECT * FROM categoryEntity WHERE synced = 0")
    suspend fun unSyncedCategories(): List<CategoryEntity>

    @Query("SELECT * FROM categoryEntity WHERE active = 1 ORDER BY name ASC")
    suspend fun getActiveCategories(): List<CategoryEntity>

    @Query("SELECT * FROM categoryEntity ORDER BY name ASC, active DESC")
    suspend fun getAllCategoryEntities(): List<CategoryEntity>

    @Query("SELECT * FROM categoryEntity WHERE name LIKE '%' || :searchText || '%' ORDER BY name ASC")
    suspend fun getCategoriesByName(searchText: String): List<CategoryEntity>

    @Query("SELECT * FROM categoryEntity WHERE ref_id IN (:refs)")
    suspend fun getCategoriesByTallyRefIds(refs: List<String>): List<CategoryEntity>

    /** Records the Tally stock-category GUID after an app→Tally master push (mirrors CustomerDao.setTallyRef). */
    @Query("UPDATE categoryEntity SET ref_id = :refId, synced = 0 WHERE id = :id")
    suspend fun setTallyRef(id: String, refId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(category: CategoryEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(categories: List<CategoryEntity>)

    @Update
    suspend fun update(category: CategoryEntity)

    @Query("DELETE FROM categoryEntity WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM categoryEntity")
    suspend fun deleteAll()

    @Query("UPDATE categoryEntity SET synced = 1 WHERE id = :id")
    suspend fun markAsSynced(id: String)

    @Query("UPDATE categoryEntity SET soft_deleted = 1 WHERE id = :id")
    suspend fun softDelete(id: String)

    @Query("UPDATE categoryEntity SET active = :active WHERE id = :id")
    suspend fun updateActiveStatus(id: String, active: Int)

    @Transaction
    suspend fun insertCategories(categories: List<CategoryEntity>) {
        insertAll(categories)
    }

    /**
     * Settle a row after the server accepted [pushed]: mark it synced.
     * Does nothing if the row was edited while the push was in flight — the edit stays unsynced.
     */
    @Transaction
    suspend fun markPushed(pushed: CategoryEntity) {
        if (categoryById(pushed.id) == pushed) markAsSynced(pushed.id)
    }
}
