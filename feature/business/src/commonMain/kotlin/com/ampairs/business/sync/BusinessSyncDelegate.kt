package com.ampairs.business.sync

import com.ampairs.business.data.api.BusinessApi
import com.ampairs.business.data.db.BusinessDao
import com.ampairs.business.data.db.toDomain
import com.ampairs.business.data.db.toEntity
import com.ampairs.business.data.repository.BusinessRepository
import com.ampairs.business.domain.toPayload
import com.ampairs.common.di.WorkspaceScope
import com.ampairs.sync.SyncDelegate
import com.ampairs.sync.SyncEntity
import com.ampairs.sync.SyncEntityKey
import com.ampairs.sync.SyncResult
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject

/**
 * Syncs the workspace's single business profile. There is no paged `/sync` feed for one row: the pull
 * re-reads the whole profile and the push sends all of it. An unsent local edit wins over the server.
 */
@Inject
@ContributesIntoMap(WorkspaceScope::class)
@SyncEntityKey(SyncEntity.BUSINESS)
class BusinessSyncDelegate(
    private val repository: BusinessRepository,
    private val api: BusinessApi,
    private val dao: BusinessDao,
) : SyncDelegate {

    override val entity: SyncEntity = SyncEntity.BUSINESS

    override suspend fun pullFromServer(): SyncResult =
        repository.syncFromRemote().fold(
            onSuccess = { SyncResult.Success(1) },
            onFailure = { SyncResult.Failure(it) },
        )

    override suspend fun pushPendingToServer(): SyncResult {
        val pending = dao.getPendingBusiness() ?: return SyncResult.Success(0)
        return api.updateBusiness(pending.toDomain().toPayload()).fold(
            onSuccess = { server ->
                dao.markPushed(pending, server.toEntity(markSynced = true))
                SyncResult.Success(1)
            },
            onFailure = { SyncResult.Failure(it) },
        )
    }

    override suspend fun handleBackendEvent(entityId: String, eventType: String): SyncResult =
        pullFromServer()
}
