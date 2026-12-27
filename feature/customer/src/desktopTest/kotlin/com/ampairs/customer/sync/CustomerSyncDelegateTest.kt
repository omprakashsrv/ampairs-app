package com.ampairs.customer.sync

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.ampairs.common.model.PageResponse
import com.ampairs.database.AmpairsWorkspaceDatabase
import com.ampairs.customer.data.api.CustomerApi
import com.ampairs.customer.data.db.toEntity
import com.ampairs.customer.domain.Customer
import java.lang.reflect.Proxy
import com.ampairs.sync.SyncEntity
import com.ampairs.sync.SyncResult
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** [CustomerSyncDelegate] against the real workspace schema (in-memory SQLite) and a fake server. */
class CustomerSyncDelegateTest {
    private val db = Room.inMemoryDatabaseBuilder<AmpairsWorkspaceDatabase>()
        .setDriver(BundledSQLiteDriver())
        .build()
    private val server = FakeServer()
    private val dao = db.customerDao()
    private val delegate = CustomerSyncDelegate(server.api, dao, db.syncStateDao())

    @AfterTest
    fun closeDatabase() = db.close()

    @Test
    fun `push sends unsynced rows and marks them synced`() = runBlocking {
        dao.insertCustomer(row("A"))

        assertEquals(1, assertIs<SyncResult.Success>(delegate.pushPendingToServer()).count)

        assertEquals(listOf("A"), server.pushed.flatten().map { it.uid })
        assertTrue(isSynced("A"))
    }

    @Test
    fun `a failed push keeps the row for the next attempt`() = runBlocking {
        dao.insertCustomer(row("A"))
        server.failOnPush = setOf(1)

        assertIs<SyncResult.Failure>(delegate.pushPendingToServer())
        assertTrue(!isSynced("A"))

        assertIs<SyncResult.Success>(delegate.pushPendingToServer())
        assertTrue(isSynced("A"))
    }

    @Test
    fun `a partly failed push reports failure so dependents wait`() = runBlocking {
        repeat(101) { dao.insertCustomer(row("A$it")) }
        server.failOnPush = setOf(2)

        assertIs<SyncResult.Failure>(delegate.pushPendingToServer())
        Unit
    }

    @Test
    fun `an edit made while its row is being pushed is not lost`() = runBlocking {
        dao.insertCustomer(row("A", note = "before"))
        server.duringPush = { dao.insertCustomer(row("A", note = "after")) }

        delegate.pushPendingToServer()

        assertEquals("after", note("A"))
        assertTrue(!isSynced("A"), "the edit never reached the server, so the row must stay unsynced")
    }

    @Test
    fun `pull stores server rows as synced and advances the checkpoint`() = runBlocking {
        db.syncStateDao().markPendingPush(SyncEntity.CUSTOMER, 0)
        server.pages = listOf(
            listOf(remote("A", updatedAt = "2026-01-01T00:00:00Z")),
            listOf(remote("B", updatedAt = "2026-01-02T00:00:00Z")),
        )

        assertEquals(2, assertIs<SyncResult.Success>(delegate.pullFromServer()).count)

        assertTrue(isSynced("A") && isSynced("B"))
        assertEquals("2026-01-02T00:00:00Z", db.syncStateDao().getLastSyncedAtIso(SyncEntity.CUSTOMER))
    }

    @Test
    fun `pull does not overwrite or delete a local unsynced edit`() = runBlocking {
        dao.insertCustomer(row("A", note = "mine"))
        dao.insertCustomer(row("B", note = "mine"))
        server.pages = listOf(listOf(remote("A", note = "theirs"), remote("B", deleted = true)))

        delegate.pullFromServer()

        assertEquals("mine", note("A"))
        assertEquals("mine", note("B"))
    }

    @Test
    fun `pull removes rows deleted on the server`() = runBlocking {
        dao.insertCustomer(row("A").copy(synced = true))
        server.pages = listOf(listOf(remote("A", deleted = true)))

        delegate.pullFromServer()

        assertNull(dao.getCustomerById("A"))
    }

    @Test
    fun `push sends a local delete and then drops the row`() = runBlocking {
        dao.insertCustomer(row("A").copy(active = false))

        delegate.pushPendingToServer()

        assertEquals(false, server.pushed.single().single().active)
        assertNull(dao.getCustomerById("A"))
    }

    private suspend fun isSynced(id: String) = assertNotNull(dao.getCustomerById(id)).synced == true
    private suspend fun note(id: String) = dao.getCustomerById(id)?.address

    private fun row(id: String, note: String = "") =
        Customer(uid = id, name = "Customer $id", address = note).toEntity().copy(synced = false)

    private fun remote(id: String, note: String = "", updatedAt: String? = null, deleted: Boolean = false) = Customer(
        uid = id, name = "Customer $id", address = note, updatedAt = updatedAt, status = if (deleted) "DELETED" else "ACTIVE",
    )

    private class FakeServer {
        val pushed = mutableListOf<List<Customer>>()
        var pages: List<List<Customer>> = emptyList()
        var failOnPush = emptySet<Int>()
        var duringPush: suspend () -> Unit = {}
        private var pushCalls = 0

        private suspend fun receive(rows: List<Customer>): List<Customer> {
            duringPush()
            if (++pushCalls in failOnPush) error("server unavailable")
            pushed += rows
            return rows
        }

        private fun page(page: Int): PageResponse<Customer> = PageResponse(
            content = pages.getOrElse(page) { emptyList() }, pageNumber = page, pageSize = 100,
            totalPages = pages.size, totalElements = pages.sumOf { it.size }.toLong(),
            hasNext = page < pages.lastIndex, hasPrevious = page > 0, first = page == 0, last = page >= pages.lastIndex,
        )

        private val unused = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(CustomerApi::class.java)) { _, method, _ ->
            error("unexpected call to ${method.name}")
        } as CustomerApi

        val api = object : CustomerApi by unused {
            override suspend fun bulkUpdateCustomers(customers: List<Customer>) = receive(customers)
            override suspend fun getCustomers(lastSync: String, page: Int, size: Int, sortBy: String, sortDir: String) = page(page)
        }
    }
}
