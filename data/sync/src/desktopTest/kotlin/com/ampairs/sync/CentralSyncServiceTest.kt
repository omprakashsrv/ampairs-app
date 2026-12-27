package com.ampairs.sync

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.ampairs.database.AmpairsWorkspaceDatabase
import com.ampairs.sync.db.SyncPersistStatus
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** [CentralSyncService] with the real sync-state table (in-memory SQLite) and scripted delegates. */
class CentralSyncServiceTest {
    private val db = Room.inMemoryDatabaseBuilder<AmpairsWorkspaceDatabase>()
        .setDriver(BundledSQLiteDriver())
        .build()
    private val dao = db.syncStateDao()
    private val order = FakeDelegate(SyncEntity.ORDER)
    private val invoice = FakeDelegate(SyncEntity.INVOICE, pushDependencies = listOf(SyncEntity.ORDER))
    private val service = CentralSyncService().apply { setDelegates { listOf(order, invoice).associateBy { it.entity } } }

    @AfterTest
    fun tearDown() {
        service.stop()
        db.close()
    }

    @Test
    fun `a local write is pushed`() = runBlocking {
        service.start(dao)

        order.write("A")

        eventually { order.pushed == listOf(listOf("A")) && status(SyncEntity.ORDER) == SyncPersistStatus.IDLE }
    }

    @Test
    fun `a write made during a push is pushed next`() = runBlocking {
        order.duringFirstPush = { order.write("B") }
        service.start(dao)

        order.write("A")

        eventually { order.pushed == listOf(listOf("A"), listOf("B")) && status(SyncEntity.ORDER) == SyncPersistStatus.IDLE }
    }

    @Test
    fun `a dependent waits for a parent written during the parent's push`() = runBlocking {
        val log = mutableListOf<String>()
        order.log = log
        invoice.log = log
        order.duringFirstPush = {
            order.write("order 2")
            invoice.write("invoice of order 2")
        }
        service.start(dao)

        order.write("order 1")

        eventually { invoice.pushed.isNotEmpty() }
        assertEquals(listOf("order 1", "order 2", "invoice of order 2"), log.toList())
    }

    @Test
    fun `a pull does not cancel a pending push`() = runBlocking {
        order.failPushes = true
        service.start(dao)
        order.write("A")
        eventually { order.pushAttempts == 1 && service.stateOf(SyncEntity.ORDER) is SyncStatus.Failed }

        service.emit(SyncEvent.TriggerPull(SyncEntity.ORDER))
        eventually { order.pulls == 1 && service.stateOf(SyncEntity.ORDER) is SyncStatus.PendingPush }
        assertEquals(SyncPersistStatus.PENDING_PUSH, status(SyncEntity.ORDER))

        service.onBackendEvent(SyncEntity.ORDER.entityType, "X", "UPDATED")
        eventually { order.backendEvents == 1 }
        delay(200)
        assertEquals(SyncPersistStatus.PENDING_PUSH, status(SyncEntity.ORDER))

        order.failPushes = false
        service.onConnectionRestored()
        eventually { order.pushed == listOf(listOf("A")) && status(SyncEntity.ORDER) == SyncPersistStatus.IDLE }
    }

    @Test
    fun `a failed push waits instead of retrying in a loop`() = runBlocking {
        order.failPushes = true
        service.start(dao)

        order.write("A")
        eventually { order.pushAttempts == 1 }
        order.write("B")
        delay(500)

        assertEquals(1, order.pushAttempts)
        assertEquals(SyncPersistStatus.PENDING_PUSH, status(SyncEntity.ORDER))
    }

    @Test
    fun `a push left over from the last run is replayed`() = runBlocking {
        order.write("A")

        service.start(dao)

        eventually { order.pushed == listOf(listOf("A")) }
    }

    @Test
    fun `an interrupted push that left no request is requested at the start`() = runBlocking {
        order.interruptedPush = { true }

        service.start(dao)

        eventually { order.pushAttempts == 1 && status(SyncEntity.ORDER) == SyncPersistStatus.IDLE }
        delay(200)
        assertEquals(1, order.pushAttempts)
        assertEquals(0, invoice.pushAttempts)
    }

    @Test
    fun `sync still works when the check for interrupted pushes fails`() = runBlocking {
        order.interruptedPush = { error("database closed") }
        service.start(dao)

        order.write("A")

        eventually { order.pushed == listOf(listOf("A")) }
    }

    @Test
    fun `sync status changes keep the pull checkpoint`() = runBlocking {
        order.write("A")
        dao.setLastSyncedAtIso(SyncEntity.ORDER, "2026-01-01T00:00:00Z")

        service.start(dao)
        eventually { status(SyncEntity.ORDER) == SyncPersistStatus.IDLE }

        assertEquals("2026-01-01T00:00:00Z", dao.getLastSyncedAtIso(SyncEntity.ORDER))
    }

    @Test
    fun `requests made in the same millisecond are told apart`() = runBlocking {
        dao.markPendingPush(SyncEntity.ORDER, now = 5)
        val first = dao.pendingPushRequest(SyncEntity.ORDER)
        dao.markPendingPush(SyncEntity.ORDER, now = 5)

        assertFalse(dao.completePush(SyncEntity.ORDER, first, now = 6))
        assertEquals(SyncPersistStatus.PENDING_PUSH, status(SyncEntity.ORDER))
        assertTrue(dao.completePush(SyncEntity.ORDER, dao.pendingPushRequest(SyncEntity.ORDER), now = 7))
        assertEquals(SyncPersistStatus.IDLE, status(SyncEntity.ORDER))
    }

    private fun CentralSyncService.stateOf(entity: SyncEntity) = syncStates.value[entity]?.status
    private suspend fun status(entity: SyncEntity) = dao.getAll().single { it.entityName == entity }.statusName

    private suspend fun eventually(condition: suspend () -> Boolean) = withTimeout(5_000) {
        while (!condition()) delay(10)
    }

    /** Keeps "unsynced rows" in memory; [write] does what a repository does: store, then flag. */
    private inner class FakeDelegate(
        override val entity: SyncEntity,
        override val pushDependencies: List<SyncEntity> = emptyList(),
    ) : SyncDelegate {
        private val unsynced = mutableListOf<String>()
        val pushed = mutableListOf<List<String>>()
        var log = mutableListOf<String>()
        var pushAttempts = 0
        var pulls = 0
        var backendEvents = 0
        var failPushes = false
        var interruptedPush: () -> Boolean = { false }
        var duringFirstPush: suspend () -> Unit = {}

        suspend fun write(row: String) {
            unsynced += row
            dao.markPendingPush(entity, now = 0)
        }

        override suspend fun pushPendingToServer(): SyncResult {
            pushAttempts++
            val batch = unsynced.toList()
            if (failPushes) return SyncResult.Failure(Exception("server unavailable"))
            if (batch.isEmpty()) return SyncResult.Success(0)
            if (pushed.isEmpty()) duringFirstPush()
            unsynced -= batch.toSet()
            pushed += batch
            log += batch
            return SyncResult.Success(batch.size)
        }

        override suspend fun hasInterruptedPush() = interruptedPush()

        override suspend fun pullFromServer(): SyncResult {
            pulls++
            return SyncResult.Success(0)
        }

        override suspend fun handleBackendEvent(entityId: String, eventType: String): SyncResult {
            backendEvents++
            return SyncResult.Success(0)
        }
    }
}
