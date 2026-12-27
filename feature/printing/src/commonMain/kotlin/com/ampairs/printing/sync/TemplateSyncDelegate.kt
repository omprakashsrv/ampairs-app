package com.ampairs.printing.sync

import com.ampairs.common.di.WorkspaceScope
import com.ampairs.file.api.FileEntityType
import com.ampairs.file.api.FileRepository
import com.ampairs.printing.core.model.Template
import com.ampairs.printing.data.api.TemplateApi
import com.ampairs.printing.data.api.toDto
import com.ampairs.printing.data.api.toEntity
import com.ampairs.printing.data.db.PrintTemplateDao
import com.ampairs.printing.data.db.PrintTemplateEntity
import com.ampairs.printing.data.db.toTemplate
import com.ampairs.printing.data.htmlFile
import com.ampairs.printing.data.readHtml
import com.ampairs.sync.SyncDelegate
import com.ampairs.sync.SyncEntity
import com.ampairs.sync.SyncEntityKey
import com.ampairs.sync.SyncResult
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.flow.first

/**
 * Owns all template ↔ server traffic on the canonical `/printing/v1/templates/sync` contract. The
 * repository is local-only; this delegate bulk-pushes unsynced templates and pulls the workspace set
 * (full pull — templates are few). Local unsynced edits win; server-inactive rows are hard-deleted.
 *
 * An imported HTML template is only useful together with its file: it is pushed once the file is uploaded
 * (FileSyncDelegate then requests another push), and a pull also downloads the files, for offline printing.
 */
@Inject
@ContributesIntoMap(WorkspaceScope::class)
@SyncEntityKey(SyncEntity.PRINT_TEMPLATE)
class TemplateSyncDelegate(
    private val api: TemplateApi,
    private val dao: PrintTemplateDao,
    private val fileRepository: FileRepository,
) : SyncDelegate {

    override val entity: SyncEntity = SyncEntity.PRINT_TEMPLATE

    override suspend fun pullFromServer(): SyncResult =
        pull().fold(onSuccess = { SyncResult.Success(it) }, onFailure = { SyncResult.Failure(it) })

    override suspend fun pushPendingToServer(): SyncResult =
        pushPending().fold(onSuccess = { SyncResult.Success(it) }, onFailure = { SyncResult.Failure(it) })

    /** A template held back for its file leaves no pending push behind if the app closes in between. */
    override suspend fun hasInterruptedPush(): Boolean = dao.unsynced().isNotEmpty()

    override suspend fun handleBackendEvent(entityId: String, eventType: String): SyncResult =
        pullFromServer()

    private suspend fun pushPending(): Result<Int> = runCatching {
        val unsynced = dao.unsynced().filterNot { row ->
            row.active && row.htmlTemplate()?.htmlFile?.let { fileRepository.isUploadPending(it) } == true
        }
        if (unsynced.isEmpty()) return@runCatching 0
        // Templates are few; one batch. Soft-deleted rows ride along in-band (active = false).
        api.pushTemplates(unsynced.map { it.toDto() })
        unsynced.forEach { dao.markPushed(it) }
        // Only now does no device get a template that still names a replaced file.
        unsynced.filter { it.active }.mapNotNull { it.htmlTemplate() }.forEach { template ->
            fileRepository.deleteOlderFiles(FileEntityType.PRINT_TEMPLATE, template.id, template.htmlFile!!)
        }
        unsynced.size
    }

    private suspend fun pull(): Result<Int> = runCatching {
        var page = 0
        var applied = 0
        while (true) {
            val response = api.getTemplatesSync(lastSync = "", page = page)
            for (dto in response.content) {
                val existing = dao.getById(dto.id)
                if (existing != null && !existing.synced) continue // local unsynced edit wins
                if (!dto.active) {
                    if (existing != null) dao.delete(dto.id)
                    continue
                }
                dao.upsert(dto.toEntity(synced = true))
                applied++
            }
            if (!response.hasNext) break
            page++
        }
        downloadHtmlFiles()
        applied
    }

    /** Every active template, not only the pulled ones: this also retries earlier failed downloads. */
    private suspend fun downloadHtmlFiles() {
        dao.observeAllActive().first().mapNotNull { it.htmlTemplate() }.forEach { template ->
            // A failed download is no sync failure: the preview, the next print or the next pull tries again.
            fileRepository.readHtml(template)
        }
    }

    /** The template of an imported HTML file; null for others and for content this app can't read. */
    private fun PrintTemplateEntity.htmlTemplate(): Template? =
        runCatching { toTemplate() }.getOrNull()?.takeIf { it.htmlFile != null }
}
