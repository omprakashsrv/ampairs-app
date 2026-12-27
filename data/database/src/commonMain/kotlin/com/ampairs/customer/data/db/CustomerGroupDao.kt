package com.ampairs.customer.data.db

import androidx.room3.*
import kotlinx.coroutines.flow.Flow

@Dao
interface CustomerGroupDao {

    @Query("SELECT * FROM customer_groups WHERE active = 1 ORDER BY name ASC")
    fun getAllCustomerGroups(): Flow<List<CustomerGroupEntity>>

    @Query("SELECT * FROM customer_groups WHERE name LIKE '%' || :query || '%' AND active = 1 ORDER BY name ASC")
    fun searchCustomerGroups(query: String): Flow<List<CustomerGroupEntity>>

    @Query("SELECT * FROM customer_groups WHERE id = :id")
    suspend fun getCustomerGroupById(id: String): CustomerGroupEntity?

    @Query("SELECT * FROM customer_groups WHERE name = :name AND active = 1")
    suspend fun getCustomerGroupByName(name: String): CustomerGroupEntity?

    @Query("SELECT * FROM customer_groups WHERE synced = 0")
    suspend fun getUnsyncedCustomerGroups(): List<CustomerGroupEntity>

    @Query("SELECT * FROM customer_groups WHERE ref_id IN (:refs)")
    suspend fun getCustomerGroupsByTallyRefIds(refs: List<String>): List<CustomerGroupEntity>

    /** Records the Tally account-group GUID/name after an app→Tally master push (mirrors CustomerDao.setTallyRef). */
    @Query("UPDATE customer_groups SET ref_id = :refId, synced = 0 WHERE id = :id")
    suspend fun setTallyRef(id: String, refId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCustomerGroup(customerGroup: CustomerGroupEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCustomerGroups(customerGroups: List<CustomerGroupEntity>)

    @Update
    suspend fun updateCustomerGroup(customerGroup: CustomerGroupEntity)

    @Query("UPDATE customer_groups SET active = 0 WHERE id = :id")
    suspend fun deleteCustomerGroup(id: String)

    @Query("DELETE FROM customer_groups WHERE id = :id")
    suspend fun hardDeleteCustomerGroup(id: String)

    @Query("DELETE FROM customer_groups")
    suspend fun clearAll()

    @Query("SELECT COUNT(*) FROM customer_groups WHERE active = 1")
    suspend fun getActiveCustomerGroupsCount(): Int

    @Query("SELECT COUNT(*) FROM customer_groups WHERE synced = 0")
    fun observeUnsyncedCount(): Flow<Int>

    /**
     * Settle a row after the server accepted [pushed]: mark it synced, or drop it if it was soft-deleted.
     * Does nothing if the row was edited while the push was in flight — the edit stays unsynced.
     */
    @Transaction
    suspend fun markPushed(pushed: CustomerGroupEntity) {
        if (getCustomerGroupById(pushed.id) != pushed) return
        if (pushed.active) insertCustomerGroup(pushed.copy(synced = true)) else hardDeleteCustomerGroup(pushed.id)
    }
}
