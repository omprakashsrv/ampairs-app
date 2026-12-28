package com.ampairs.file.sync

import com.ampairs.common.config.ConfigurationManager
import com.ampairs.common.di.WorkspaceScope
import com.ampairs.file.api.FileEntityType
import com.ampairs.file.api.FileUploadStatus
import com.ampairs.file.data.api.FileApiService
import com.ampairs.file.data.api.model.EntityImageApiModel
import com.ampairs.file.db.dao.FileDao
import com.ampairs.file.db.entity.FileEntity
import com.ampairs.file.manager.FileManager
import com.ampairs.file.util.FileLogger
import com.ampairs.sync.SyncDelegate
import com.ampairs.sync.SyncEntity
import com.ampairs.sync.SyncEntityKey
import com.ampairs.sync.SyncResult
import com.ampairs.sync.db.SyncStateDao
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import kotlin.time.Clock

/**
 * Owns the file/image central-sync push: multipart upload of pending local files and propagation
 * of pending deletes. The [FileApiService] is injected here, not in the repository — the repo only
 * writes locally and flags FILE as PENDING_PUSH, and CentralSyncService drives this push.
 *
 * Pull is entity-scoped (needs a type + uid) and stays a UI-invoked call on the repository, so the
 * central [pullFromServer]/[handleBackendEvent] here are intentionally no-ops.
 */
@Inject
@ContributesIntoMap(WorkspaceScope::class)
@SyncEntityKey(SyncEntity.FILE)
class FileSyncDelegate(
    private val dao: FileDao,
    private val api: FileApiService,
    private val fileManager: FileManager,
    private val syncStateDao: SyncStateDao,
) : SyncDelegate {

    private companion object {
        const val TAG = "FileSyncDelegate"
    }

    override val entity: SyncEntity = SyncEntity.FILE

    override suspend fun pushPendingToServer(): SyncResult =
        pushPending().fold(
            onSuccess = { SyncResult.Success(it) },
            onFailure = { SyncResult.Failure(it) },
        )

    override suspend fun hasInterruptedPush(): Boolean = dao.hasInterruptedUploads()

    override suspend fun pullFromServer(): SyncResult = SyncResult.Success(0)

    override suspend fun handleBackendEvent(entityId: String, eventType: String): SyncResult =
        SyncResult.Success(0)

    private suspend fun pushPending(): Result<Int> = runCatching {
        val pending = dao.getPendingUploads()
        val deletes = dao.getPendingDeletes()
        var syncedCount = 0
        var failedCount = 0
        // Requests the server did not accept. Kept apart from files that can't be read locally: those
        // never succeed, so they must not keep the whole entity failing once everything else is sent.
        var rejectedCount = 0

        // Push pending deletes first.
        deletes.forEach { entity ->
            api.deleteImage(entity.uid).fold(
                onSuccess = { dao.markSynced(entity.uid); syncedCount++ },
                onFailure = {
                    FileLogger.w(TAG, "Delete failed for ${entity.uid}", it)
                    // No URL = it never reached the server, which may have nothing to delete.
                    if (entity.imageUrl.isNotBlank()) rejectedCount++
                },
            )
        }

        // Push pending uploads (multipart).
        pending.forEach { entity ->
            val localPath = entity.localPath
            if (localPath == null) {
                FileLogger.w(TAG, "No local path for pending upload uid=${entity.uid}")
                dao.updateUploadStatus(entity.uid, FileUploadStatus.FAILED.name)
                failedCount++
                return@forEach
            }
            val imageData = runCatching { fileManager.readFile(localPath) }.getOrNull()
            if (imageData == null) {
                FileLogger.w(TAG, "Could not read local file: $localPath")
                dao.updateUploadStatus(entity.uid, FileUploadStatus.FAILED.name)
                failedCount++
                return@forEach
            }
            dao.updateUploadStatus(entity.uid, FileUploadStatus.UPLOADING.name)
            val entityType = FileEntityType.entries.firstOrNull { it.backendValue == entity.entityType }
                ?: run {
                    FileLogger.w(TAG, "Unknown entity type: ${entity.entityType}")
                    dao.updateUploadStatus(entity.uid, FileUploadStatus.FAILED.name)
                    failedCount++
                    return@forEach
                }
            upload(entityType, entity, imageData).fold(
                onSuccess = { apiModel ->
                    dao.markUploaded(entity.uid, apiModel.imageUrl.toAbsoluteUrl(), apiModel.thumbnailUrl.toAbsoluteUrl())
                    // The template that uses this file was held back until other devices can download it.
                    if (entityType == FileEntityType.PRINT_TEMPLATE) {
                        syncStateDao.markPendingPush(SyncEntity.PRINT_TEMPLATE, Clock.System.now().toEpochMilliseconds())
                    }
                    syncedCount++
                    FileLogger.d(TAG, "Uploaded: uid=${entity.uid}, imageUrl=${apiModel.imageUrl}")
                },
                onFailure = { e ->
                    FileLogger.e(TAG, "Upload failed for ${entity.uid}", e)
                    rejectedCount++
                    dao.updateUploadStatus(entity.uid, FileUploadStatus.FAILED.name)
                    failedCount++
                },
            )
        }

        if (rejectedCount > 0 || (syncedCount == 0 && failedCount > 0)) {
            error("${maxOf(rejectedCount, failedCount)} file change(s) failed to push — will retry on reconnect")
        }
        syncedCount
    }

    /**
     * The server stores equal content of one entity once and answers with the uid it already has. A print
     * template refers to its file by uid, so the file must exist under its own: a trailing HTML comment
     * makes the content distinct without changing the printout.
     */
    private suspend fun upload(
        entityType: FileEntityType,
        file: FileEntity,
        content: ByteArray,
    ): Result<EntityImageApiModel> {
        suspend fun send(bytes: ByteArray) = api.upload(
            entityType, file.entityUid, file.uid, file.fileName, file.contentType, bytes, file.isPrimary == 1,
        )
        val first = send(content)
        val storedAs = first.getOrNull()?.uid ?: return first
        if (entityType != FileEntityType.PRINT_TEMPLATE || storedAs == file.uid) return first
        return send(content + "\n<!-- ${file.uid} -->".encodeToByteArray())
    }
}

private fun String.toAbsoluteUrl(): String =
    if (startsWith("/")) "${ConfigurationManager.apiBaseUrl}$this" else this
