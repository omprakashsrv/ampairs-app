package com.ampairs.form.sync

import com.ampairs.common.di.WorkspaceScope
import com.ampairs.form.FORM_SYNC_BATCH_SIZE
import com.ampairs.form.FormLogger
import com.ampairs.form.data.api.ConfigApi
import com.ampairs.form.data.db.FormAggregate
import com.ampairs.form.data.db.FormSchemaDao
import com.ampairs.form.data.db.toAggregate
import com.ampairs.form.data.db.toDomain
import com.ampairs.sync.SyncDelegate
import com.ampairs.sync.SyncEntity
import com.ampairs.sync.SyncEntityKey
import com.ampairs.sync.SyncResult
import com.ampairs.sync.db.SyncStateDao
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject

/**
 * Owns ALL form-config ↔ server traffic on the single aggregate `/config/schema/sync` feed (spec 011).
 * One record per entityType. Pull REPLACES each local aggregate (members absent on the server copy are
 * dropped → delete-by-absence); a locally-dirty aggregate wins (skipped). Push sends dirty aggregates
 * with `base_version`. The shared FORM checkpoint tracks the max `lastUpdated` seen.
 *
 * NOTE (spec 011): drafted, compile-gate on device.
 */
@Inject
@ContributesIntoMap(WorkspaceScope::class)
@SyncEntityKey(SyncEntity.FORM)
class FormSyncDelegate(
    private val api: ConfigApi,
    private val schemaDao: FormSchemaDao,
    private val syncStateDao: SyncStateDao,
) : SyncDelegate {

    override val entity: SyncEntity = SyncEntity.FORM

    override suspend fun pullFromServer(): SyncResult =
        pull().fold(onSuccess = { SyncResult.Success(it) }, onFailure = { SyncResult.Failure(it) })

    override suspend fun pushPendingToServer(): SyncResult =
        pushPending().fold(onSuccess = { SyncResult.Success(it) }, onFailure = { SyncResult.Failure(it) })

    override suspend fun handleBackendEvent(entityId: String, eventType: String): SyncResult =
        pull().fold(onSuccess = { SyncResult.Success(it) }, onFailure = { SyncResult.Failure(it) })

    private suspend fun pull(): Result<Int> = runCatching {
        val lastSync = syncStateDao.getLastSyncedAtIso(SyncEntity.FORM) ?: ""
        var total = 0
        var maxServerTime = ""
        var page = 0
        do {
            val response = api.getSchemaSync(lastSync, page, FORM_SYNC_BATCH_SIZE)
            val schemas = response.content
            for (schema in schemas) {
                val localDirty = schemaDao.getByEntityType(schema.entityType)?.dirty == true
                if (!localDirty) schemaDao.replaceAggregate(schema.toAggregate(dirty = false))   // local unsynced edits win otherwise
                schema.lastUpdated?.takeIf { it.isNotBlank() && it > maxServerTime }?.let { maxServerTime = it }
                total++
            }
            page++
        } while (response.hasNext && total < 10_000)

        if (maxServerTime.isNotBlank()) syncStateDao.setLastSyncedAtIso(SyncEntity.FORM, maxServerTime)
        total
    }

    private suspend fun pushPending(): Result<Int> = runCatching {
        val dirty = schemaDao.getDirty().mapNotNull { schemaDao.getAggregate(it.entityType) }
        var pushed = 0
        var failed = 0
        for (local in dirty) {
            try {
                push(local)
                pushed++
            } catch (e: Exception) {
                // Optimistic-version conflict recovery (spec 011): the server rejects a stale
                // base_version with 409. Re-pull the server's current version, rebase the local
                // aggregate onto it (local edits win at aggregate level), and retry once. The
                // header version is persisted BEFORE the retry, so even a failed retry leaves the
                // next cycle pushing a fresh base_version — no permanent conflict loop.
                FormLogger.w("FormSyncDelegate", "push failed for '${local.header.entityType}', rebasing on server version", e)
                if (rebaseAndRetry(local)) pushed++ else failed++
            }
        }
        if (failed > 0) throw Exception("$failed form schema(s) failed to push — will retry on reconnect")
        pushed
    }

    /** Push one aggregate and store the server's copy, unless it was edited locally in the meantime. */
    private suspend fun push(local: FormAggregate) {
        val resolved = api.pushSchema(listOf(local.toDomain())).firstOrNull()?.toAggregate(dirty = false)
        schemaDao.markPushed(local, resolved ?: local.copy(header = local.header.copy(dirty = false)))
    }

    /**
     * Conflict recovery: adopt the server's current aggregate version as the new base (keeping the
     * local sections/fields — aggregate-level last-write-wins) and retry the push once.
     * @return true when the rebased push succeeded.
     */
    private suspend fun rebaseAndRetry(local: FormAggregate): Boolean = try {
        val rebased = local.copy(header = local.header.copy(version = api.getConfigSchema(local.header.entityType).version))
        // Self-heal the header first: the next cycle pushes a fresh base even if this retry fails.
        schemaDao.upsert(rebased.header)
        push(rebased)
        true
    } catch (re: Exception) {
        FormLogger.w("FormSyncDelegate", "rebase-retry failed for '${local.header.entityType}' — will retry next cycle", re)
        false
    }
}
