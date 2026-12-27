package com.ampairs.printing.data.db

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface PrinterDao {
    @Query("SELECT * FROM printers WHERE active = 1 ORDER BY name")
    fun observeAll(): Flow<List<PrinterEntity>>

    @Query("SELECT * FROM printers WHERE id = :id")
    suspend fun getById(id: String): PrinterEntity?

    @Query("SELECT * FROM printers WHERE id = :id AND active = 1")
    suspend fun getActiveById(id: String): PrinterEntity?

    @Query("SELECT * FROM printers WHERE active = 1 ORDER BY name LIMIT 1")
    suspend fun firstActive(): PrinterEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: PrinterEntity)

    @Query("UPDATE printers SET active = 0 WHERE id = :id")
    suspend fun deactivate(id: String)
}

@Dao
interface PrintRoutingDao {
    @Query("SELECT * FROM print_routing")
    fun observeAll(): Flow<List<PrintRoutingEntity>>

    @Query("SELECT * FROM print_routing WHERE document_type = :documentType")
    suspend fun getForType(documentType: String): PrintRoutingEntity?

    @Query("DELETE FROM print_routing WHERE document_type = :documentType")
    suspend fun deleteForType(documentType: String)

    @Query("DELETE FROM print_routing")
    suspend fun clearAll()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: PrintRoutingEntity)
}

@Dao
interface PrintJobDao {
    @Query("SELECT * FROM print_jobs ORDER BY created_at_millis DESC")
    fun observeAll(): Flow<List<PrintJobEntity>>

    @Query("SELECT * FROM print_jobs WHERE id = :id")
    suspend fun getById(id: String): PrintJobEntity?

    @Query("SELECT * FROM print_jobs WHERE state IN ('QUEUED', 'FAILED') ORDER BY created_at_millis")
    suspend fun pending(): List<PrintJobEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: PrintJobEntity)

    @Query("DELETE FROM print_jobs WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM print_jobs")
    suspend fun clearAll()
}

@Dao
interface PrintTemplateDao {
    @Query("SELECT * FROM print_templates WHERE active = 1 AND document_type = :documentType")
    fun observeByType(documentType: String): Flow<List<PrintTemplateEntity>>

    @Query("SELECT * FROM print_templates WHERE active = 1 ORDER BY document_type, printer_class")
    fun observeAllActive(): Flow<List<PrintTemplateEntity>>

    @Query("SELECT COUNT(*) FROM print_templates")
    suspend fun count(): Int

    @Query("SELECT * FROM print_templates WHERE id = :id")
    suspend fun getById(id: String): PrintTemplateEntity?

    @Query("SELECT * FROM print_templates WHERE active = 1 AND document_type = :documentType COLLATE NOCASE LIMIT 1")
    suspend fun firstByType(documentType: String): PrintTemplateEntity?

    @Query("SELECT * FROM print_templates WHERE active = 1 AND document_type = :documentType COLLATE NOCASE AND printer_class = :printerClass COLLATE NOCASE LIMIT 1")
    suspend fun firstByTypeAndClass(documentType: String, printerClass: String): PrintTemplateEntity?

    /** All active templates for a (documentType, printerClass) — repository picks the default among them. */
    @Query("SELECT * FROM print_templates WHERE active = 1 AND document_type = :documentType COLLATE NOCASE AND printer_class = :printerClass COLLATE NOCASE ORDER BY id ASC")
    suspend fun listByTypeAndClass(documentType: String, printerClass: String): List<PrintTemplateEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: PrintTemplateEntity)

    @Query("SELECT * FROM print_templates WHERE synced = 0")
    suspend fun unsynced(): List<PrintTemplateEntity>

    @Query("UPDATE print_templates SET synced = 1 WHERE id = :id")
    suspend fun markSynced(id: String)

    @Query("DELETE FROM print_templates WHERE id = :id")
    suspend fun delete(id: String)

    /**
     * Settle a row after the server accepted [pushed]: mark it synced, or drop it if it was soft-deleted.
     * Does nothing if the row was edited while the push was in flight — the edit stays unsynced.
     */
    @Transaction
    suspend fun markPushed(pushed: PrintTemplateEntity) {
        if (getById(pushed.id) != pushed) return
        if (pushed.active) markSynced(pushed.id) else delete(pushed.id)
    }
}
