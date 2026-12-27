package com.ampairs.form.data.db

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction
import androidx.room3.Upsert
import kotlinx.coroutines.flow.Flow

/** NOTE (spec 011): drafted, compile-gate on device. */
@Dao
interface FormSchemaDao {
    @Query("SELECT * FROM form_schema WHERE entityType = :entityType")
    suspend fun getByEntityType(entityType: String): FormSchemaEntity?

    @Query("SELECT * FROM form_schema WHERE dirty = 1")
    suspend fun getDirty(): List<FormSchemaEntity>

    @Upsert
    suspend fun upsert(schema: FormSchemaEntity)

    @Query("SELECT * FROM form_section WHERE entityType = :entityType ORDER BY displayOrder ASC")
    suspend fun getSections(entityType: String): List<FormSectionEntity>

    @Query("SELECT * FROM form_field WHERE entityType = :entityType ORDER BY displayOrder ASC")
    suspend fun getFields(entityType: String): List<FormFieldEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSections(sections: List<FormSectionEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFields(fields: List<FormFieldEntity>)

    @Query("DELETE FROM form_section WHERE entityType = :entityType")
    suspend fun deleteSections(entityType: String)

    @Query("DELETE FROM form_field WHERE entityType = :entityType")
    suspend fun deleteFields(entityType: String)

    /** The whole aggregate as of one moment, or null if this entity type has none. */
    @Transaction
    suspend fun getAggregate(entityType: String): FormAggregate? =
        getByEntityType(entityType)?.let { FormAggregate(it, getSections(entityType), getFields(entityType)) }

    /** Replace the whole aggregate; sections and fields absent from [aggregate] are removed. */
    @Transaction
    suspend fun replaceAggregate(aggregate: FormAggregate) {
        val entityType = aggregate.header.entityType
        deleteSections(entityType)
        deleteFields(entityType)
        insertSections(aggregate.sections)
        insertFields(aggregate.fields)
        upsert(aggregate.header)
    }

    /**
     * Settle an aggregate after the server accepted [pushed], storing the server's copy ([resolved]).
     * If it was edited while the push was in flight the edit stays dirty and only adopts the server's
     * new version, so the next push is based on it.
     */
    @Transaction
    suspend fun markPushed(pushed: FormAggregate, resolved: FormAggregate) {
        val current = getAggregate(pushed.header.entityType) ?: return
        val edited = current.sections.toSet() != pushed.sections.toSet() || current.fields.toSet() != pushed.fields.toSet()
        if (edited) upsert(current.header.copy(version = maxOf(current.header.version, resolved.header.version)))
        else replaceAggregate(resolved)
    }
}

@Dao
interface FormSectionDao {
    @Query("SELECT * FROM form_section WHERE entityType = :entityType ORDER BY displayOrder ASC")
    fun observeByEntityType(entityType: String): Flow<List<FormSectionEntity>>
}

@Dao
interface FormFieldDao {
    @Query("SELECT * FROM form_field WHERE entityType = :entityType ORDER BY displayOrder ASC")
    fun observeByEntityType(entityType: String): Flow<List<FormFieldEntity>>
}
