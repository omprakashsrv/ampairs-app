package com.ampairs.supplier.data.db

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction
import androidx.room3.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface SupplierDao {

    @Query("SELECT * FROM suppliers WHERE active = 1 ORDER BY name ASC")
    fun getAllSuppliers(): Flow<List<SupplierEntity>>

    @Query("SELECT * FROM suppliers WHERE id = :supplierId")
    suspend fun getSupplierById(supplierId: String): SupplierEntity?

    @Query("SELECT * FROM suppliers WHERE id = :supplierId")
    fun observeSupplierById(supplierId: String): Flow<SupplierEntity?>

    @Query(
        """
        SELECT * FROM suppliers
        WHERE active = 1
        AND (
            :searchQuery = ''
            OR name LIKE '%' || :searchQuery || '%'
            OR REPLACE(phone, ' ', '') LIKE '%' || REPLACE(:searchQuery, ' ', '') || '%'
            OR email LIKE '%' || :searchQuery || '%'
            OR gstNumber LIKE '%' || :searchQuery || '%'
            OR state LIKE '%' || :searchQuery || '%'
        )
        ORDER BY name ASC
    """
    )
    fun filterSuppliers(searchQuery: String): Flow<List<SupplierEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSupplier(supplier: SupplierEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSuppliers(suppliers: List<SupplierEntity>)

    @Update
    suspend fun updateSupplier(supplier: SupplierEntity)

    @Query("DELETE FROM suppliers WHERE id = :supplierId")
    suspend fun deleteSupplier(supplierId: String)

    @Query("SELECT COUNT(*) FROM suppliers WHERE active = 1")
    suspend fun getSupplierCount(): Int

    @Query("SELECT * FROM suppliers WHERE synced = 0")
    suspend fun getUnsyncedSuppliers(): List<SupplierEntity>

    /** Existing suppliers matched by their Tally GUID (ref_id) — used by the Tally importer to reuse ids. */
    @Query("SELECT * FROM suppliers WHERE ref_id IN (:refIds)")
    suspend fun getSuppliersByTallyRefIds(refIds: List<String>): List<SupplierEntity>

    /** Records the Tally ledger GUID after an app→Tally master push (mirrors CustomerDao.setTallyRef). */
    @Query("UPDATE suppliers SET ref_id = :refId, synced = 0 WHERE id = :id")
    suspend fun setTallyRef(id: String, refId: String)

    @Query("SELECT COUNT(*) FROM suppliers WHERE synced = 0")
    fun observeUnsyncedCount(): Flow<Int>

    @Query("DELETE FROM suppliers")
    suspend fun clearWorkspaceSuppliers()

    /**
     * Settle a row after the server accepted [pushed]: mark it synced, or drop it if it was soft-deleted.
     * Does nothing if the row was edited while the push was in flight — the edit stays unsynced.
     */
    @Transaction
    suspend fun markPushed(pushed: SupplierEntity) {
        if (getSupplierById(pushed.id) != pushed) return
        if (pushed.active) insertSupplier(pushed.copy(synced = true)) else deleteSupplier(pushed.id)
    }
}
