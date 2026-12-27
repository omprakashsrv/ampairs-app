package com.ampairs.payment.sync

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.ampairs.common.model.PageResponse
import com.ampairs.database.AmpairsWorkspaceDatabase
import com.ampairs.payment.data.api.PaymentApi
import com.ampairs.payment.data.api.PaymentVoucherApiModel
import com.ampairs.payment.data.db.entity.PaymentVoucherEntity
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

/** [PaymentVoucherSyncDelegate] against the real workspace schema (in-memory SQLite) and a fake server. */
class PaymentVoucherSyncDelegateTest {
    private val db = Room.inMemoryDatabaseBuilder<AmpairsWorkspaceDatabase>()
        .setDriver(BundledSQLiteDriver())
        .build()
    private val server = FakeServer()
    private val dao = db.paymentVoucherDao()
    private val delegate = PaymentVoucherSyncDelegate(server.api, dao, db.syncStateDao())

    @AfterTest
    fun closeDatabase() = db.close()

    @Test
    fun `push sends unsynced rows and marks them synced`() = runBlocking {
        dao.insert(row("A"))

        assertEquals(1, assertIs<SyncResult.Success>(delegate.pushPendingToServer()).count)

        assertEquals(listOf("A"), server.pushed.flatten().map { it.uid })
        assertTrue(isSynced("A"))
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
        db.syncStateDao().markPendingPush(SyncEntity.PAYMENT_VOUCHER, 0)
        server.pages = listOf(
            listOf(remote("A", updatedAt = "2026-01-01T00:00:00Z")),
            listOf(remote("B", updatedAt = "2026-01-02T00:00:00Z")),
        )

        assertEquals(2, assertIs<SyncResult.Success>(delegate.pullFromServer()).count)

        assertTrue(isSynced("A") && isSynced("B"))
        assertEquals("2026-01-02T00:00:00Z", db.syncStateDao().getLastSyncedAtIso(SyncEntity.PAYMENT_VOUCHER))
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

        assertNull(dao.getByUid("A"))
    }

    @Test
    fun `push sends a local delete and then drops the row`() = runBlocking {
        dao.insert(row("A").copy(active = 0))

        delegate.pushPendingToServer()

        assertEquals(false, server.pushed.single().single().active)
        assertNull(dao.getByUid("A"))
    }

    @Test
    fun `amounts are sent exactly`() = runBlocking {
        dao.insert(row("A"))

        delegate.pushPendingToServer()

        assertEquals("123.45", server.pushed.single().single().totalAmount)
    }

    private suspend fun isSynced(id: String) = assertNotNull(dao.getByUid(id)).synced == 1L
    private suspend fun note(id: String) = dao.getByUid(id)?.narration

    private fun row(id: String, note: String = "") =
        PaymentVoucherEntity(uid = id, party_uid = "C", voucher_date = "2026-01-01", total_minor = 12345, narration = note)

    private fun remote(id: String, note: String = "", updatedAt: String? = null, deleted: Boolean = false) =
        PaymentVoucherApiModel(uid = id, partyUid = "C", narration = note, updatedAt = updatedAt, active = !deleted)

    private class FakeServer {
        val pushed = mutableListOf<List<PaymentVoucherApiModel>>()
        var pages: List<List<PaymentVoucherApiModel>> = emptyList()
        var failOnPush = emptySet<Int>()
        var duringPush: suspend () -> Unit = {}
        private var pushCalls = 0

        private suspend fun receive(rows: List<PaymentVoucherApiModel>): List<PaymentVoucherApiModel> {
            duringPush()
            if (++pushCalls in failOnPush) error("server unavailable")
            pushed += rows
            return rows
        }

        private fun page(page: Int): PageResponse<PaymentVoucherApiModel> = PageResponse(
            content = pages.getOrElse(page) { emptyList() }, pageNumber = page, pageSize = 100,
            totalPages = pages.size, totalElements = pages.sumOf { it.size }.toLong(),
            hasNext = page < pages.lastIndex, hasPrevious = page > 0, first = page == 0, last = page >= pages.lastIndex,
        )

        private val unused = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(PaymentApi::class.java)) { _, method, _ ->
            error("unexpected call to ${method.name}")
        } as PaymentApi

        val api = object : PaymentApi by unused {
            override suspend fun pushVouchers(vouchers: List<PaymentVoucherApiModel>) = receive(vouchers)
            override suspend fun getVouchersSync(lastSync: String, page: Int, size: Int) = page(page)
        }
    }
}
