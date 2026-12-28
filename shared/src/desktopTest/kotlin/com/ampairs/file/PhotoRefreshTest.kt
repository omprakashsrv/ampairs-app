package com.ampairs.file

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.ampairs.database.AmpairsWorkspaceDatabase
import com.ampairs.file.api.FileEntityType
import com.ampairs.file.api.FilePickerResult
import com.ampairs.file.data.api.FileApiService
import com.ampairs.file.data.api.model.EntityImageApiModel
import com.ampairs.file.data.api.model.EntityImageListApiModel
import com.ampairs.file.domain.FileRepositoryImpl
import com.ampairs.file.manager.FileManager
import com.ampairs.file.picker.FilePicker
import com.ampairs.file.sync.FileSyncDelegate
import com.ampairs.product.catalog.CatalogFormEvent
import com.ampairs.product.catalog.CatalogFormState
import com.ampairs.product.catalog.CatalogFormViewModel
import com.ampairs.product.catalog.ProductCatalogRepository
import com.ampairs.product.catalog.ProductCatalogType
import com.ampairs.sync.CentralSyncService
import com.ampairs.sync.SyncResult
import com.ampairs.sync.unused
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** Photos on two devices of one workspace, with the real database, repositories, file push and form. */
class PhotoRefreshTest {

    /** Like the backend: a new primary photo takes over from the old one, a deleted one is not listed. */
    private class Server {
        val photos = linkedMapOf<String, EntityImageApiModel>()

        fun add(uid: String, type: FileEntityType, entityUid: String, primary: Boolean = true) {
            if (primary) photos.replaceAll { _, p -> if (p.entityUid == entityUid) p.copy(isPrimary = false) else p }
            photos[uid] = EntityImageApiModel(
                uid = uid, entityType = type.backendValue, entityUid = entityUid,
                imageUrl = "https://img/$uid", isPrimary = primary,
            )
        }
    }

    private class Device(private val server: Server) {
        val db = Room.inMemoryDatabaseBuilder<AmpairsWorkspaceDatabase>().setDriver(BundledSQLiteDriver()).build()
        var online = true
        var nextPick: FilePickerResult? = null

        /** Runs after the server has put its list together and before the device receives it. */
        var whileListTravels: suspend () -> Unit = {}

        /** Runs after the server has stored an upload and before the device receives the answer. */
        var whileUploadAnswerTravels: suspend () -> Unit = {}

        private val disk = mutableMapOf<String, ByteArray>()
        private val fileManager = object : FileManager by unused() {
            override suspend fun saveToCache(fileId: String, imageData: ByteArray, fileName: String) =
                "/$fileId".also { disk[it] = imageData }
            override suspend fun readFile(filePath: String) = disk.getValue(filePath)
        }
        private val api = object : FileApiService by unused() {
            override suspend fun upload(
                entityType: FileEntityType, entityUid: String, localUid: String, fileName: String,
                contentType: String, imageData: ByteArray, isPrimary: Boolean,
            ) = request {
                server.add(localUid, entityType, entityUid, isPrimary)
                server.photos.getValue(localUid)
            }.mapCatching { answer -> whileUploadAnswerTravels(); answer }
            override suspend fun getImages(entityType: FileEntityType, entityUid: String, lastSync: String?) = request {
                EntityImageListApiModel(
                    server.photos.values.filter { it.entityType == entityType.backendValue && it.entityUid == entityUid }
                )
            }.also { whileListTravels() }
            override suspend fun deleteImage(imageUid: String) = request { server.photos.remove(imageUid); Unit }
        }

        private fun <T> request(answer: () -> T): Result<T> = runCatching {
            check(online) { "offline" }
            answer()
        }

        val files = FileRepositoryImpl(db.fileDao(), api, fileManager, db.syncStateDao())
        val push = FileSyncDelegate(db.fileDao(), api, fileManager, db.syncStateDao())
        val catalog = ProductCatalogRepository(
            db.brandDao(), db.categoryDao(), db.subCategoryDao(), db.groupDao(), files, db.syncStateDao(),
        )
        private val picker = object : FilePicker by unused() {
            override suspend fun pickSingleImage() = nextPick
        }

        fun open(type: ProductCatalogType = ProductCatalogType.BRANDS) =
            CatalogFormViewModel(catalog, CentralSyncService(), picker, files, type, "X")

        suspend fun addPhoto(type: FileEntityType, name: String = "photo", primary: Boolean = true): String =
            files.saveLocally(type, "X", picked(name), primary).getOrThrow().uid

        suspend fun photos(type: FileEntityType) = files.observeFiles(type, "X").first().map { it.uid }

        suspend fun mainPhotos(type: FileEntityType) =
            files.observeFiles(type, "X").first().filter { it.isPrimary }.map { it.uid }

        suspend fun listPhoto(type: ProductCatalogType = ProductCatalogType.BRANDS) =
            catalog.observeAllItems(type).first().single().imageUrl
    }

    private val server = Server()
    private val a = Device(server)
    private val b = Device(server)

    init {
        runBlocking {
            listOf(a, b).forEach { device ->
                ProductCatalogType.entries.forEach { device.catalog.createItem(it, "X", "Name").getOrThrow() }
            }
        }
    }

    @AfterTest
    fun closeDatabases() {
        a.db.close()
        b.db.close()
    }

    // ---- the form ----------------------------------------------------------------------------------

    @Test
    fun `opening an item shows the photo another device added and then the list does too`() = runBlocking {
        mapOf(
            ProductCatalogType.BRANDS to FileEntityType.BRAND,
            ProductCatalogType.CATEGORIES to FileEntityType.CATEGORY,
            ProductCatalogType.SUB_CATEGORIES to FileEntityType.SUB_CATEGORY,
            ProductCatalogType.GROUPS to FileEntityType.GROUP,
        ).forEach { (type, fileType) ->
            val uid = a.addPhoto(fileType)
            a.push.pushPendingToServer()

            b.open(type).await { it.currentImageUrl == "https://img/$uid" && it.currentFileUid == uid }

            assertEquals("https://img/$uid", b.listPhoto(type))
        }
    }

    @Test
    fun `a photo deleted on another device disappears after opening the item`() = runBlocking {
        val uid = sharedPhoto()
        a.files.deleteFile(uid)
        a.push.pushPendingToServer()
        assertNotNull(b.listPhoto())

        b.open().await { it.name == "Name" && it.currentImageUrl == null && it.currentFileUid == null }

        eventually { b.listPhoto() == null }
    }

    @Test
    fun `a refresh leaves typed text and the switch alone`() = runBlocking {
        server.add("NEW", FileEntityType.BRAND, "X")
        val list = b.holdList()
        val form = b.open()
        form.await { it.name == "Name" }
        form.onNameChange("Typed")
        form.onActiveToggle(false)

        list.complete(Unit)

        val state = form.await { it.currentFileUid == "NEW" }
        assertEquals("Typed" to false, state.name to state.active)
    }

    @Test
    fun `a refresh keeps the picked photo and removing that one leaves the unseen photo alone`() = runBlocking {
        server.add("NEW", FileEntityType.BRAND, "X")
        b.nextPick = picked("mine")
        val list = b.holdList()
        val form = b.open()
        form.await { it.name == "Name" }
        form.pickImage()
        form.await { it.pendingImage != null }

        list.complete(Unit)
        b.awaitRow("NEW")

        assertEquals("mine", form.state.value.pendingImage?.fileName)
        form.removeImage()
        form.saveAndWait()
        assertEquals(listOf("NEW"), b.photos(FileEntityType.BRAND))
    }

    @Test
    fun `a photo removed in the form stays removed when the refresh brings another one`() = runBlocking {
        val old = sharedPhoto()
        server.add("NEW", FileEntityType.BRAND, "X")
        val list = b.holdList()
        val form = b.open()
        form.await { it.currentFileUid == old }
        form.removeImage()

        list.complete(Unit)
        b.awaitRow("NEW")

        assertNull(form.state.value.currentImageUrl)
        form.saveAndWait()
        assertTrue(old !in b.photos(FileEntityType.BRAND), "the photo that was shown is deleted")
        assertTrue("NEW" in b.photos(FileEntityType.BRAND), "a photo the user never saw is kept")
    }

    @Test
    fun `remove deletes the photo that the refresh has just brought`() = runBlocking {
        sharedPhoto()
        server.add("NEW", FileEntityType.BRAND, "X")
        val form = b.open()
        form.await { it.currentImageUrl == "https://img/NEW" }

        form.removeImage()
        form.saveAndWait()
        b.push.pushPendingToServer()

        assertTrue("NEW" !in server.photos)
        assertNull(b.listPhoto())
    }

    @Test
    fun `without a connection the form shows the local photo`() = runBlocking {
        val uid = sharedPhoto()
        b.online = false

        val form = b.open()

        form.await { it.currentImageUrl == "https://img/$uid" }
        delay(SETTLE_MS)
        assertEquals("https://img/$uid", form.state.value.currentImageUrl)
    }

    @Test
    fun `a photo added offline is shown although its upload failed`() = runBlocking {
        sharedPhoto()
        b.online = false
        b.files.deleteFile(b.photos(FileEntityType.BRAND).single())
        val uid = b.addPhoto(FileEntityType.BRAND)
        b.push.pushPendingToServer()

        b.open().await { it.currentImageUrl == "file:///$uid" }

        assertEquals("file:///$uid", b.listPhoto())
    }

    // ---- the refresh, for every kind of photo --------------------------------------------------------

    @Test
    fun `a photo removed offline stays removed after a refresh and the server learns of it`() = runBlocking {
        photoTypes.forEach { type ->
            val uid = sharedPhoto(type)
            b.files.deleteFile(uid)

            b.files.pullFromServer(type, "X").getOrThrow()

            assertEquals(emptyList(), b.photos(type), "$type")
            b.push.pushPendingToServer()
            assertTrue(uid !in server.photos, "$type")
        }
    }

    @Test
    fun `a photo whose delete is sent while the list travels stays removed`() = runBlocking {
        val uid = sharedPhoto()
        b.whileListTravels = {
            b.files.deleteFile(uid)
            b.push.pushPendingToServer()
        }

        b.files.pullFromServer(FileEntityType.BRAND, "X").getOrThrow()

        assertEquals(emptyList(), b.photos(FileEntityType.BRAND))
    }

    @Test
    fun `a photo not uploaded yet survives a refresh and stays the main photo`() = runBlocking {
        photoTypes.forEach { type ->
            sharedPhoto(type)
            val mine = b.addPhoto(type, "mine")

            b.files.pullFromServer(type, "X").getOrThrow()

            assertEquals(listOf(mine), b.mainPhotos(type), "$type")
            b.push.pushPendingToServer()
            assertTrue(mine in server.photos, "$type")
        }
    }

    @Test
    fun `a photo whose upload finishes while the list travels survives`() = runBlocking {
        val uid = b.addPhoto(FileEntityType.BRAND)
        b.whileListTravels = { b.push.pushPendingToServer() }

        b.files.pullFromServer(FileEntityType.BRAND, "X").getOrThrow()

        assertEquals(listOf(uid), b.photos(FileEntityType.BRAND))
    }

    @Test
    fun `a refresh between an upload and its answer keeps the new main photo`() = runBlocking {
        photoTypes.forEach { type ->
            sharedPhoto(type)
            val mine = b.addPhoto(type, "mine")
            b.whileUploadAnswerTravels = { b.files.pullFromServer(type, "X").getOrThrow() }

            b.push.pushPendingToServer()

            assertEquals(listOf(mine), b.mainPhotos(type), "$type")
        }
    }

    @Test
    fun `an uploaded photo whose answer was lost is still shown after a refresh`() = runBlocking {
        sharedPhoto()
        val mine = b.addPhoto(FileEntityType.BRAND, "mine")
        b.whileUploadAnswerTravels = { error("timeout") }
        b.push.pushPendingToServer()
        assertTrue(mine in server.photos)

        b.open().await { it.currentImageUrl == "https://img/$mine" && it.currentFileUid == mine }
        assertEquals("https://img/$mine", b.listPhoto())
    }

    @Test
    fun `an upload whose answer is lost after a refresh is sent again and settles`() = runBlocking {
        val mine = b.addPhoto(FileEntityType.BRAND)
        b.whileUploadAnswerTravels = {
            b.files.pullFromServer(FileEntityType.BRAND, "X").getOrThrow()
            error("timeout")
        }
        assertIs<SyncResult.Failure>(b.push.pushPendingToServer())

        b.whileUploadAnswerTravels = {}
        assertIs<SyncResult.Success>(b.push.pushPendingToServer())

        assertEquals(emptyList(), b.db.fileDao().getPendingUploads())
        assertEquals(listOf(mine), b.mainPhotos(FileEntityType.BRAND))
    }

    // ---- helpers -----------------------------------------------------------------------------------

    private val photoTypes = listOf(FileEntityType.BRAND, FileEntityType.CUSTOMER, FileEntityType.PRODUCT)

    /** A photo that is on the server and on both devices. */
    private suspend fun sharedPhoto(type: FileEntityType = FileEntityType.BRAND): String {
        val uid = a.addPhoto(type)
        a.push.pushPendingToServer()
        b.files.pullFromServer(type, "X").getOrThrow()
        return uid
    }

    private fun Device.holdList() = CompletableDeferred<Unit>().also { whileListTravels = { it.await() } }

    /** Waits until the refresh has stored [uid] and an open form has had time to react. */
    private suspend fun Device.awaitRow(uid: String) {
        eventually { db.fileDao().getByUid(uid) != null }
        delay(SETTLE_MS)
    }

    private suspend fun CatalogFormViewModel.saveAndWait() = coroutineScope {
        val outcome = async(start = CoroutineStart.UNDISPATCHED) { events.first() }
        save()
        assertEquals<CatalogFormEvent>(CatalogFormEvent.SaveSuccess, withTimeout(5_000) { outcome.await() })
    }

    private suspend fun CatalogFormViewModel.await(condition: (CatalogFormState) -> Boolean): CatalogFormState =
        withTimeout(5_000) { state.first(condition) }

    private suspend fun eventually(condition: suspend () -> Boolean) =
        withTimeout(5_000) { while (!condition()) delay(10) }

    private companion object {
        const val SETTLE_MS = 200L

        fun picked(name: String) = FilePickerResult(name, "image/png", 1, name.encodeToByteArray())
    }
}
