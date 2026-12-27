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
import com.ampairs.printing.ui.TemplateEditViewModel
import com.ampairs.sync.pageOf
import com.ampairs.sync.unused
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** An imported HTML template on two devices of one workspace, with the real repositories and sync delegates. */
class HtmlTemplateOnOtherDevicesTest {

    private class Server {
        val templates = linkedMapOf<String, TemplateDto>()
        val files = linkedMapOf<String, Pair<String, ByteArray>>() // uid -> (template id, content)
    }

    private class Device(private val server: Server) {
        val db = Room.inMemoryDatabaseBuilder<AmpairsWorkspaceDatabase>().setDriver(BundledSQLiteDriver()).build()
        private val disk = mutableMapOf<String, ByteArray>()
        val printed = mutableListOf<String>()

        private val fileManager = object : FileManager by unused() {
            override suspend fun saveToCache(fileId: String, imageData: ByteArray, fileName: String) =
                "/$fileId".also { disk[it] = imageData }
            override suspend fun readFile(filePath: String) = disk[filePath] ?: error("File not found: $filePath")
        }
        private val fileApi = object : FileApiService by unused() {
            override suspend fun upload(
                entityType: FileEntityType, entityUid: String, localUid: String, fileName: String,
                contentType: String, imageData: ByteArray, isPrimary: Boolean,
            ): Result<EntityImageApiModel> {
                server.files[localUid] = entityUid to imageData
                return Result.success(EntityImageApiModel(uid = localUid, imageUrl = "https://files/$localUid"))
            }
        }
        private val templateApi = object : TemplateApi {
            override suspend fun getTemplatesSync(lastSync: String, page: Int, size: Int, sortBy: String, sortDir: String) =
                pageOf(listOf(server.templates.values.toList()), page)
            override suspend fun pushTemplates(templates: List<TemplateDto>) =
                templates.onEach { server.templates[it.id] = it }
        }

        val files = FileRepositoryImpl(db.fileDao(), fileApi, fileManager, db.syncStateDao())
        val templates = TemplateRepository(db.printTemplateDao(), db.syncStateDao())
        private val fileSync = FileSyncDelegate(db.fileDao(), fileApi, fileManager)
        private val templateSync = TemplateSyncDelegate(templateApi, db.printTemplateDao())
        private val transport = object : PrinterTransport by unused() {
            override suspend fun open(profile: PrinterProfile) = Result.success(Unit)
            override suspend fun send(output: RenderedOutput): Result<Unit> {
                printed += (output as RenderedOutput.Markup).html
                return Result.success(Unit)
            }
            override suspend fun close() = Unit
        }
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

        suspend fun sync() {
            fileSync.pushPendingToServer()
            templateSync.pushPendingToServer()
            templateSync.pullFromServer()
        }

        fun openEditor() = TemplateEditViewModel("T", templates, files)

        suspend fun print() = run {
            printers.savePrinter(
                PrinterProfile("P", "Page", PrinterClass.PAGE, ConnectionType.OS_PRINT, paper = PaperSpec.Page())
            )
            coordinator.print(invoice, "I", idempotencyKey = "J${printed.size}")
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

        val state = withTimeout(5_000) { b.openEditor().uiState.first { it.previewHtml != null } }

        assertContains(assertNotNull(state.previewHtml), "Hello")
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

    private companion object {
        fun picked(html: String) = FilePickerResult("Mine.html", "text/html", html.length.toLong(), html.encodeToByteArray())

        val invoice = object : PrintValueProvider {
            override val documentType = DocumentType.INVOICE
            override suspend fun standardValues(documentId: String) = emptyMap<String, FieldValue>()
            override suspend fun customValues(documentId: String) = emptyMap<String, String>()
        }
    }
}
