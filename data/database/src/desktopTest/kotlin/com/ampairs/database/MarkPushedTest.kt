package com.ampairs.database

import androidx.room3.Room
import androidx.room3.RoomDatabase
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.ampairs.file.db.entity.FileEntity
import com.ampairs.inventory.data.db.InventoryTransactionEntity
import com.ampairs.invoice.db.entity.InvoiceEntity
import com.ampairs.invoice.db.entity.InvoiceItemEntity
import com.ampairs.order.db.entity.OrderEntity
import com.ampairs.order.db.entity.OrderItemEntity
import com.ampairs.payment.data.db.entity.PartyBalanceEntity
import com.ampairs.purchase.db.entity.PurchaseEntity
import com.ampairs.purchase.db.entity.PurchaseItemEntity
import com.ampairs.sequence.data.db.entity.SequenceAllocationEntity
import com.ampairs.tax.data.db.entity.TaxCodeEntity
import com.ampairs.unit.data.db.entity.UnitConversionEntity
import kotlin.reflect.KClass
import kotlin.reflect.KFunction
import kotlin.reflect.KParameter
import kotlin.reflect.full.callSuspend
import kotlin.reflect.full.declaredMemberFunctions
import kotlin.reflect.full.primaryConstructor
import kotlin.reflect.full.valueParameters
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking

/**
 * After a successful push, a row may be marked synced (or dropped, if deleted) only when it is still
 * what was pushed. Runs against the real workspace schema in memory.
 */
class MarkPushedTest {
    private val db = Room.inMemoryDatabaseBuilder<AmpairsWorkspaceDatabase>()
        .setDriver(BundledSQLiteDriver())
        .build()

    @AfterTest
    fun closeDatabase() = db.close()

    /** Every DAO of the database with a `markPushed(row)`; a new table is covered automatically. */
    @Test
    fun `an edit made during the push survives in every table`() = runBlocking {
        val tables = singleRowTables()
        assertTrue(tables.size >= 24, "expected every single-row table, found ${tables.map { it.name }}")
        tables.forEach { table ->
            table.insert(table.sample())
            val pushed = assertNotNull(table.unsynced().single())
            val edited = table.edit(pushed)

            table.insert(edited)
            table.markPushed(pushed)
            assertEquals(listOf(edited), table.unsynced(), "${table.name}: the edit must stay unsynced")

            table.markPushed(edited)
            assertEquals(emptyList<Any?>(), table.unsynced(), "${table.name}: an unchanged row must become synced")
            assertEquals(1, table.count(), "${table.name}: the synced row must be kept")
        }
    }

    @Test
    fun `a deleted row is dropped once pushed, unless it changed`() = runBlocking {
        val tables = singleRowTables().filter { it.canDelete }
        assertTrue(tables.size >= 20, "expected every table with soft-delete, found ${tables.map { it.name }}")
        tables.forEach { table ->
            table.insert(table.sample())
            val active = assertNotNull(table.unsynced().single())
            val deleted = table.delete(active)

            table.insert(deleted)
            table.markPushed(active)
            assertEquals(1, table.count(), "${table.name}: the delete was not pushed yet")

            table.markPushed(deleted)
            assertEquals(0, table.count(), "${table.name}: the pushed delete must be dropped")
        }
    }

    @Test
    fun `an order stays unsynced when only a line was edited during the push`() = runBlocking {
        val dao = db.orderDao()
        val order = sample<OrderEntity>("id" to "O")
        val kept = sample<OrderItemEntity>("id" to "L1", "order_id" to "O")
        val removed = sample<OrderItemEntity>("id" to "L2", "order_id" to "O")
        dao.saveOrder(order, listOf(kept, removed))
        dao.saveOrder(order, listOf(kept))
        val pushed = assertNotNull(dao.getOrderById("O"))
        assertEquals(mapOf("L1" to 1, "L2" to 0), pushed.orderItems.associate { it.id to it.active })

        dao.saveOrder(order, listOf(kept.copy(quantity = 9.0)))
        dao.markPushed(pushed)
        assertEquals(0L, dao.selectById("O")?.synced)
        assertEquals(2, dao.getOrderById("O")?.orderItems?.size)

        dao.markPushed(assertNotNull(dao.getOrderById("O")))
        assertEquals(1L, dao.selectById("O")?.synced)
        assertEquals(listOf("L1"), dao.getOrderById("O")?.orderItems?.map { it.id })
    }

    @Test
    fun `an invoice stays unsynced when only a line was edited during the push`() = runBlocking {
        val dao = db.invoiceDao()
        val invoice = sample<InvoiceEntity>("id" to "I")
        val kept = sample<InvoiceItemEntity>("id" to "L1", "invoice_id" to "I")
        val removed = sample<InvoiceItemEntity>("id" to "L2", "invoice_id" to "I")
        dao.saveInvoice(invoice, listOf(kept, removed))
        dao.saveInvoice(invoice, listOf(kept))
        val pushedItems = dao.getInvoiceItemsRaw("I")
        assertEquals(mapOf("L1" to 1L, "L2" to 0L), pushedItems.associate { it.id to it.active })

        dao.saveInvoice(invoice, listOf(kept.copy(quantity = 9.0)))
        dao.markPushed(assertNotNull(dao.selectById("I")), pushedItems)
        assertEquals(0L, dao.selectById("I")?.synced)
        assertEquals(2, dao.getInvoiceItemsRaw("I").size)

        dao.markPushed(assertNotNull(dao.selectById("I")), dao.getInvoiceItemsRaw("I"))
        assertEquals(1L, dao.selectById("I")?.synced)
        assertEquals(listOf("L1"), dao.getInvoiceItemsRaw("I").map { it.id })
    }

    @Test
    fun `a purchase stays unsynced when only a line was edited during the push`() = runBlocking {
        val dao = db.purchaseDao()
        val purchase = sample<PurchaseEntity>("id" to "P")
        val line = sample<PurchaseItemEntity>("id" to "L", "purchase_id" to "P")
        dao.savePurchaseWithItems(purchase, listOf(line.copy(quantity = 9.0)))

        dao.markPushed(assertNotNull(dao.selectById("P")), listOf(line))
        assertEquals(0L, dao.selectById("P")?.synced)

        dao.markPushed(assertNotNull(dao.selectById("P")), dao.getPurchaseItems("P"))
        assertEquals(1L, dao.selectById("P")?.synced)

        dao.insertPurchase(purchase.copy(active = 0))
        val deleted = assertNotNull(dao.selectById("P"))
        dao.markPushed(deleted, dao.getPurchaseItems("P"))
        assertNull(dao.selectById("P"))
        assertEquals(emptyList<Any?>(), dao.getPurchaseItems("P"))
    }

    @Test
    fun `unit conversions stay unsynced when one was edited during the push`() = runBlocking {
        val dao = db.unitConversionDao()
        val pushed = sample<UnitConversionEntity>("id" to "C", "productId" to "P")
        dao.insertUnitConversion(pushed.copy(multiplier = 12.0))

        dao.markPushed("P", listOf(pushed))
        assertEquals(1, dao.unsyncedCountForProduct("P"))

        dao.markPushed("P", listOf(pushed.copy(multiplier = 12.0, createdAt = null)))
        assertEquals(0, dao.unsyncedCountForProduct("P"))
    }

    @Test
    fun `an opening balance edited during the push is not replaced by the server's`() = runBlocking {
        val dao = db.partyBalanceDao()
        val pushed = sample<PartyBalanceEntity>("uid" to "B")
        val fromServer = pushed.copy(opening_as_of = "server")

        dao.insert(pushed.copy(opening_minor = 500))
        dao.markPushed(pushed, fromServer)
        assertEquals(500L to 0L, dao.getByUid("B")?.let { it.opening_minor to it.synced })

        // Recomputing the closing balance is not an edit.
        dao.insert(pushed.copy(cached_closing_minor = 700, last_computed_at = "later"))
        dao.markPushed(pushed, fromServer)
        assertEquals("server" to 1L, dao.getByUid("B")?.let { it.opening_as_of to it.synced })
    }

    @Test
    fun `a stock movement edited during the push is not replaced by the server's`() = runBlocking {
        val dao = db.inventoryTransactionDao()
        val pushed = sample<InventoryTransactionEntity>("id" to "M")
        val edited = pushed.copy(notes = "edited")
        dao.insertMovement(edited)

        dao.markPushed(pushed, resolved = pushed)
        assertEquals(edited, dao.getMovementById("M"))

        dao.markPushed(edited, resolved = edited.copy(notes = "server"))
        assertEquals(edited.copy(notes = "server", synced = true), dao.getMovementById("M"))
    }

    @Test
    fun `a number issued during the report stays unsynced`() = runBlocking {
        val dao = db.sequenceAllocationDao()
        val reported = sample<SequenceAllocationEntity>("uid" to "S")
        val advanced = reported.copy(nextAvailable = reported.nextAvailable + 1)
        dao.insertAllocation(advanced)

        dao.markReported(reported, "EXHAUSTED")
        assertEquals(advanced, dao.getByUid("S"))

        dao.markReported(advanced, "EXHAUSTED")
        assertEquals(advanced.copy(status = "EXHAUSTED", synced = true), dao.getByUid("S"))
    }

    @Test
    fun `using a tax code during the push does not count as an edit`() = runBlocking {
        val dao = db.taxCodeDao()
        val pushed = sample<TaxCodeEntity>("id" to "T")
        dao.insert(pushed)
        dao.incrementUsageCount("T", Instant.fromEpochSeconds(9))

        dao.markPushed(pushed)

        assertEquals("SYNCED", dao.getById("T")?.syncStatus)
        assertEquals(pushed.usageCount + 1, dao.getById("T")?.usageCount)
    }

    @Test
    fun `a file deleted while it was uploading is still deleted on the server`() = runBlocking {
        val dao = db.fileDao()
        dao.insert(sample<FileEntity>("uid" to "F"))
        dao.softDelete("F")

        dao.markUploaded("F", "url", "thumb")

        assertEquals(listOf("F"), dao.getPendingDeletes().map { it.uid })
    }

    private fun singleRowTables(): List<Table> = AmpairsWorkspaceDatabase::class.declaredMemberFunctions
        .filter { it.isAbstract && it.valueParameters.isEmpty() && it.name.endsWith("Dao") }
        .mapNotNull { accessor ->
            val daoClass = accessor.returnType.classifier as KClass<*>
            val markPushed = daoClass.declaredMemberFunctions.singleOrNull { it.name == "markPushed" } ?: return@mapNotNull null
            val row = markPushed.valueParameters.singleOrNull()?.type?.classifier as? KClass<*>
            // OrderModel is an aggregate, not a row; it has its own test.
            if (row == null || !row.simpleName!!.endsWith("Entity")) null
            else Table(daoClass, assertNotNull(accessor.call(db)), row, markPushed)
        }

    private inner class Table(
        private val daoClass: KClass<*>,
        private val dao: Any,
        private val row: KClass<*>,
        private val markPushed: KFunction<*>,
    ) {
        val name = daoClass.simpleName
        private val fields = row.primaryConstructor!!.parameters.associateBy { it.name!! }
        private val deletion: Pair<String, Any>? = when {
            "soft_deleted" in fields && name == "ProductDao" -> "soft_deleted" to 1
            "isActive" in fields -> "isActive" to false
            name in setOf("GroupDao", "CategoryDao", "BrandDao", "SubCategoryDao") -> null // never dropped locally
            else -> fields["active"]?.let { "active" to if (it.type.classifier == Boolean::class) false else 0L }
        }
        val canDelete get() = deletion != null

        fun sample(): Any = sampleOf(row, emptyMap())
        fun delete(value: Any) = copy(value, deletion!!)

        /** Changes the last free-text field: keys and references come first in every entity. */
        fun edit(value: Any): Any {
            val field = fields.values.last { it.type.classifier == String::class && it.name != "syncStatus" }
            return copy(value, field.name!! to "edited")
        }

        suspend fun insert(value: Any) {
            val insert = daoClass.declaredMemberFunctions.first {
                (it.name.startsWith("insert") || it.name == "upsert") && it.valueParameters.singleOrNull()?.type?.classifier == row
            }
            insert.callSuspend(dao, value)
        }

        suspend fun markPushed(value: Any) = markPushed.callSuspend(dao, value)

        suspend fun unsynced(): List<*> = daoClass.declaredMemberFunctions.single {
            it.valueParameters.isEmpty() && it.name.startsWith("getUnsynced") || it.name.startsWith("unSynced") || it.name == "unsynced"
        }.callSuspend(dao) as List<*>

        suspend fun count(): Int {
            val find = daoClass.declaredMemberFunctions.first {
                it.isSuspend && it.returnType.classifier == row && it.returnType.isMarkedNullable &&
                    it.name.lowercase().run { endsWith("byid") || endsWith("byuid") }
            }
            return if (find.callSuspend(dao, KEY) == null) 0 else 1
        }

        private fun copy(value: Any, change: Pair<String, Any>): Any {
            val copy = row.declaredMemberFunctions.single { it.name == "copy" }
            val receiver = copy.parameters.first { it.kind == KParameter.Kind.INSTANCE }
            return copy.callBy(mapOf(receiver to value, copy.valueParameters.single { it.name == change.first } to change.second))!!
        }
    }

    private inline fun <reified T : Any> sample(vararg values: Pair<String, Any?>): T = sampleOf(T::class, values.toMap()) as T

    /** An active, unsynced row: every text field filled in, everything else at its default or zero. */
    private fun sampleOf(row: KClass<*>, values: Map<String, Any?>): Any {
        val constructor = row.primaryConstructor!!
        val arguments = constructor.parameters.associateWith { parameter ->
            val type = parameter.type.classifier
            when (parameter.name) {
                in values -> values[parameter.name]
                "syncStatus" -> "PENDING"
                "synced" -> if (type == Boolean::class) false else number(type, 0)
                "active", "isActive" -> if (type == Boolean::class) true else number(type, 1)
                else -> when (type) {
                    String::class -> KEY
                    Boolean::class -> false
                    Instant::class -> Instant.fromEpochSeconds(1)
                    Int::class, Long::class, Double::class -> number(type, 0)
                    else -> if (parameter.type.isMarkedNullable) null else if (parameter.isOptional) SKIP else error("No sample for $row.${parameter.name}")
                }
            }
        }.filterValues { it != SKIP }
        return constructor.callBy(arguments)
    }

    private fun number(type: Any?, value: Int): Any = when (type) {
        Int::class -> value
        Long::class -> value.toLong()
        else -> value.toDouble()
    }

    private companion object {
        const val KEY = "K"
        val SKIP = Any()
    }
}
