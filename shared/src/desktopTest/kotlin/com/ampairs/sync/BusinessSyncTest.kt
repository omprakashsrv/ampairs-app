package com.ampairs.sync

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.ampairs.business.data.api.BusinessApi
import com.ampairs.business.data.db.toEntity
import com.ampairs.business.data.repository.BusinessRepository
import com.ampairs.business.domain.Business
import com.ampairs.business.domain.BusinessOperationsUpdateRequest
import com.ampairs.business.domain.BusinessPayload
import com.ampairs.business.domain.BusinessProfileUpdateRequest
import com.ampairs.business.sync.BusinessSyncDelegate
import com.ampairs.database.AmpairsWorkspaceDatabase
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** The business profile is one row per workspace, so it does not fit [SyncDelegateContractTest]. */
class BusinessSyncTest {
    private val db = Room.inMemoryDatabaseBuilder<AmpairsWorkspaceDatabase>()
        .setDriver(BundledSQLiteDriver())
        .build()
    private val dao = db.businessDao()

    private var server = Business(id = "BUS", name = "theirs", currency = "INR", customAttributes = mapOf("size" to "S"))
    private var online = true
    private var duringPush: suspend () -> Unit = {}
    private val pushed = mutableListOf<BusinessPayload>()
    private val api = object : BusinessApi by unused() {
        override suspend fun getBusiness() = if (online) Result.success(server) else offline()
        override suspend fun updateBusiness(request: BusinessPayload): Result<Business> {
            if (!online) return offline()
            duringPush()
            pushed += request
            server = server.copy(
                name = request.name, currency = request.currency,
                customAttributes = request.customAttributes ?: server.customAttributes,
            )
            return Result.success(server)
        }
    }
    private val repository = BusinessRepository(dao, api, db.syncStateDao())
    private val delegate = BusinessSyncDelegate(repository, api, dao)

    @AfterTest
    fun closeDatabase() = db.close()

    private fun offline() = Result.failure<Business>(Exception("offline"))

    private suspend fun rename(name: String) =
        repository.updateBusinessProfile(BusinessProfileUpdateRequest(name = name, businessType = "RETAIL")).getOrThrow()

    private suspend fun local() = dao.getBusiness()?.let { it.name to it.synced }

    private suspend fun pullThenGoOffline() {
        delegate.pullFromServer()
        online = false
    }

    @Test
    fun `an offline edit is kept, flagged for the sync service and sent later`() = runBlocking {
        pullThenGoOffline()
        rename("mine")
        assertEquals("mine" to false, local())
        assertNotNull(db.syncStateDao().pendingPushRequest(SyncEntity.BUSINESS))
        assertIs<SyncResult.Failure>(delegate.pushPendingToServer())
        assertEquals("mine" to false, local())

        online = true
        assertIs<SyncResult.Success>(delegate.pushPendingToServer())

        assertEquals("mine", server.name)
        assertEquals("mine" to true, local())
    }

    @Test
    fun `pull does not overwrite an unsent edit`() = runBlocking {
        pullThenGoOffline()
        rename("mine")
        online = true

        assertIs<SyncResult.Success>(delegate.pullFromServer())

        assertEquals("mine" to false, local())
    }

    @Test
    fun `an edit made during the push stays unsent`() = runBlocking {
        delegate.pullFromServer()
        rename("before")
        duringPush = { rename("after") }

        delegate.pushPendingToServer()
        assertEquals("after" to false, local())

        duringPush = {}
        delegate.pushPendingToServer()
        assertEquals("after" to true, local())
        assertEquals(listOf("before", "after"), pushed.map { it.name })
    }

    @Test
    fun `offline edits on different screens add up`() = runBlocking {
        pullThenGoOffline()
        val profile = repository.fetchBusinessProfile().getOrThrow()
        repository.updateBusinessProfile(
            BusinessProfileUpdateRequest(name = profile.name, businessType = profile.businessType, customAttributes = mapOf("size" to "L"))
        )
        repository.updateBusinessOperations(
            BusinessOperationsUpdateRequest(
                timezone = "UTC", currency = "USD", language = "en", dateFormat = "DD-MM-YYYY", timeFormat = "24H",
                operatingDays = emptyList(),
            )
        )
        rename("mine")

        online = true
        delegate.pushPendingToServer()

        val sent = pushed.single()
        assertEquals(Triple("mine", "USD", mapOf("size" to "L")), Triple(sent.name, sent.currency, sent.customAttributes))
    }

    @Test
    fun `an emptied field is sent as cleared`() = runBlocking {
        server = server.copy(phone = "+911", city = "Pune")
        delegate.pullFromServer()
        repository.updateBusinessProfile(
            BusinessProfileUpdateRequest(name = "mine", businessType = "RETAIL", city = "Pune", phone = null, customAttributes = emptyMap())
        )

        delegate.pushPendingToServer()

        val cleared = pushed.single().clearFields
        assertEquals(listOf(true, true, false), listOf("phone", "custom_attributes", "city").map { it in cleared })
        // Names as the backend expects them.
        val names = BusinessPayload.serializer().descriptor.let { d -> List(d.elementsCount, d::getElementName) }
        assertEquals(emptyList(), cleared - names.toSet())
    }

    @Test
    fun `nothing is sent when nothing was edited`() = runBlocking {
        delegate.pullFromServer()

        assertEquals(SyncResult.Success(0), delegate.pushPendingToServer())
        assertEquals(emptyList(), pushed)
    }

    @Test
    fun `an unsent edit saved by an older app version is picked up`() = runBlocking {
        dao.upsertBusiness(server.copy(name = "mine").toEntity(markSynced = false))
        assertNull(db.syncStateDao().pendingPushRequest(SyncEntity.BUSINESS))

        delegate.pullFromServer()

        assertNotNull(db.syncStateDao().pendingPushRequest(SyncEntity.BUSINESS))
        Unit
    }

    @Test
    fun `pull replaces a synced profile`() = runBlocking {
        delegate.pullFromServer()
        server = Business(id = "BUS2", name = "newer")

        delegate.pullFromServer()

        assertEquals("newer" to true, local())
        assertEquals(1, dao.count())
    }
}
