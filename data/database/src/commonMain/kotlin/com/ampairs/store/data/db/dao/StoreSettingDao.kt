package com.ampairs.store.data.db.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction
import com.ampairs.store.data.db.entity.StoreSettingEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface StoreSettingDao {

    @Query("SELECT * FROM store_settings WHERE active = 1 ORDER BY module ASC, setting_key ASC")
    fun observeAll(): Flow<List<StoreSettingEntity>>

    @Query("SELECT * FROM store_settings WHERE id = :id")
    suspend fun getById(id: String): StoreSettingEntity?

    @Query("SELECT * FROM store_settings WHERE module = :module AND setting_key = :key LIMIT 1")
    suspend fun getByModuleKey(module: String, key: String): StoreSettingEntity?

    @Query("SELECT * FROM store_settings WHERE synced = 0")
    suspend fun getUnsynced(): List<StoreSettingEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(setting: StoreSettingEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(settings: List<StoreSettingEntity>)

    @Query("DELETE FROM store_settings WHERE id = :id")
    suspend fun hardDelete(id: String)

    @Query("DELETE FROM store_settings")
    suspend fun clearAll()

    /**
     * Settle a row after the server accepted [pushed]: mark it synced, or drop it if it was soft-deleted.
     * Does nothing if the row was edited while the push was in flight — the edit stays unsynced.
     */
    @Transaction
    suspend fun markPushed(pushed: StoreSettingEntity) {
        if (getById(pushed.id) != pushed) return
        if (pushed.active) insert(pushed.copy(synced = true)) else hardDelete(pushed.id)
    }
}
