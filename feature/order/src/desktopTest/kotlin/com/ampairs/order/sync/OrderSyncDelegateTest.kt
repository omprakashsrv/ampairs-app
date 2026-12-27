package com.ampairs.order.sync

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.ampairs.common.model.PageResponse
import com.ampairs.database.AmpairsWorkspaceDatabase
import com.ampairs.order.api.OrderApi
import com.ampairs.order.api.model.OrderApiModel
import com.ampairs.order.db.entity.OrderEntity
import com.ampairs.common.model.Response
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

/** [OrderSyncDelegate] against the real workspace schema (in-memory SQLite) and a fake server. */
class OrderSyncDelegateTest {
    private val db = Room.inMemoryDatabaseBuilder<AmpairsWorkspaceDatabase>()
        .setDriver(BundledSQLiteDriver())
        .build()
    private val server = FakeServer()
    private val dao = db.orderDao()
    private val delegate = OrderSyncDelegate(server, dao, db.syncStateDao())

    @AfterTest
    fun closeDatabase() = db.close()

    @Test
    fun `push sends unsynced rows and marks them synced`() = runBlocking {
        dao.insert(row("A"))

        assertEquals(1, assertIs<SyncResult.Success>(delegate.pushPendingToServer()).count)

        assertEquals(listOf("A"), server.pushed.flatten().map { it.id })
        assertTrue(isSynced("A"))
    }

    @Test
    fun `tax-inclusive pricing travels both ways`() = runBlocking {
        dao.insert(row("A").copy(price_mode = "TAX_INCLUSIVE", overall_discount_mode = "PRE_TAX_APPORTIONED"))

        delegate.pushPendingToServer()
        assertEquals("TAX_INCLUSIVE" to "PRE_TAX_APPORTIONED", server.pushed.flatten().single().let { it.priceMode to it.overallDiscountMode })

        server.pages = listOf(listOf(remote("B").copy(priceMode = "TAX_INCLUSIVE", overallDiscountMode = "PRE_TAX_APPORTIONED")))
        delegate.pullFromServer()
        assertEquals("TAX_INCLUSIVE" to "PRE_TAX_APPORTIONED", dao.selectById("B")?.let { it.price_mode to it.overall_discount_mode })
    }

    @Test
    fun `a failed push keeps the row for the next attempt`() = runBlocking {
        dao.insert(row("A"))
        server.failOnPush = setOf(1)

        assertIs<SyncResult.Failure>(delegate.pushPendingToServer())
        assertTrue(!isSynced("A"))

        assertIs<SyncResult.Success>(delegate.pushPendingToServer())
        assertTrue(isSynced("A"))
    }

    @Test
    fun `a partly failed push reports failure so dependents wait`() = runBlocking {
        repeat(101) { dao.insert(row("A$it")) }
        server.failOnPush = setOf(2)

        assertIs<SyncResult.Failure>(delegate.pushPendingToServer())
        Unit
    }

    @Test
    fun `an edit made while its row is being pushed is not lost`() = runBlocking {
        dao.insert(row("A", note = "before"))
        server.duringPush = { dao.insert(row("A", note = "after")) }

        delegate.pushPendingToServer()

        assertEquals("after", note("A"))
        assertTrue(!isSynced("A"), "the edit never reached the server, so the row must stay unsynced")
    }

    @Test
    fun `pull stores server rows as synced and advances the checkpoint`() = runBlocking {
        db.syncStateDao().markPendingPush(SyncEntity.ORDER, 0)
        server.pages = listOf(
            listOf(remote("A", updatedAt = "2026-01-01T00:00:00Z")),
            listOf(remote("B", updatedAt = "2026-01-02T00:00:00Z")),
        )

        assertEquals(2, assertIs<SyncResult.Success>(delegate.pullFromServer()).count)

        assertTrue(isSynced("A") && isSynced("B"))
        assertEquals("2026-01-02T00:00:00Z", db.syncStateDao().getLastSyncedAtIso(SyncEntity.ORDER))
    }

    @Test
    fun `pull does not overwrite or delete a local unsynced edit`() = runBlocking {
        dao.insert(row("A", note = "mine"))
        dao.insert(row("B", note = "mine"))
        server.pages = listOf(listOf(remote("A", note = "theirs"), remote("B", deleted = true)))

        delegate.pullFromServer()

        assertEquals("mine", note("A"))
        assertEquals("mine", note("B"))
    }

    @Test
    fun `pull removes rows deleted on the server`() = runBlocking {
        dao.insert(row("A").copy(synced = 1L))
        server.pages = listOf(listOf(remote("A", deleted = true)))

        delegate.pullFromServer()

        assertNull(dao.selectById("A"))
    }

    private suspend fun isSynced(id: String) = assertNotNull(dao.selectById(id)).synced == 1L
    private suspend fun note(id: String) = dao.selectById(id)?.customer_name

    private fun row(id: String, note: String = "") = OrderEntity(
        id = id, order_number = id, order_date = "2026-01-01T00:00:00Z", status = "DRAFT",
        customer_id = "C", customer_name = note, customer_gst = "",
        total_cost = 0.0, total_tax = 0.0, total_items = 0, total_quantity = 0.0, base_price = 0.0,
    )

    private fun remote(id: String, note: String = "", updatedAt: String? = null, deleted: Boolean = false) = OrderApiModel(
        id = id, orderDate = "2026-01-01T00:00:00Z", customerName = note, updatedAt = updatedAt, active = !deleted,
    )

    private class FakeServer : OrderApi {
        val pushed = mutableListOf<List<OrderApiModel>>()
        var pages: List<List<OrderApiModel>> = emptyList()
        var failOnPush = emptySet<Int>()
        var duringPush: suspend () -> Unit = {}
        private var pushCalls = 0

        private suspend fun receive(rows: List<OrderApiModel>): List<OrderApiModel> {
            duringPush()
            if (++pushCalls in failOnPush) error("server unavailable")
            pushed += rows
            return rows
        }

        private fun page(page: Int): PageResponse<OrderApiModel> = PageResponse(
            content = pages.getOrElse(page) { emptyList() }, pageNumber = page, pageSize = 100,
            totalPages = pages.size, totalElements = pages.sumOf { it.size }.toLong(),
            hasNext = page < pages.lastIndex, hasPrevious = page > 0, first = page == 0, last = page >= pages.lastIndex,
        )

        override suspend fun createInvoice(order: OrderApiModel): Response<OrderApiModel> = error("not used")
        override suspend fun bulkUpdateOrders(orders: List<OrderApiModel>) = receive(orders)
        override suspend fun getOrdersSync(lastSync: String, page: Int, size: Int, sortBy: String, sortDir: String) = page(page)
    }
}
