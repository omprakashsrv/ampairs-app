package com.ampairs.sync

import com.ampairs.common.DeviceService
import com.ampairs.common.model.PageResponse
import com.ampairs.common.model.Response
import com.ampairs.customer.data.api.CustomerGroupApi
import com.ampairs.customer.data.api.CustomerTypeApi
import com.ampairs.customer.data.db.toEntity
import com.ampairs.customer.domain.CustomerGroup
import com.ampairs.customer.domain.CustomerType
import com.ampairs.customer.sync.CustomerGroupSyncDelegate
import com.ampairs.customer.sync.CustomerTypeSyncDelegate
import com.ampairs.database.AmpairsWorkspaceDatabase
import com.ampairs.ecom.api.model.AddressRequest
import com.ampairs.ecom.api.model.AddressResponse
import com.ampairs.ecom.data.api.EcomApi
import com.ampairs.ecom.data.db.entity.CustomerAddressEntity
import com.ampairs.ecom.data.repository.AddressRepository
import com.ampairs.ecom.data.repository.toEntity
import com.ampairs.ecom.sync.EcomAddressSyncDelegate
import com.ampairs.inventory.data.api.InventoryItemApi
import com.ampairs.inventory.data.api.InventoryTransactionApi
import com.ampairs.inventory.data.db.toEntity
import com.ampairs.inventory.domain.InventoryItem
import com.ampairs.inventory.domain.InventoryMovement
import com.ampairs.inventory.sync.InventoryItemSyncDelegate
import com.ampairs.inventory.sync.InventoryTransactionSyncDelegate
import com.ampairs.notification.data.api.NotificationApi
import com.ampairs.notification.data.db.entity.toEntity
import com.ampairs.notification.domain.model.AppNotification
import com.ampairs.notification.sync.NotificationSyncDelegate
import com.ampairs.payment.data.api.AdjustmentVoucherApiModel
import com.ampairs.payment.data.api.LedgerEntryApiModel
import com.ampairs.payment.data.api.PartyBalanceApiModel
import com.ampairs.payment.data.api.PaymentAllocationApiModel
import com.ampairs.payment.data.api.PaymentApi
import com.ampairs.payment.data.api.toEntity
import com.ampairs.payment.data.repository.PaymentLedgerPoster
import com.ampairs.payment.domain.InvoiceLedgerPoster
import com.ampairs.payment.domain.PurchaseLedgerPoster
import com.ampairs.payment.sync.AdjustmentSyncDelegate
import com.ampairs.payment.sync.LedgerEntrySyncDelegate
import com.ampairs.payment.sync.PartyBalanceSyncDelegate
import com.ampairs.payment.sync.PaymentAllocationSyncDelegate
import com.ampairs.pricing.data.api.PriceListItemPush
import com.ampairs.pricing.data.api.PriceListItemResponse
import com.ampairs.pricing.data.api.PricingApi
import com.ampairs.pricing.data.api.toDomain
import com.ampairs.pricing.data.db.entity.toEntity
import com.ampairs.pricing.domain.model.GeoZone
import com.ampairs.pricing.domain.model.MoneyDto
import com.ampairs.pricing.domain.model.Offer
import com.ampairs.pricing.domain.model.PriceList
import com.ampairs.pricing.sync.GeoZoneSyncDelegate
import com.ampairs.pricing.sync.OfferSyncDelegate
import com.ampairs.pricing.sync.PriceListItemSyncDelegate
import com.ampairs.pricing.sync.PriceListSyncDelegate
import com.ampairs.file.api.FileRepository
import com.ampairs.printing.data.api.TemplateApi
import com.ampairs.printing.data.api.TemplateDto
import com.ampairs.printing.data.api.toEntity
import com.ampairs.printing.sync.TemplateSyncDelegate
import com.ampairs.product.api.model.ProductApiModel
import com.ampairs.product.api.model.ProductGroupApiModel
import com.ampairs.product.api.model.ProductStandardCostApiModel
import com.ampairs.product.api.model.toEntity
import com.ampairs.product.data.api.ProductApi
import com.ampairs.product.data.api.ProductCatalogApi
import com.ampairs.product.data.api.ProductStandardCostApi
import com.ampairs.product.data.repository.ProductCatalogSyncRepository
import com.ampairs.product.domain.asBrandDatabaseEntity
import com.ampairs.product.domain.asCategoryDatabaseEntity
import com.ampairs.product.domain.asDatabaseModel
import com.ampairs.product.domain.asGroupDatabaseEntity
import com.ampairs.product.domain.asSubCategoryDatabaseEntity
import com.ampairs.product.sync.ProductCatalogSyncDelegate
import com.ampairs.product.sync.ProductStandardCostSyncDelegate
import com.ampairs.product.sync.ProductSyncDelegate
import com.ampairs.purchase.api.PurchaseApi
import com.ampairs.purchase.api.model.PurchaseApiModel
import com.ampairs.purchase.api.model.asDatabaseModel
import com.ampairs.purchase.sync.PurchaseSyncDelegate
import com.ampairs.sequence.data.api.SequenceApi
import com.ampairs.sequence.data.db.entity.toEntity
import com.ampairs.sequence.domain.model.SequenceDefinition
import com.ampairs.sequence.sync.SequenceSyncDelegate
import com.ampairs.store.data.api.StoreSettingApi
import com.ampairs.store.data.db.entity.toEntity
import com.ampairs.store.domain.model.StoreSetting
import com.ampairs.store.sync.StoreSyncDelegate
import com.ampairs.supplier.data.api.SupplierApi
import com.ampairs.supplier.data.db.toEntity
import com.ampairs.supplier.domain.Supplier
import com.ampairs.supplier.sync.SupplierSyncDelegate
import com.ampairs.sync.Feature.BATCHED_PUSH
import com.ampairs.sync.Feature.CHECKPOINT
import com.ampairs.sync.Feature.LOCAL_DELETE
import com.ampairs.sync.Feature.SERVER_DELETE
import com.ampairs.tax.data.api.TaxConfigurationApi
import com.ampairs.tax.data.db.entity.toEntity
import com.ampairs.tax.domain.model.TaxCode
import com.ampairs.tax.domain.model.TaxCodeType
import com.ampairs.tax.domain.model.TaxRule
import com.ampairs.tax.domain.model.WorkspaceTaxComponent
import com.ampairs.tax.sync.TaxSyncDelegate
import com.ampairs.unit.data.api.UnitApi
import com.ampairs.unit.data.db.entity.toEntity
import com.ampairs.unit.data.repository.UnitRepository
import com.ampairs.unit.domain.model.Unit as MeasureUnit
import com.ampairs.unit.sync.UnitSyncDelegate
import java.lang.reflect.Proxy
import kotlin.time.Instant

/** A row as the tests see it, whatever its real type. [note] is any field the user can edit. */
data class TestRow(
    val id: String,
    val note: String = "",
    val active: Boolean = true,
    val updatedAt: String = "2026-01-01T00:00:00Z",
)

data class LocalRow(val note: String?, val synced: Boolean)

data class PushedRow(val id: String, val active: Boolean)

/** Records what is pushed and serves [pages]; [R] is the wire type of one resource. */
class FakeServer<R> {
    val pushed = mutableListOf<PushedRow>()
    var pages: List<List<R>> = emptyList()
    var failOnPush = emptySet<Int>()
    var duringPush: suspend () -> kotlin.Unit = {}
    private var pushCalls = 0

    suspend fun <T> receive(rows: List<T>, describe: (T) -> PushedRow): List<T> {
        duringPush()
        if (++pushCalls in failOnPush) error("server unavailable")
        pushed += rows.map(describe)
        return rows
    }

    fun page(page: Int): PageResponse<R> = pageOf(pages, page)
}

fun <R> pageOf(pages: List<List<R>>, page: Int): PageResponse<R> = PageResponse(
    content = pages.getOrElse(page) { emptyList() }, pageNumber = page, pageSize = 100,
    totalPages = pages.size, totalElements = pages.sumOf { it.size }.toLong(),
    hasNext = page < pages.lastIndex, hasPrevious = page > 0, first = page == 0, last = page >= pages.lastIndex,
)

/** Implements [T] by failing on every call; override what the test needs. */
inline fun <reified T : Any> unused(): T =
    Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
        error("unexpected call to ${T::class.simpleName}.${method.name}")
    } as T

/** One sync delegate wired to the real workspace schema and a [FakeServer]. */
class SyncSubject<R>(
    val entity: SyncEntity,
    private val server: FakeServer<R>,
    val delegate: SyncDelegate,
    private val toWire: (TestRow) -> R,
    private val save: suspend (row: R, synced: Boolean) -> kotlin.Unit,
    val load: suspend (id: String) -> LocalRow?,
) {
    val pushed get() = server.pushed

    suspend fun saveLocal(row: TestRow, synced: Boolean = false) = save(toWire(row), synced)
    fun serve(vararg pages: List<TestRow>) { server.pages = pages.map { page -> page.map(toWire) } }
    fun failOnPush(vararg calls: Int) { server.failOnPush = calls.toSet() }
    fun duringPush(action: suspend () -> kotlin.Unit) { server.duringPush = action }
}

/** What a resource supports; a rule about something it lacks is not run for it. */
enum class Feature { BATCHED_PUSH, LOCAL_DELETE, SERVER_DELETE, CHECKPOINT }

class SubjectFactory(
    val name: String,
    val without: Set<Feature>,
    val create: (AmpairsWorkspaceDatabase) -> SyncSubject<*>,
)

private fun subject(name: String, vararg without: Feature, create: (AmpairsWorkspaceDatabase) -> SyncSubject<*>) =
    SubjectFactory(name, without.toSet(), create)

/** Every delegate that pushes rows and has no test class of its own. */
val syncSubjects: List<SubjectFactory> = listOf(
    subject("customer group", CHECKPOINT) { db ->
        val server = FakeServer<CustomerGroup>()
        val dao = db.customerGroupDao()
        val api = object : CustomerGroupApi by unused() {
            override suspend fun getCustomerGroups(page: Int, size: Int, lastSyncTime: String?, sortBy: String, sortDirection: String) =
                Response(server.page(page))
            override suspend fun bulkUpsertGroups(groups: List<CustomerGroup>) =
                runCatching { server.receive(groups) { PushedRow(it.uid, it.active) } }
        }
        SyncSubject(
            SyncEntity.CUSTOMER_GROUP, server, CustomerGroupSyncDelegate(api, dao),
            toWire = { CustomerGroup(uid = it.id, name = it.id, description = it.note, active = it.active, updatedAt = it.updatedAt) },
            save = { row, synced -> dao.insertCustomerGroup(row.toEntity().copy(synced = synced)) },
            load = { id -> dao.getCustomerGroupById(id)?.let { LocalRow(it.description, it.synced) } },
        )
    },
    subject("customer type", CHECKPOINT) { db ->
        val server = FakeServer<CustomerType>()
        val dao = db.customerTypeDao()
        val api = object : CustomerTypeApi by unused() {
            override suspend fun getCustomerTypes(page: Int, size: Int, lastSyncTime: String?, sortBy: String, sortDirection: String) =
                Response(server.page(page))
            override suspend fun bulkUpsertTypes(types: List<CustomerType>) =
                runCatching { server.receive(types) { PushedRow(it.uid, it.active) } }
        }
        SyncSubject(
            SyncEntity.CUSTOMER_TYPE, server, CustomerTypeSyncDelegate(api, dao),
            toWire = { CustomerType(uid = it.id, name = it.id, description = it.note, active = it.active, updatedAt = it.updatedAt) },
            save = { row, synced -> dao.insertCustomerType(row.toEntity().copy(synced = synced)) },
            load = { id -> dao.getCustomerTypeById(id)?.let { LocalRow(it.description, it.synced) } },
        )
    },
    subject("supplier") { db ->
        val server = FakeServer<Supplier>()
        val dao = db.supplierDao()
        val api = object : SupplierApi {
            override suspend fun getSuppliers(lastSync: String, page: Int, size: Int, sortBy: String, sortDir: String) = server.page(page)
            override suspend fun bulkUpdateSuppliers(suppliers: List<Supplier>) =
                server.receive(suppliers) { PushedRow(it.uid, it.active) }
        }
        SyncSubject(
            SyncEntity.SUPPLIER, server, SupplierSyncDelegate(api, dao, db.syncStateDao()),
            toWire = {
                Supplier(
                    uid = it.id, name = "Supplier ${it.id}", address = it.note, active = it.active,
                    status = if (it.active) "ACTIVE" else "DELETED", updatedAt = it.updatedAt,
                )
            },
            save = { row, synced -> dao.insertSupplier(row.toEntity().copy(synced = synced)) },
            load = { id -> dao.getSupplierById(id)?.let { LocalRow(it.address, it.synced == true) } },
        )
    },
    subject("unit") { db ->
        val server = FakeServer<MeasureUnit>()
        val dao = db.unitDao()
        val api = object : UnitApi by unused() {
            override suspend fun getUnitsSync(lastSync: String, page: Int, size: Int, sortBy: String, sortDir: String) = server.page(page)
            override suspend fun bulkUpdateUnits(units: List<MeasureUnit>) = server.receive(units) { PushedRow(it.uid, it.active) }
        }
        SyncSubject(
            SyncEntity.UNIT, server, UnitSyncDelegate(api, dao, db.syncStateDao()),
            toWire = { MeasureUnit(uid = it.id, name = it.id, description = it.note, active = it.active, updatedAt = it.updatedAt) },
            save = { row, synced -> dao.insertUnit(row.toEntity().copy(synced = synced)) },
            load = { id -> dao.getUnitById(id)?.let { LocalRow(it.description, it.synced) } },
        )
    },
    subject("tax code") { db ->
        val server = FakeServer<TaxCode>()
        val dao = db.taxCodeDao()
        fun taxCode(row: TestRow) = TaxCode(
            id = row.id, masterTaxCodeId = row.id, code = row.id, codeType = TaxCodeType.HSN_CODE, description = "", shortDescription = "",
            notes = row.note, isActive = row.active, addedAt = Instant.parse(row.updatedAt), updatedAt = Instant.parse(row.updatedAt),
        )
        val api = object : TaxConfigurationApi by unused() {
            override suspend fun getTaxCodes(modifiedAfter: Instant?, page: Int, size: Int) = Result.success(server.page(page))
            override suspend fun getTaxRules(modifiedAfter: Instant?, page: Int, size: Int) = Result.success(pageOf<TaxRule>(emptyList(), page))
            override suspend fun getWorkspaceComponents(modifiedAfter: Instant?, page: Int, size: Int) =
                Result.success(pageOf<WorkspaceTaxComponent>(emptyList(), page))
            override suspend fun updateTaxCodeConfig(taxCodeId: String, isFavorite: Boolean?, notes: String?, customName: String?) =
                runCatching { server.receive(listOf(taxCode(TestRow(taxCodeId)))) { PushedRow(it.id, active = true) }.single() }
            override suspend fun unsubscribeFromTaxCode(workspaceTaxCodeId: String) =
                runCatching { server.receive(listOf(workspaceTaxCodeId)) { PushedRow(it, active = false) } }.map { }
        }
        SyncSubject(
            SyncEntity.TAX, server,
            TaxSyncDelegate(api, dao, db.taxRuleDao(), db.taxComponentDao(), db.syncStateDao()),
            toWire = ::taxCode,
            save = { row, synced -> dao.insert(row.toEntity().copy(syncStatus = if (synced) "SYNCED" else "PENDING")) },
            load = { id -> dao.getById(id)?.let { LocalRow(it.notes, it.syncStatus == "SYNCED") } },
        )
    },
    subject("product") { db ->
        val server = FakeServer<ProductApiModel>()
        val dao = db.productDao()
        val units = UnitRepository(db.unitDao(), db.unitConversionDao(), db.syncStateDao())
        SyncSubject(
            SyncEntity.PRODUCT, server,
            ProductSyncDelegate(FakeProductApi(server), dao, db.syncStateDao(), units),
            toWire = ::productApiModel,
            save = { row, synced ->
                val deleted = if (row.status == "DELETED") 1 else 0
                dao.insert(listOf(row).asDatabaseModel().single().copy(synced = if (synced) 1 else 0, soft_deleted = deleted))
            },
            load = { id -> dao.productById(id)?.let { LocalRow(it.name, it.synced == 1) } },
        )
    },
    subject("product standard cost") { db ->
        val server = FakeServer<ProductStandardCostApiModel>()
        val dao = db.productStandardCostDao()
        val api = object : ProductStandardCostApi {
            override suspend fun pull(lastSync: String?, page: Int, size: Int) = Result.success(server.page(page))
            override suspend fun push(models: List<ProductStandardCostApiModel>) =
                runCatching { server.receive(models) { PushedRow(it.uid, it.active) } }
        }
        SyncSubject(
            SyncEntity.PRODUCT_STANDARD_COST, server, ProductStandardCostSyncDelegate(api, dao, db.syncStateDao()),
            toWire = {
                ProductStandardCostApiModel(
                    uid = it.id, productId = it.id, variantSku = it.note, costPrice = 1.0, active = it.active, updatedAt = it.updatedAt,
                )
            },
            save = { row, synced -> dao.insert(row.toEntity().copy(synced = synced)) },
            load = { id -> dao.getById(id)?.let { LocalRow(it.variantSku, it.synced) } },
        )
    },
    catalogSubject("product group", save = { db, row -> db.groupDao().insert(row.asGroupDatabaseEntity().single().copy(synced = 0)) },
        saveSynced = { db, row -> db.groupDao().insertAll(row.asGroupDatabaseEntity()) },
        load = { db, id -> db.groupDao().groupById(id)?.let { LocalRow(it.name, it.synced == 1) } }),
    catalogSubject("product category", save = { db, row -> db.categoryDao().insert(row.asCategoryDatabaseEntity().single().copy(synced = 0)) },
        saveSynced = { db, row -> db.categoryDao().insertAll(row.asCategoryDatabaseEntity()) },
        load = { db, id -> db.categoryDao().categoryById(id)?.let { LocalRow(it.name, it.synced == 1) } }),
    catalogSubject("product brand", save = { db, row -> db.brandDao().insert(row.asBrandDatabaseEntity().single().copy(synced = 0)) },
        saveSynced = { db, row -> db.brandDao().insertAll(row.asBrandDatabaseEntity()) },
        load = { db, id -> db.brandDao().brandById(id)?.let { LocalRow(it.name, it.synced == 1) } }),
    catalogSubject("product sub-category", save = { db, row -> db.subCategoryDao().insert(row.asSubCategoryDatabaseEntity().single().copy(synced = 0)) },
        saveSynced = { db, row -> db.subCategoryDao().insertAll(row.asSubCategoryDatabaseEntity()) },
        load = { db, id -> db.subCategoryDao().subCategoryById(id)?.let { LocalRow(it.name, it.synced == 1) } }),
    subject("inventory item") { db ->
        val server = FakeServer<InventoryItem>()
        val dao = db.inventoryItemDao()
        val api = object : InventoryItemApi {
            override suspend fun getItems(page: Int, size: Int, lastSyncTime: String?, sortBy: String, sortDirection: String) =
                Response(server.page(page))
            override suspend fun bulkUpsertItems(items: List<InventoryItem>) =
                runCatching { server.receive(items) { PushedRow(it.uid, it.active) } }
        }
        SyncSubject(
            SyncEntity.INVENTORY, server, InventoryItemSyncDelegate(api, dao, db.syncStateDao()),
            toWire = { InventoryItem(uid = it.id, name = it.note, active = it.active, updatedAt = it.updatedAt) },
            save = { row, synced -> dao.insertItem(row.toEntity().copy(synced = synced)) },
            load = { id -> dao.getItemById(id)?.let { LocalRow(it.name, it.synced) } },
        )
    },
    // Stock movements are append-only: nothing deletes one.
    subject("stock movement", LOCAL_DELETE, SERVER_DELETE) { db ->
        val server = FakeServer<InventoryMovement>()
        val dao = db.inventoryTransactionDao()
        val api = object : InventoryTransactionApi {
            override suspend fun getMovements(page: Int, size: Int, lastSyncTime: String?, sortBy: String, sortDirection: String) =
                Response(server.page(page))
            override suspend fun bulkUpsertMovements(movements: List<InventoryMovement>) =
                runCatching { server.receive(movements) { PushedRow(it.uid, active = true) } }
        }
        SyncSubject(
            SyncEntity.INVENTORY_TRANSACTION, server, InventoryTransactionSyncDelegate(api, dao, db.syncStateDao()),
            toWire = { InventoryMovement(uid = it.id, notes = it.note, updatedAt = it.updatedAt) },
            save = { row, synced -> dao.insertMovement(row.toEntity().copy(synced = synced)) },
            load = { id -> dao.getMovementById(id)?.let { LocalRow(it.notes, it.synced) } },
        )
    },
    subject("purchase") { db ->
        val server = FakeServer<PurchaseApiModel>()
        val dao = db.purchaseDao()
        val api = object : PurchaseApi {
            override suspend fun bulkUpdatePurchases(purchases: List<PurchaseApiModel>) =
                server.receive(purchases) { PushedRow(it.id, it.active) }
            override suspend fun getPurchases(lastSync: String, page: Int, size: Int, sortBy: String, sortDir: String) = server.page(page)
        }
        SyncSubject(
            SyncEntity.PURCHASE, server, PurchaseSyncDelegate(api, dao, db.syncStateDao()),
            toWire = { PurchaseApiModel(id = it.id, supplierName = it.note, active = it.active, updatedAt = it.updatedAt) },
            save = { row, synced ->
                dao.insertPurchase(
                    listOf(row).asDatabaseModel().single().copy(synced = if (synced) 1 else 0, active = if (row.active) 1 else 0)
                )
            },
            load = { id -> dao.selectById(id)?.let { LocalRow(it.supplier_name, it.synced == 1L) } },
        )
    },
    subject("ledger entry") { db ->
        val server = FakeServer<LedgerEntryApiModel>()
        val dao = db.ledgerEntryDao()
        val poster = PaymentLedgerPoster(dao, db.partyBalanceDao(), db.syncStateDao())
        val api = object : PaymentApi by unused() {
            override suspend fun getLedgerEntriesSync(lastSync: String, page: Int, size: Int) = server.page(page)
            override suspend fun pushLedgerEntries(entries: List<LedgerEntryApiModel>) =
                server.receive(entries) { PushedRow(it.uid, it.active) }
        }
        SyncSubject(
            SyncEntity.LEDGER_ENTRY, server,
            LedgerEntrySyncDelegate(
                api, dao, db.partyBalanceDao(), poster, InvoiceLedgerPoster(db.invoiceDao(), dao, poster),
                PurchaseLedgerPoster(db.purchaseDao(), dao, poster), db.syncStateDao(),
            ),
            toWire = { LedgerEntryApiModel(uid = it.id, partyUid = "PARTY", narration = it.note, active = it.active, updatedAt = it.updatedAt) },
            save = { row, synced -> dao.insert(row.toEntity(synced)) },
            load = { id -> dao.getByUid(id)?.let { LocalRow(it.narration, it.synced == 1L) } },
        )
    },
    // Only the opening is edited locally; nothing deletes a balance.
    subject("party balance", LOCAL_DELETE) { db ->
        val server = FakeServer<PartyBalanceApiModel>()
        val dao = db.partyBalanceDao()
        val api = object : PaymentApi by unused() {
            override suspend fun getPartyBalancesSync(lastSync: String, page: Int, size: Int) = server.page(page)
            override suspend fun pushPartyBalances(balances: List<PartyBalanceApiModel>) =
                server.receive(balances) { PushedRow(it.uid, it.active) }
        }
        SyncSubject(
            SyncEntity.PARTY_BALANCE, server,
            PartyBalanceSyncDelegate(api, dao, PaymentLedgerPoster(db.ledgerEntryDao(), dao, db.syncStateDao()), db.syncStateDao()),
            toWire = {
                PartyBalanceApiModel(uid = it.id, partyUid = "PARTY_${it.id}", openingAsOf = it.note, active = it.active, updatedAt = it.updatedAt)
            },
            save = { row, synced -> dao.insert(row.toEntity(synced)) },
            load = { id -> dao.getByUid(id)?.let { LocalRow(it.opening_as_of, it.synced == 1L) } },
        )
    },
    subject("payment allocation") { db ->
        val server = FakeServer<PaymentAllocationApiModel>()
        val dao = db.paymentAllocationDao()
        val api = object : PaymentApi by unused() {
            override suspend fun getAllocationsSync(lastSync: String, page: Int, size: Int) = server.page(page)
            override suspend fun pushAllocations(allocations: List<PaymentAllocationApiModel>) =
                server.receive(allocations) { PushedRow(it.uid, it.active) }
        }
        SyncSubject(
            SyncEntity.PAYMENT_ALLOCATION, server, PaymentAllocationSyncDelegate(api, dao, db.syncStateDao()),
            toWire = { PaymentAllocationApiModel(uid = it.id, targetUid = it.note, active = it.active, updatedAt = it.updatedAt) },
            save = { row, synced -> dao.insert(row.toEntity(synced)) },
            load = { id -> dao.getByUid(id)?.let { LocalRow(it.target_uid, it.synced == 1L) } },
        )
    },
    subject("adjustment voucher") { db ->
        val server = FakeServer<AdjustmentVoucherApiModel>()
        val dao = db.adjustmentVoucherDao()
        val api = object : PaymentApi by unused() {
            override suspend fun getAdjustmentsSync(lastSync: String, page: Int, size: Int) = server.page(page)
            override suspend fun pushAdjustments(adjustments: List<AdjustmentVoucherApiModel>) =
                server.receive(adjustments) { PushedRow(it.uid, it.active) }
        }
        SyncSubject(
            SyncEntity.ADJUSTMENT, server, AdjustmentSyncDelegate(api, dao, db.syncStateDao()),
            toWire = { AdjustmentVoucherApiModel(uid = it.id, narration = it.note, active = it.active, updatedAt = it.updatedAt) },
            save = { row, synced -> dao.insert(row.toEntity(synced)) },
            load = { id -> dao.getByUid(id)?.let { LocalRow(it.narration, it.synced == 1L) } },
        )
    },
    subject("price list") { db ->
        val server = FakeServer<PriceList>()
        val dao = db.priceListDao()
        val api = object : PricingApi by unused() {
            override suspend fun getPriceListsSync(lastSync: String, page: Int, size: Int, sortBy: String, sortDir: String) = server.page(page)
            override suspend fun bulkUpdatePriceLists(priceLists: List<PriceList>) =
                server.receive(priceLists) { PushedRow(it.uid, it.active) }
        }
        SyncSubject(
            SyncEntity.PRICE_LIST, server, PriceListSyncDelegate(api, dao, db.syncStateDao()),
            toWire = { PriceList(uid = it.id, name = it.note, active = it.active, updatedAt = it.updatedAt) },
            save = { row, synced -> dao.insertPriceList(row.toEntity().copy(synced = synced)) },
            load = { id -> dao.getPriceListById(id)?.let { LocalRow(it.name, it.synced) } },
        )
    },
    subject("price list item") { db ->
        val server = FakeServer<PriceListItemResponse>()
        val dao = db.priceListItemDao()
        val api = object : PricingApi by unused() {
            override suspend fun getPriceListItemsSync(lastSync: String, page: Int, size: Int, sortBy: String, sortDir: String) = server.page(page)
            override suspend fun bulkUpdatePriceListItems(items: List<PriceListItemPush>): List<PriceListItemResponse> {
                server.receive(items) { PushedRow(it.uid, it.active) }
                return emptyList()
            }
        }
        SyncSubject(
            SyncEntity.PRICE_LIST_ITEM, server, PriceListItemSyncDelegate(api, dao, db.syncStateDao()),
            toWire = {
                PriceListItemResponse(
                    uid = it.id, priceListId = "LIST", productId = it.id, variantSku = it.note, unitPrice = MoneyDto(100, "INR"),
                    active = it.active, updatedAt = it.updatedAt,
                )
            },
            save = { row, synced -> dao.insertItem(row.toDomain().toEntity().copy(synced = synced)) },
            load = { id -> dao.getItemById(id)?.let { LocalRow(it.variantSku, it.synced) } },
        )
    },
    subject("geo zone") { db ->
        val server = FakeServer<GeoZone>()
        val dao = db.geoZoneDao()
        val api = object : PricingApi by unused() {
            override suspend fun getGeoZonesSync(lastSync: String, page: Int, size: Int, sortBy: String, sortDir: String) = server.page(page)
            override suspend fun bulkUpdateGeoZones(geoZones: List<GeoZone>) = server.receive(geoZones) { PushedRow(it.uid, it.active) }
        }
        SyncSubject(
            SyncEntity.GEO_ZONE, server, GeoZoneSyncDelegate(api, dao, db.syncStateDao()),
            toWire = { GeoZone(uid = it.id, name = it.note, active = it.active, updatedAt = it.updatedAt) },
            save = { row, synced -> dao.insertGeoZone(row.toEntity().copy(synced = synced)) },
            load = { id -> dao.getGeoZoneById(id)?.let { LocalRow(it.name, it.synced) } },
        )
    },
    subject("offer") { db ->
        val server = FakeServer<Offer>()
        val dao = db.offerDao()
        val api = object : PricingApi by unused() {
            override suspend fun getOffersSync(lastSync: String, page: Int, size: Int, sortBy: String, sortDir: String) = server.page(page)
            override suspend fun bulkUpdateOffers(offers: List<Offer>) = server.receive(offers) { PushedRow(it.uid, it.active) }
        }
        SyncSubject(
            SyncEntity.OFFER, server, OfferSyncDelegate(api, dao, db.syncStateDao()),
            toWire = { Offer(uid = it.id, name = it.note, active = it.active, updatedAt = it.updatedAt) },
            save = { row, synced -> dao.insertOffer(row.toEntity().copy(synced = synced)) },
            load = { id -> dao.getOfferById(id)?.let { LocalRow(it.name, it.synced) } },
        )
    },
    subject("number sequence") { db ->
        val server = FakeServer<SequenceDefinition>()
        val dao = db.sequenceDefinitionDao()
        val api = object : SequenceApi by unused() {
            override suspend fun getDefinitionsSync(lastSync: String, page: Int, size: Int, sortBy: String, sortDir: String) = server.page(page)
            override suspend fun bulkUpdateDefinitions(definitions: List<SequenceDefinition>) =
                server.receive(definitions) { PushedRow(it.uid, it.active) }
        }
        SyncSubject(
            SyncEntity.SEQUENCE, server,
            SequenceSyncDelegate(api, dao, db.sequenceAllocationDao(), db.syncStateDao(), NoDevice),
            toWire = { SequenceDefinition(uid = it.id, entityType = it.id, prefix = it.note, active = it.active, updatedAt = it.updatedAt) },
            save = { row, synced -> dao.insertDefinition(row.toEntity().copy(synced = synced)) },
            load = { id -> dao.getByUid(id)?.let { LocalRow(it.prefix, it.synced) } },
        )
    },
    subject("store setting", CHECKPOINT) { db ->
        val server = FakeServer<StoreSetting>()
        val dao = db.storeSettingDao()
        val api = object : StoreSettingApi by unused() {
            override suspend fun pull(page: Int, size: Int, lastSync: String?) = Response(server.page(page))
            // Reports failure in the response rather than by throwing.
            override suspend fun push(settings: List<StoreSetting>): Response<List<StoreSetting>> =
                runCatching { server.receive(settings) { PushedRow(it.uid, it.active) } }.fold({ Response(it) }, { Response() })
        }
        SyncSubject(
            SyncEntity.STORE, server, StoreSyncDelegate(api, dao),
            toWire = { StoreSetting(uid = it.id, module = "m", key = it.id, value = it.note, active = it.active, updatedAt = it.updatedAt) },
            save = { row, synced -> dao.insert(row.toEntity().copy(synced = synced)) },
            load = { id -> dao.getById(id)?.let { LocalRow(it.value, it.synced) } },
        )
    },
    subject("print template", BATCHED_PUSH, CHECKPOINT) { db ->
        val server = FakeServer<TemplateDto>()
        val dao = db.printTemplateDao()
        val api = object : TemplateApi {
            override suspend fun getTemplatesSync(lastSync: String, page: Int, size: Int, sortBy: String, sortDir: String) = server.page(page)
            override suspend fun pushTemplates(templates: List<TemplateDto>) = server.receive(templates) { PushedRow(it.id, it.active) }
        }
        SyncSubject(
            SyncEntity.PRINT_TEMPLATE, server, TemplateSyncDelegate(api, dao, unused<FileRepository>()),
            toWire = {
                TemplateDto(
                    id = it.id, documentType = "INVOICE", printerClass = "A4", name = it.note, templateJson = "{}",
                    active = it.active, updatedAt = it.updatedAt,
                )
            },
            save = { row, synced -> dao.upsert(row.toEntity(synced)) },
            load = { id -> dao.getById(id)?.let { LocalRow(it.name, it.synced) } },
        )
    },
    subject("notification") { db ->
        val server = FakeServer<AppNotification>()
        val dao = db.notificationDao()
        val api = object : NotificationApi {
            override suspend fun getFeedSync(lastSync: String, page: Int, size: Int, sortBy: String, sortDir: String) = server.page(page)
            override suspend fun pushFeedSync(notifications: List<AppNotification>) =
                server.receive(notifications) { PushedRow(it.uid, it.active) }
        }
        SyncSubject(
            SyncEntity.NOTIFICATION, server, NotificationSyncDelegate(api, dao, db.syncStateDao()),
            toWire = { AppNotification(uid = it.id, body = it.note, active = it.active, updatedAt = it.updatedAt) },
            save = { row, synced -> dao.upsert(row.toEntity().copy(synced = synced)) },
            load = { id -> dao.getByUid(id)?.let { LocalRow(it.body, it.synced) } },
        )
    },
    // Pushed one by one; the server drops a deleted address from its list instead of flagging it.
    subject("storefront address", CHECKPOINT) { db ->
        val server = FakeServer<TestRow>()
        val dao = db.addressDao()
        val api = object : EcomApi by unused() {
            override suspend fun getAddresses() = Result.success(
                server.pages.flatten().filter { it.active }.map { AddressResponse(uid = it.id, addressLine1 = it.note) }
            )
            override suspend fun updateAddress(addressId: String, request: AddressRequest) = runCatching {
                server.receive(listOf(addressId)) { PushedRow(it, active = true) }
                AddressResponse(uid = addressId)
            }
            override suspend fun createAddress(request: AddressRequest) = Result.failure<AddressResponse>(Exception("server unavailable"))
            override suspend fun deleteAddress(addressId: String) =
                runCatching { server.receive(listOf(addressId)) { PushedRow(it, active = false) } }.map { }
        }
        SyncSubject(
            SyncEntity.ECOM_ADDRESS, server, EcomAddressSyncDelegate(AddressRepository(api, dao)),
            toWire = { it },
            save = { row, synced ->
                dao.upsert(
                    CustomerAddressEntity(
                        uid = row.id, address_line1 = row.note, city = "", state = "", pin_code = "",
                        active = if (row.active) 1 else 0, synced = if (synced) 1 else 0,
                    )
                )
            },
            load = { id -> dao.byId(id)?.let { LocalRow(it.address_line1, it.synced == 1) } },
        )
    },
)

/** Groups, categories, brands and sub-categories share one delegate and one wire type. */
private fun catalogSubject(
    name: String,
    save: suspend (AmpairsWorkspaceDatabase, List<ProductGroupApiModel>) -> kotlin.Unit,
    saveSynced: suspend (AmpairsWorkspaceDatabase, List<ProductGroupApiModel>) -> kotlin.Unit,
    load: suspend (AmpairsWorkspaceDatabase, String) -> LocalRow?,
) = subject(name, BATCHED_PUSH, LOCAL_DELETE, SERVER_DELETE, CHECKPOINT) { db ->
    val server = FakeServer<ProductGroupApiModel>()
    fun pull(kind: String, page: Int) = Result.success(if (kind == name) server.page(page) else pageOf(emptyList(), page))
    suspend fun push(models: List<ProductGroupApiModel>) = runCatching { server.receive(models) { PushedRow(it.id!!, it.active) } }
    val api = object : ProductCatalogApi {
        override suspend fun getGroupsSync(lastSync: String?, page: Int, size: Int) = pull("product group", page)
        override suspend fun getCategoriesSync(lastSync: String?, page: Int, size: Int) = pull("product category", page)
        override suspend fun getBrandsSync(lastSync: String?, page: Int, size: Int) = pull("product brand", page)
        override suspend fun getSubCategoriesSync(lastSync: String?, page: Int, size: Int) = pull("product sub-category", page)
        override suspend fun updateGroups(models: List<ProductGroupApiModel>) = push(models)
        override suspend fun updateCategories(models: List<ProductGroupApiModel>) = push(models)
        override suspend fun updateBrands(models: List<ProductGroupApiModel>) = push(models)
        override suspend fun updateSubCategories(models: List<ProductGroupApiModel>) = push(models)
    }
    val repository = ProductCatalogSyncRepository(api, db.groupDao(), db.categoryDao(), db.brandDao(), db.subCategoryDao())
    SyncSubject(
        SyncEntity.PRODUCT_CATALOG, server, ProductCatalogSyncDelegate(repository),
        toWire = { ProductGroupApiModel(id = it.id, name = it.note, active = it.active) },
        save = { row, synced -> if (synced) saveSynced(db, listOf(row)) else save(db, listOf(row)) },
        load = { id -> load(db, id) },
    )
}

class FakeProductApi(private val server: FakeServer<ProductApiModel>) : ProductApi by unused() {
    val payloads = mutableListOf<ProductApiModel>()

    override suspend fun getProduct(productId: String) =
        runCatching { server.pages.flatten().single { it.id == productId } }

    override suspend fun getProductsSync(lastSync: String?, page: Int, size: Int, sortBy: String, sortDir: String) =
        Result.success(server.page(page))

    override suspend fun bulkUpdateProducts(products: List<ProductApiModel>) = runCatching {
        payloads += products
        server.receive(products) { PushedRow(it.id, it.status != "DELETED") }
    }
}

fun productApiModel(row: TestRow) = ProductApiModel(
    id = row.id, name = row.note, code = row.id, groupId = null, brandId = null, categoryId = null, subCategoryId = null,
    mrp = 0.0, dp = 0.0, sellingPrice = 0.0, taxCode = "", status = if (row.active) "ACTIVE" else "DELETED", updatedAt = row.updatedAt,
    baseUnitId = null, baseUnit = null, unitConversions = emptyList(), images = emptyList(),
)

object NoDevice : DeviceService by unused() {
    override fun getDeviceId() = ""
}
