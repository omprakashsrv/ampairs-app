package com.ampairs.file.api

import kotlinx.coroutines.flow.Flow

interface FileRepository {
    fun observeFiles(entityType: FileEntityType, entityUid: String): Flow<List<FileItem>>
    fun observePrimaryFile(entityType: FileEntityType, entityUid: String): Flow<FileItem?>
    suspend fun saveLocally(
        entityType: FileEntityType,
        entityUid: String,
        result: FilePickerResult,
        isPrimary: Boolean = false,
    ): Result<FileItem>
    suspend fun deleteFile(fileUid: String): Result<Unit>

    /** Delete the entity's files that were added before [currentUid]; a newer one may be about to replace it. */
    suspend fun deleteOlderFiles(entityType: FileEntityType, entityUid: String, currentUid: String): Result<Unit>
    suspend fun setPrimaryFile(entityType: FileEntityType, entityUid: String, fileUid: String): Result<Unit>
    suspend fun pullFromServer(entityType: FileEntityType, entityUid: String): Result<Int>

    /**
     * Read a stored file's raw bytes. A file that isn't on this device yet is downloaded and kept, so
     * later reads work offline. Fails when it is neither here nor downloadable right now.
     */
    suspend fun readFileBytes(entityType: FileEntityType, entityUid: String, fileUid: String): Result<ByteArray>

    /** True while the file exists only on this device, so no other device could download it. */
    suspend fun isUploadPending(fileUid: String): Boolean
}
