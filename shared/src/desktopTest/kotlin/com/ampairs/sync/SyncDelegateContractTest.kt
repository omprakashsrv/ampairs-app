package com.ampairs.sync

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.ampairs.database.AmpairsWorkspaceDatabase
import com.ampairs.sync.Feature.BATCHED_PUSH
import com.ampairs.sync.Feature.CHECKPOINT
import com.ampairs.sync.Feature.LOCAL_DELETE
import com.ampairs.sync.Feature.SERVER_DELETE
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * The rules every pushing delegate must keep, run for each entry of [syncSubjects] against the real
 * workspace schema (in-memory SQLite) and a fake server. A new syncable resource needs an entry there.
 */
@RunWith(Parameterized::class)
class SyncDelegateContractTest(
    @Suppress("unused") private val name: String,
    private val rule: Rule,
    factory: SubjectFactory,
) {
    private val db = Room.inMemoryDatabaseBuilder<AmpairsWorkspaceDatabase>()
        .setDriver(BundledSQLiteDriver())
        .build()
    private val subject = factory.create(db)

    @After
    fun closeDatabase() = db.close()

    @Test
    fun keeps() = runBlocking { rule.check(subject, db) }

    class Rule(val name: String, val needs: Feature? = null, val check: suspend (SyncSubject<*>, AmpairsWorkspaceDatabase) -> Unit)

    companion object {
        private val rules = listOf(
            Rule("push sends unsynced rows and marks them synced") { it, _ ->
                it.saveLocal(TestRow("A", "mine"))
                it.saveLocal(TestRow("S", "old"), synced = true)

                assertIs<SyncResult.Success>(it.delegate.pushPendingToServer())

                assertEquals(listOf(PushedRow("A", active = true)), it.pushed)
                assertEquals(LocalRow("mine", synced = true), it.load("A"))
            },
            Rule("a failed push keeps the row for the next attempt") { it, _ ->
                it.saveLocal(TestRow("A", "mine"))
                it.failOnPush(1)

                assertIs<SyncResult.Failure>(it.delegate.pushPendingToServer())
                assertEquals(LocalRow("mine", synced = false), it.load("A"))

                assertIs<SyncResult.Success>(it.delegate.pushPendingToServer())
                assertEquals(LocalRow("mine", synced = true), it.load("A"))
            },
            Rule("a partly failed push reports failure so dependents wait", BATCHED_PUSH) { it, _ ->
                repeat(101) { i -> it.saveLocal(TestRow("A$i")) }
                it.failOnPush(2)

                assertIs<SyncResult.Failure>(it.delegate.pushPendingToServer())
                assertTrue(it.pushed.isNotEmpty())
            },
            Rule("an edit made while its row is being pushed is not lost") { it, _ ->
                it.saveLocal(TestRow("A", "before"))
                it.duringPush { it.saveLocal(TestRow("A", "after")) }

                it.delegate.pushPendingToServer()
                assertEquals(LocalRow("after", synced = false), it.load("A"))

                it.duringPush {}
                it.delegate.pushPendingToServer()
                assertEquals(LocalRow("after", synced = true), it.load("A"))
            },
            Rule("push sends a local delete and then drops the row", LOCAL_DELETE) { it, _ ->
                it.saveLocal(TestRow("A", active = false))

                assertIs<SyncResult.Success>(it.delegate.pushPendingToServer())

                assertEquals(listOf(PushedRow("A", active = false)), it.pushed)
                assertNull(it.load("A"))
            },
            Rule("pull stores the rows of every page as synced") { it, _ ->
                it.serve(List(100) { i -> TestRow("A$i", "theirs") }, listOf(TestRow("B", "theirs")))

                assertIs<SyncResult.Success>(it.delegate.pullFromServer())

                assertEquals(LocalRow("theirs", synced = true), it.load("A0"))
                assertEquals(LocalRow("theirs", synced = true), it.load("B"))
            },
            Rule("pull advances the checkpoint to the newest row", CHECKPOINT) { it, db ->
                db.syncStateDao().markPendingPush(it.entity, 0)
                it.serve(listOf(TestRow("A", updatedAt = "2026-01-02T00:00:00Z"), TestRow("B", updatedAt = "2026-01-01T00:00:00Z")))

                it.delegate.pullFromServer()

                assertEquals("2026-01-02T00:00:00Z", db.syncStateDao().getLastSyncedAtIso(it.entity))
            },
            Rule("pull does not overwrite a local unsynced edit") { it, _ ->
                it.saveLocal(TestRow("A", "mine"))
                it.serve(listOf(TestRow("A", "theirs")))

                it.delegate.pullFromServer()

                assertEquals(LocalRow("mine", synced = false), it.load("A"))
            },
            Rule("pull does not delete a local unsynced edit", SERVER_DELETE) { it, _ ->
                it.saveLocal(TestRow("A", "mine"))
                it.serve(listOf(TestRow("A", active = false), TestRow("B")))

                it.delegate.pullFromServer()

                assertEquals(LocalRow("mine", synced = false), it.load("A"))
            },
            Rule("pull removes rows deleted on the server", SERVER_DELETE) { it, _ ->
                it.saveLocal(TestRow("A"), synced = true)
                it.serve(listOf(TestRow("A", active = false), TestRow("B")))

                it.delegate.pullFromServer()

                assertNull(it.load("A"))
            },
        )

        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun cases(): List<Array<Any>> = syncSubjects.flatMap { subject ->
            rules.filter { it.needs == null || it.needs !in subject.without }
                .map { arrayOf("${subject.name}: ${it.name}", it, subject) }
        }
    }
}
