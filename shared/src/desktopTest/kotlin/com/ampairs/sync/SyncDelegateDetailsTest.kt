package com.ampairs.sync

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.ampairs.database.AmpairsWorkspaceDatabase
import com.ampairs.ecom.api.model.AddressRequest
import com.ampairs.ecom.api.model.AddressResponse
import com.ampairs.ecom.data.api.EcomApi
import com.ampairs.ecom.data.db.entity.CustomerAddressEntity
import com.ampairs.ecom.data.repository.AddressRepository
import com.ampairs.ecom.data.repository.toEntity
import com.ampairs.file.api.FileEntityType
import com.ampairs.file.data.api.FileApiService
import com.ampairs.file.data.api.model.EntityImageApiModel
import com.ampairs.file.db.entity.FileEntity
import com.ampairs.file.manager.FileManager
import com.ampairs.file.sync.FileSyncDelegate
import com.ampairs.product.api.model.ProductApiModel
import com.ampairs.product.api.model.UnitConversionApiModel
import com.ampairs.product.domain.asDatabaseModel
import com.ampairs.product.sync.ProductSyncDelegate
import com.ampairs.sequence.data.api.SequenceApi
import com.ampairs.sequence.data.db.entity.toEntity
import com.ampairs.sequence.domain.model.AllocationStatus
import com.ampairs.sequence.domain.model.SequenceAllocation
import com.ampairs.sequence.domain.model.SequenceAllocationReportRequest
import com.ampairs.sequence.sync.SequenceSyncDelegate
import com.ampairs.sync.db.SyncPersistStatus
import com.ampairs.unit.data.db.entity.UnitConversionEntity
import com.ampairs.unit.data.db.entity.toEntity
import com.ampairs.unit.data.repository.UnitRepository
import com.ampairs.unit.domain.model.Unit as MeasureUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** Behaviour of single delegates that [SyncDelegateContractTest] does not cover. */
class SyncDelegateDetailsTest {
    private val db = Room.inMemoryDatabaseBuilder<AmpairsWorkspaceDatabase>()
        .setDriver(BundledSQLiteDriver())
        .build()

    @AfterTest
    fun closeDatabase() = db.close()

    /** Fails when a resource is added without deciding how its sync is tested. */
    @Test
    fun `every synced resource has a sync test`() {
        val contract = syncSubjects.map { it.create(db).entity }
        val ownTest = listOf(
            SyncEntity.CUSTOMER, SyncEntity.ORDER, SyncEntity.INVOICE, SyncEntity.PAYMENT_VOUCHER, SyncEntity.FORM,
            SyncEntity.DEMAND_FORECAST, SyncEntity.BUSINESS, SyncEntity.FILE, // file: below
        )
        val pullOnlyOrUnused = listOf(
            SyncEntity.MODULE, SyncEntity.ECOM_PRODUCT, SyncEntity.ECOM_ORDER,
            SyncEntity.PRODUCT_IMAGE, SyncEntity.CUSTOMER_IMAGE,
        )
        assertEquals(SyncEntity.entries.toSet(), (contract + ownTest + pullOnlyOrUnused).toSet())
    }

    // ---- product: unit conversions travel with the product ----------------------------------------

    private val products = FakeServer<ProductApiModel>()
    private val productApi = FakeProductApi(products)
    private val units = UnitRepository(db.unitDao(), db.unitConversionDao(), db.syncStateDao())
    private val productDelegate = ProductSyncDelegate(productApi, db.productDao(), db.syncStateDao(), units)

    private suspend fun saveProductWithConversion() {
        listOf("BOX", "PCS").forEach { db.unitDao().insertUnit(MeasureUnit(uid = it, name = it).toEntity()) }
        db.productDao().insert(listOf(productApiModel(TestRow("P"))).asDatabaseModel().single().copy(synced = 1))
        saveConversion(10.0)
    }

    private suspend fun saveConversion(multiplier: Double) = db.unitConversionDao().insertUnitConversion(
        UnitConversionEntity(id = "C", productId = "P", baseUnitId = "BOX", derivedUnitId = "PCS", multiplier = multiplier, synced = false)
    )

    @Test
    fun `a changed unit conversion is pushed even when its product is unchanged`() = runBlocking {
        saveProductWithConversion()

        assertIs<SyncResult.Success>(productDelegate.pushPendingToServer())

        assertEquals(10.0, productApi.payloads.single().unitConversions.single().multiplier)
        assertEquals(0, db.unitConversionDao().unsyncedCountForProduct("P"))
    }

    @Test
    fun `a unit conversion edited during the product push is pushed again`() = runBlocking {
        saveProductWithConversion()
        products.duringPush = { saveConversion(12.0) }

        productDelegate.pushPendingToServer()
        assertEquals(1, db.unitConversionDao().unsyncedCountForProduct("P"))

        products.duringPush = {}
        productDelegate.pushPendingToServer()
        assertEquals(listOf(10.0, 12.0), productApi.payloads.map { it.unitConversions.single().multiplier })
        assertEquals(0, db.unitConversionDao().unsyncedCountForProduct("P"))
    }

    @Test
    fun `a pulled product brings its conversions and keeps what only this device knows`() = runBlocking {
        db.productDao().insert(listOf(productApiModel(TestRow("P"))).asDatabaseModel().single().copy(synced = 1, low_stock_alert = 5.0))
        val conversion = UnitConversionApiModel(uid = "C", entityId = "P", baseUnitId = "BOX", derivedUnitId = "PCS", multiplier = 12.0)
        products.pages = listOf(listOf(productApiModel(TestRow("P")).copy(description = "Long grain", unitConversions = listOf(conversion))))

        assertIs<SyncResult.Success>(productDelegate.pullFromServer())

        assertEquals("Long grain" to 5.0, db.productDao().productById("P")?.let { it.description to it.low_stock_alert })
        assertEquals(12.0, db.unitConversionDao().getUnitConversion("P", "BOX", "PCS")?.multiplier)
    }

    @Test
    fun `a live delete event removes the product unless it has an unsynced edit`() = runBlocking {
        val rows = listOf("SYNCED", "EDITED").map { productApiModel(TestRow(it, "mine")) }.asDatabaseModel()
        db.productDao().insert(rows[0].copy(synced = 1))
        db.productDao().insert(rows[1].copy(synced = 0))
        products.pages = listOf(listOf("SYNCED", "EDITED").map { productApiModel(TestRow(it, active = false)) })

        productDelegate.handleBackendEvent("SYNCED", "DELETED")
        productDelegate.handleBackendEvent("EDITED", "DELETED")

        assertNull(db.productDao().productById("SYNCED"))
        assertEquals("mine" to 0, db.productDao().productById("EDITED")?.let { it.name to it.synced })
    }

    // ---- number sequences: used numbers are reported ----------------------------------------------

    @Test
    fun `used numbers are reported and an exhausted block is closed`() = runBlocking {
        val dao = db.sequenceAllocationDao()
        dao.insertAllocation(SequenceAllocation(uid = "S", rangeEnd = 5, nextAvailable = 5).toEntity(synced = false))
        val api = object : SequenceApi by unused() {
            override suspend fun reportAllocations(reports: List<SequenceAllocationReportRequest>): List<SequenceAllocation> {
                assertEquals(listOf("S" to 5L), reports.map { it.uid to it.nextAvailable })
                return listOf(SequenceAllocation(uid = "S", status = AllocationStatus.EXHAUSTED))
            }
        }
        val delegate = SequenceSyncDelegate(api, db.sequenceDefinitionDao(), dao, db.syncStateDao(), NoDevice)

        assertIs<SyncResult.Success>(delegate.pushPendingToServer())

        assertEquals(AllocationStatus.EXHAUSTED to true, dao.getByUid("S")?.let { it.status to it.synced })
    }

    // ---- storefront address: the server may assign its own id -------------------------------------

    @Test
    fun `an address edited during the push keeps the edit under the server's id`() = runBlocking {
        val dao = db.addressDao()
        val address = CustomerAddressEntity(uid = "LOCAL", address_line1 = "before", city = "", state = "", pin_code = "")
        dao.upsert(address)
        val api = object : EcomApi by unused() {
            override suspend fun updateAddress(addressId: String, request: AddressRequest): Result<AddressResponse> {
                dao.upsert(address.copy(address_line1 = "after"))
                return Result.success(AddressResponse(uid = "SERVER"))
            }
        }

        AddressRepository(api, dao).pushPendingToServer()

        assertNull(dao.byId("LOCAL"))
        assertEquals("after" to 0, dao.byId("SERVER")?.let { it.address_line1 to it.synced })
    }

    // ---- files -----------------------------------------------------------------------------------

    private val refused = mutableSetOf<String>()
    private var duringUpload: suspend () -> kotlin.Unit = {}
    private val deletedOnServer = mutableListOf<String>()
    private val uploads = mutableListOf<String>()
    private val fileApi = object : FileApiService by unused() {
        override suspend fun upload(
            entityType: FileEntityType, entityUid: String, localUid: String, fileName: String,
            contentType: String, imageData: ByteArray, isPrimary: Boolean,
        ): Result<EntityImageApiModel> {
            uploads += localUid
            duringUpload()
            return if (localUid in refused) Result.failure(Exception("refused"))
            else Result.success(EntityImageApiModel(uid = localUid, imageUrl = "https://img/$localUid"))
        }
        override suspend fun deleteImage(imageUid: String): Result<kotlin.Unit> =
            if (imageUid in refused) Result.failure(Exception("refused")) else Result.success(kotlin.Unit).also { deletedOnServer += imageUid }
    }
    private val fileManager = object : FileManager by unused() {
        override suspend fun readFile(filePath: String) = byteArrayOf(1)
    }
    private val fileDelegate = FileSyncDelegate(db.fileDao(), fileApi, fileManager, db.syncStateDao())

    private suspend fun saveFile(uid: String, localPath: String? = "/$uid", imageUrl: String = "", deleted: Boolean = false) = db.fileDao().insert(
        FileEntity(
            uid = uid, entityType = FileEntityType.entries.first().backendValue, entityUid = "E", fileName = uid, contentType = "image/png",
            localPath = localPath, imageUrl = imageUrl, uploadStatus = if (deleted) "SYNCED" else "PENDING", softDeleted = if (deleted) 1 else 0,
        )
    )

    @Test
    fun `an uploaded file is synced and a refused one is retried`() = runBlocking {
        saveFile("OK")
        saveFile("NO")
        refused += "NO"

        assertIs<SyncResult.Failure>(fileDelegate.pushPendingToServer())
        assertEquals(listOf("NO"), db.fileDao().getPendingUploads().map { it.uid })

        refused.clear()
        assertIs<SyncResult.Success>(fileDelegate.pushPendingToServer())
        assertEquals(emptyList<FileEntity>(), db.fileDao().getPendingUploads())
    }

    @Test
    fun `a file missing on the device does not block the others`() = runBlocking {
        saveFile("OK")
        saveFile("GONE", localPath = null)

        assertIs<SyncResult.Success>(fileDelegate.pushPendingToServer())
        Unit
    }

    @Test
    fun `a refused delete is reported and retried`() = runBlocking {
        saveFile("F", imageUrl = "https://img/F", deleted = true)
        refused += "F"

        assertIs<SyncResult.Failure>(fileDelegate.pushPendingToServer())

        refused.clear()
        assertIs<SyncResult.Success>(fileDelegate.pushPendingToServer())
        assertEquals(listOf("F"), deletedOnServer)
        assertEquals(emptyList<FileEntity>(), db.fileDao().getPendingDeletes())
    }

    @Test
    fun `a file deleted during its upload is deleted on the server next`() = runBlocking {
        saveFile("F")
        duringUpload = { db.fileDao().softDelete("F") }

        fileDelegate.pushPendingToServer()
        fileDelegate.pushPendingToServer()

        assertEquals(listOf("F"), deletedOnServer)
    }

    // ---- files: the app was closed during the upload ----------------------------------------------

    /** What an upload leaves behind when the app is closed before the server answers. */
    private suspend fun saveInterruptedFile(uid: String) {
        saveFile(uid)
        db.fileDao().updateUploadStatus(uid, "UPLOADING")
    }

    private suspend fun uploadStatus(uid: String) = db.fileDao().getByUid(uid)?.uploadStatus

    @Test
    fun `an interrupted upload is sent by the next push`() = runBlocking {
        saveInterruptedFile("F")

        assertIs<SyncResult.Success>(fileDelegate.pushPendingToServer())

        assertEquals(listOf("F"), uploads)
        assertEquals("COMPLETED" to 1, db.fileDao().getByUid("F")?.let { it.uploadStatus to it.synced })
    }

    @Test
    fun `an interrupted upload that is refused fails and is retried`() = runBlocking {
        saveInterruptedFile("F")
        refused += "F"

        assertIs<SyncResult.Failure>(fileDelegate.pushPendingToServer())
        assertEquals("FAILED", uploadStatus("F"))

        refused.clear()
        assertIs<SyncResult.Success>(fileDelegate.pushPendingToServer())
        assertEquals("COMPLETED", uploadStatus("F"))
    }

    @Test
    fun `a file deleted after its upload was interrupted is deleted and not uploaded`() = runBlocking {
        saveInterruptedFile("F")
        db.fileDao().softDelete("F")

        assertIs<SyncResult.Success>(fileDelegate.pushPendingToServer())

        assertEquals(emptyList(), uploads)
        assertEquals(listOf("F"), deletedOnServer)
    }

    private fun withFileSync(block: suspend (CentralSyncService) -> kotlin.Unit) = runBlocking {
        val service = CentralSyncService().apply { setDelegates { mapOf(SyncEntity.FILE to fileDelegate) } }
        try {
            service.start(db.syncStateDao())
            block(service)
        } finally {
            service.stop()
        }
    }

    private suspend fun eventually(condition: suspend () -> Boolean) = withTimeout(5_000) {
        while (!condition()) delay(10)
    }

    @Test
    fun `a file whose pending push was already forgotten is sent when the app starts`() {
        runBlocking {
            saveInterruptedFile("F")
            // Earlier versions found nothing to send after the restart and recorded a successful push.
            db.syncStateDao().completePush(SyncEntity.FILE, request = null, now = 1)
        }
        withFileSync {
            eventually { uploadStatus("F") == "COMPLETED" }
            assertEquals(listOf("F"), uploads)
        }
    }

    @Test
    fun `an unconfirmed delete of an interrupted upload is sent again when the app starts`() {
        runBlocking {
            saveInterruptedFile("F")
            db.fileDao().softDelete("F")
            refused += "F"
            fileDelegate.pushPendingToServer()
            db.syncStateDao().completePush(SyncEntity.FILE, request = null, now = 1)
            refused.clear()
        }
        withFileSync { eventually { deletedOnServer == listOf("F") } }
    }

    @Test
    fun `a file is uploaded once when a second push is requested during its upload`() {
        val uploadStarted = CompletableDeferred<kotlin.Unit>()
        val serverAnswers = CompletableDeferred<kotlin.Unit>()
        duringUpload = {
            uploadStarted.complete(kotlin.Unit)
            serverAnswers.await()
        }
        withFileSync { service ->
            saveFile("F")
            service.markPendingPush(SyncEntity.FILE)
            uploadStarted.await()
            service.markPendingPush(SyncEntity.FILE)
            service.emit(SyncEvent.TriggerPush(SyncEntity.FILE))
            delay(300)
            assertEquals(listOf("F"), uploads)

            serverAnswers.complete(kotlin.Unit)
            eventually { db.syncStateDao().getAll().single().statusName == SyncPersistStatus.IDLE }
            delay(300)
            assertEquals(listOf("F"), uploads)
            assertEquals("COMPLETED", uploadStatus("F"))
        }
    }
}
