package com.ampairs.ecom.data.db.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction
import com.ampairs.ecom.data.db.entity.CustomerAddressEntity
import com.ampairs.ecom.data.db.entity.EcomOrderEntity
import com.ampairs.ecom.data.db.entity.EcomOrderLineItemEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface AddressDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(address: CustomerAddressEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(addresses: List<CustomerAddressEntity>)

    @Query("SELECT * FROM customer_address WHERE active = 1 ORDER BY is_default DESC, label ASC")
    fun observeAll(): Flow<List<CustomerAddressEntity>>

    @Query("SELECT * FROM customer_address WHERE synced = 0")
    suspend fun unsynced(): List<CustomerAddressEntity>

    @Query("SELECT * FROM customer_address WHERE uid = :uid")
    suspend fun byId(uid: String): CustomerAddressEntity?

    @Query("DELETE FROM customer_address WHERE uid = :uid")
    suspend fun hardDelete(uid: String)

    /**
     * Delete-by-absence on pull: drop synced rows the server no longer returns. Unsynced rows
     * (pending local create/edit/delete) are preserved — local edits win until pushed.
     */
    @Query("DELETE FROM customer_address WHERE synced = 1 AND uid NOT IN (:keepUids)")
    suspend fun deleteSyncedNotIn(keepUids: List<String>)

    /**
     * Settle an address after the server accepted [pushed]: mark it synced, or drop it if it was
     * soft-deleted. If it was edited while the push was in flight the edit stays unsynced. Either way
     * the row moves to [serverUid], which differs from its own uid only for legacy addresses.
     */
    @Transaction
    suspend fun markPushed(pushed: CustomerAddressEntity, serverUid: String = pushed.uid) {
        val current = byId(pushed.uid) ?: return
        val edited = current != pushed
        if (serverUid != pushed.uid || (!edited && pushed.active == 0)) hardDelete(pushed.uid)
        if (edited) upsert(current.copy(uid = serverUid))
        else if (pushed.active != 0) upsert(pushed.copy(uid = serverUid, synced = 1))
    }
}

@Dao
interface EcomOrderDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertOrder(order: EcomOrderEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLineItems(items: List<EcomOrderLineItemEntity>)

    @Query("SELECT * FROM ecom_order WHERE storefront_id = :storefrontId ORDER BY placed_at DESC")
    fun observeForStorefront(storefrontId: String): Flow<List<EcomOrderEntity>>

    @Query("SELECT * FROM ecom_order WHERE ecom_order_ref = :ref")
    fun observeByRef(ref: String): Flow<EcomOrderEntity?>

    @Query("SELECT * FROM ecom_order_line_item WHERE order_uid = :orderUid")
    fun observeLineItems(orderUid: String): Flow<List<EcomOrderLineItemEntity>>

    @Transaction
    suspend fun upsertWithItems(order: EcomOrderEntity, items: List<EcomOrderLineItemEntity>) {
        upsertOrder(order)
        upsertLineItems(items)
    }
}
