package com.ampairs.printing

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.ampairs.database.AmpairsWorkspaceDatabase
import com.ampairs.file.api.FileEntityType
import com.ampairs.file.api.FilePickerResult
import com.ampairs.file.data.api.FileApiService
import com.ampairs.file.data.api.model.EntityImageApiModel
import com.ampairs.file.domain.FileRepositoryImpl
import com.ampairs.file.manager.FileManager
import com.ampairs.file.sync.FileSyncDelegate
import com.ampairs.printing.core.model.ConnectionType
import com.ampairs.printing.core.model.DocumentType
import com.ampairs.printing.core.model.FieldValue
import com.ampairs.printing.core.model.PaperSpec
import com.ampairs.printing.core.model.PrinterClass
import com.ampairs.printing.core.model.PrinterProfile
import com.ampairs.printing.core.model.Template
import com.ampairs.printing.core.model.TemplateKind
import com.ampairs.printing.core.provider.PrintValueProvider
import com.ampairs.printing.core.render.RenderedOutput
import com.ampairs.printing.core.transport.PrinterTransport
import com.ampairs.printing.core.transport.PrinterTransportFactory
import com.ampairs.printing.data.api.TemplateApi
import com.ampairs.printing.data.api.TemplateDto
import com.ampairs.printing.data.repository.PrintJobRepository
import com.ampairs.printing.data.repository.PrinterRepository
import com.ampairs.printing.data.repository.TemplateRepository
import com.ampairs.printing.service.PrintCoordinator
import com.ampairs.printing.service.PrintService
import com.ampairs.printing.sync.TemplateSyncDelegate
import com.ampairs.printing.ui.TemplateEditUiState
import com.ampairs.printing.ui.TemplateEditViewModel
import com.ampairs.sync.CentralSyncService
import com.ampairs.sync.SyncEntity
import com.ampairs.sync.SyncResult
import com.ampairs.sync.pageOf
import com.ampairs.sync.unused
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** An imported HTML template on two devices of one workspace, with the real repositories and sync delegates. */
class HtmlTemplateOnOtherDevicesTest {

    private class Server {
        val templates = linkedMapOf<String, TemplateDto>()
        val files = linkedMapOf<String, StoredFile>()
        var refuseUploads = false
        var refuseTemplates = false

        /** Like the backend: equal content of one template is stored once, under the first uid. */
        fun store(uid: String, templateId: String, content: ByteArray): String {
            val existing = files.entries.firstOrNull { (_, file) ->
                file.active && file.templateId == templateId && file.content.contentEquals(content)
            }
            if (existing != null) return existing.key
            files[uid] = StoredFile(templateId, content)
            return uid
        }

        fun currentFileUid() = printingFileUid(templates.getValue("T").templateJson)
    }

    private class StoredFile(val templateId: String, val content: ByteArray, var active: Boolean = true)

    private class Device(private val server: Server) {
        val db = Room.inMemoryDatabaseBuilder<AmpairsWorkspaceDatabase>().setDriver(BundledSQLiteDriver()).build()
        val disk = mutableMapOf<String, ByteArray>()
        var online = true
        var diskFull = false
        val printed = mutableListOf<String>()

        private val fileManager = object : FileManager by unused() {
            override suspend fun saveToCache(fileId: String, imageData: ByteArray, fileName: String) =
                if (diskFull) error("disk full") else "/$fileId".also { disk[it] = imageData }
            override suspend fun fileExists(filePath: String) = filePath in disk
            override suspend fun readFile(filePath: String) = disk[filePath] ?: error("File not found: $filePath")
        }
        private val fileApi = object : FileApiService by unused() {
            override suspend fun upload(
                entityType: FileEntityType, entityUid: String, localUid: String, fileName: String,
                contentType: String, imageData: ByteArray, isPrimary: Boolean,
            ) = request {
                check(!server.refuseUploads) { "refused" }
                val uid = server.store(localUid, entityUid, imageData)
                EntityImageApiModel(uid = uid, imageUrl = "https://files/$uid")
            }
            override suspend fun download(fileUid: String) = request {
                server.files[fileUid]?.takeIf { it.active }?.content ?: error("HTTP 404")
            }
            override suspend fun deleteImage(imageUid: String) = request {
                server.files[imageUid]?.active = false
            }
        }
        private val templateApi = object : TemplateApi {
            override suspend fun getTemplatesSync(lastSync: String, page: Int, size: Int, sortBy: String, sortDir: String) =
                pageOf(listOf(server.templates.values.toList()), page)
            override suspend fun pushTemplates(templates: List<TemplateDto>) =
                if (server.refuseTemplates) error("refused") else templates.onEach { server.templates[it.id] = it }
        }

        private fun <T> request(answer: () -> T): Result<T> = runCatching {
            check(online) { "offline" }
            answer()
        }

        val files = FileRepositoryImpl(db.fileDao(), fileApi, fileManager, db.syncStateDao())
        val templates = TemplateRepository(db.printTemplateDao(), db.syncStateDao())
        val fileSync = FileSyncDelegate(db.fileDao(), fileApi, fileManager, db.syncStateDao())
        val templateSync = TemplateSyncDelegate(templateApi, db.printTemplateDao(), files)
        private val transport = object : PrinterTransport by unused() {
            override suspend fun open(profile: PrinterProfile) = Result.success(Unit)
            override suspend fun send(output: RenderedOutput): Result<Unit> {
                printed += (output as RenderedOutput.Markup).html
                return Result.success(Unit)
            }
            override suspend fun close() = Unit
        }
        private var attempt = 0
        private val printers = PrinterRepository(db.printerDao(), db.printRoutingDao())
        private val coordinator = PrintCoordinator(
            printers, templates, PrintJobRepository(db.printJobDao()),
            PrintService(object : PrinterTransportFactory { override fun transportFor(profile: PrinterProfile) = transport }),
            files, emptyMap(),
        )

        suspend fun importTemplate(html: String) {
            val file = files.saveLocally(FileEntityType.PRINT_TEMPLATE, "T", picked(html), isPrimary = true).getOrThrow()
            templates.save(
                Template(
                    id = "T", name = "Mine", documentType = DocumentType.INVOICE, printerClass = PrinterClass.PAGE,
                    paper = PaperSpec.Page(), kind = TemplateKind.STATIC, isDefault = true, htmlFileUid = file.uid,
                )
            )
        }

        suspend fun replaceTemplate(html: String) {
            val editor = openEditor()
            editor.onHtmlFilePicked(picked(html))
            editor.saveAndWait()
        }

        suspend fun sync() {
            fileSync.pushPendingToServer()
            templateSync.pushPendingToServer()
            templateSync.pullFromServer()
        }

        suspend fun openEditor() = TemplateEditViewModel("T", templates, files).also { it.await { state -> !state.loading } }

        suspend fun preview(): TemplateEditUiState =
            openEditor().await { it.previewHtml != null || it.htmlFileUnavailable }

        suspend fun print() = run {
            printers.savePrinter(
                PrinterProfile("P", "Page", PrinterClass.PAGE, ConnectionType.OS_PRINT, paper = PaperSpec.Page())
            )
            coordinator.print(invoice, "I", idempotencyKey = "J${attempt++}")
        }
    }

    private val server = Server()
    private val a = Device(server)
    private val b = Device(server)

    @AfterTest
    fun closeDatabases() {
        a.db.close()
        b.db.close()
    }

    @Test
    fun `an imported template shows its preview on another device`() = runBlocking {
        a.importTemplate("<p>Hello</p>")
        a.sync()
        b.sync()

        assertContains(assertNotNull(b.preview().previewHtml), "Hello")
        Unit
    }

    @Test
    fun `an imported template prints on another device`() = runBlocking {
        a.importTemplate("<p>Hello</p>")
        a.sync()
        b.sync()

        b.print().getOrThrow()

        assertContains(b.printed.single(), "Hello")
        Unit
    }

    @Test
    fun `a template that has synced once prints offline`() = runBlocking {
        a.importTemplate("<p>Hello</p>")
        a.sync()
        b.sync()
        b.online = false

        b.print().getOrThrow()

        assertContains(b.printed.single(), "Hello")
        Unit
    }

    @Test
    fun `the importing device previews and prints before anything is uploaded`() = runBlocking {
        a.online = false
        a.importTemplate("<p>Hello</p>")

        assertContains(assertNotNull(a.preview().previewHtml), "Hello")
        a.print().getOrThrow()
        assertContains(a.printed.single(), "Hello")
        Unit
    }

    @Test
    fun `a file the system cleared from the cache is downloaded again`() = runBlocking {
        a.importTemplate("<p>Hello</p>")
        a.sync()
        a.disk.clear()

        a.print().getOrThrow()
        a.online = false
        a.print().getOrThrow()

        assertEquals(2, a.printed.size)
    }

    @Test
    fun `a file that cannot be downloaded is reported and a later attempt works`() = runBlocking {
        a.importTemplate("<p>Hello</p>")
        a.sync()
        server.files.values.single().active = false

        // The template itself still arrives.
        assertIs<SyncResult.Success>(b.templateSync.pullFromServer())

        val failure = assertNotNull(b.print().exceptionOrNull()?.message)
        assertContains(failure, "The HTML file of this template is not available")
        assertEquals(failure, b.db.printJobDao().getById("J0")?.lastError)
        val state = b.preview()
        assertTrue(state.htmlFileUnavailable)
        assertNull(state.previewHtml)

        server.files.values.single().active = true
        b.print().getOrThrow()
        assertContains(b.printed.single(), "Hello")
        assertContains(assertNotNull(b.preview().previewHtml), "Hello")
        Unit
    }

    // ---- replacing the file ------------------------------------------------------------------------

    @Test
    fun `a replaced file is used by the other device after its next sync`() = runBlocking {
        a.importTemplate("<p>Old</p>")
        a.sync()
        b.sync()

        a.replaceTemplate("<p>New</p>")
        repeat(2) { a.sync() } // the second one deletes the old file
        b.sync()
        b.online = false
        b.print().getOrThrow()

        assertContains(b.printed.single(), "New")
        assertEquals(listOf(server.currentFileUid()), server.files.filterValues { it.active }.keys.toList())
    }

    @Test
    fun `the old file stays on the server until the template names the new one`() = runBlocking {
        a.importTemplate("<p>Old</p>")
        a.sync()

        server.refuseUploads = true
        a.replaceTemplate("<p>New</p>")
        repeat(2) { a.sync() }
        b.sync()
        b.print().getOrThrow()
        assertContains(b.printed.last(), "Old")

        // The new file arrives, but the template that names it does not.
        server.refuseUploads = false
        server.refuseTemplates = true
        repeat(2) { a.sync() }
        b.disk.clear()
        b.print().getOrThrow()
        assertContains(b.printed.last(), "Old")

        server.refuseTemplates = false
        repeat(2) { a.sync() }
        b.sync()
        b.print().getOrThrow()
        assertContains(b.printed.last(), "New")
        assertEquals(listOf(server.currentFileUid()), server.files.filterValues { it.active }.keys.toList())
    }

    @Test
    fun `picking a file previews it and leaving without saving changes nothing`() = runBlocking {
        a.importTemplate("<p>Old</p>")
        a.sync()
        val templateBefore = a.templates.getTemplate("T")
        val filesBefore = server.files.keys.toList()

        val editor = a.openEditor()
        editor.onHtmlFilePicked(picked("<p>New</p>"))
        editor.await { it.previewHtml?.contains("New") == true }
        a.sync()
        b.sync()

        assertEquals(templateBefore, a.templates.getTemplate("T"))
        assertEquals(filesBefore, server.files.filterValues { it.active }.keys.toList())
        a.print().getOrThrow()
        b.print().getOrThrow()
        assertContains(a.printed.single(), "Old")
        assertContains(b.printed.single(), "Old")
        Unit
    }

    @Test
    fun `a file with the same content keeps the template working on all devices`() = runBlocking {
        a.importTemplate("<p>Same</p>")
        a.sync()

        a.replaceTemplate("<p>Same</p>")
        a.sync()
        b.sync()

        b.print().getOrThrow()
        a.print().getOrThrow()
        assertContains(b.printed.single(), "Same")
        assertContains(a.printed.single(), "Same")
        Unit
    }

    @Test
    fun `content the server still has under another uid is stored under the new one too`() = runBlocking {
        a.importTemplate("<p>Old</p>")
        a.sync()
        server.store("LEFTOVER", "T", "<p>New</p>".encodeToByteArray())

        a.replaceTemplate("<p>New</p>")
        a.sync()
        b.sync()

        assertTrue(server.files.getValue(assertNotNull(server.currentFileUid())).active)
        b.print().getOrThrow()
        assertContains(b.printed.single(), "<p>New</p>")
        Unit
    }

    @Test
    fun `an editor opened before a sync does not bring the replaced file back`() = runBlocking {
        a.importTemplate("<p>Old</p>")
        a.sync()
        b.sync()
        val editor = b.openEditor()
        a.replaceTemplate("<p>New</p>")
        a.sync()
        b.sync()

        editor.updateName("Renamed")
        editor.saveAndWait()
        b.sync()
        a.sync()

        assertEquals("Renamed", a.templates.getTemplate("T")?.name)
        a.print().getOrThrow()
        assertContains(a.printed.single(), "New")
        Unit
    }

    @Test
    fun `a file that cannot be stored leaves the template as it was`() = runBlocking {
        a.importTemplate("<p>Old</p>")
        val before = a.templates.getTemplate("T")
        a.diskFull = true

        val editor = a.openEditor()
        editor.onHtmlFilePicked(picked("<p>New</p>"))
        editor.save()
        editor.await { it.saveFailed }

        assertEquals(before, a.templates.getTemplate("T"))
        a.print().getOrThrow()
        assertContains(a.printed.single(), "Old")
        Unit
    }

    // ---- a template waits for its file -------------------------------------------------------------

    @Test
    fun `a template waits for its file and does not hold up others`() = runBlocking {
        a.importTemplate("<p>Hello</p>")
        a.templates.save(blockTemplate)
        server.refuseUploads = true

        a.sync()

        assertEquals(setOf("BLOCKS"), server.templates.keys)
        assertTrue(a.templateSync.hasInterruptedPush())
    }

    @Test
    fun `the finished upload sends the waiting template`() = runBlocking {
        val states = a.db.syncStateDao()
        val service = CentralSyncService().apply {
            setDelegates { mapOf(SyncEntity.FILE to a.fileSync, SyncEntity.PRINT_TEMPLATE to a.templateSync) }
        }
        suspend fun eventually(condition: suspend () -> Boolean) = withTimeout(5_000) { while (!condition()) delay(10) }
        try {
            service.start(states)
            delay(300) // the check for interrupted pushes finds nothing: the template is imported later
            server.refuseUploads = true
            a.importTemplate("<p>Hello</p>")
            eventually { a.db.fileDao().getPendingUploads().singleOrNull()?.uploadStatus == "FAILED" }
            eventually { states.pendingPushRequest(SyncEntity.PRINT_TEMPLATE) == null }
            assertEquals(emptySet(), server.templates.keys)

            // Only the file is still marked as pending, so nothing but its upload can send the template.
            server.refuseUploads = false
            service.onConnectionRestored()
            eventually { !a.templateSync.hasInterruptedPush() }
        } finally {
            service.stop()
        }
        b.sync()
        b.print().getOrThrow()
        assertContains(b.printed.single(), "Hello")
        Unit
    }

    private companion object {
        val blockTemplate = Template(
            id = "BLOCKS", name = "Blocks", documentType = DocumentType.ORDER, printerClass = PrinterClass.THERMAL,
            paper = PaperSpec.THERMAL_80,
        )

        fun printingFileUid(templateJson: String) =
            Json.parseToJsonElement(templateJson).jsonObject["htmlFileUid"]?.jsonPrimitive?.contentOrNull

        suspend fun TemplateEditViewModel.await(condition: (TemplateEditUiState) -> Boolean) =
            withTimeout(5_000) { uiState.first(condition) }

        suspend fun TemplateEditViewModel.saveAndWait() = coroutineScope {
            val saved = async(start = CoroutineStart.UNDISPATCHED) { savedEvent.first() }
            save()
            withTimeout(5_000) { saved.await() }
        }

        fun picked(html: String) = FilePickerResult("Mine.html", "text/html", html.length.toLong(), html.encodeToByteArray())

        val invoice = object : PrintValueProvider {
            override val documentType = DocumentType.INVOICE
            override suspend fun standardValues(documentId: String) = emptyMap<String, FieldValue>()
            override suspend fun customValues(documentId: String) = emptyMap<String, String>()
        }
    }
}
