package com.ampairs.printing

import com.ampairs.auth.api.TokenRepository
import com.ampairs.common.config.ConfigurationManager
import com.ampairs.file.data.api.FileApiServiceImpl
import com.ampairs.sync.unused
import com.sun.net.httpserver.HttpServer
import io.ktor.client.engine.okhttp.OkHttp
import java.net.InetSocketAddress
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** The download of a stored file over real HTTP: the server answers with the bare file. */
class FileDownloadTest {
    private val requests = mutableListOf<Pair<String, String?>>() // path, workspace
    private var status = 200
    private var body = "<p>Hello</p>"
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange ->
            requests += exchange.requestURI.path to exchange.requestHeaders.getFirst("X-Workspace-ID")
            val bytes = body.encodeToByteArray()
            exchange.responseHeaders.add("Content-Type", "text/html")
            exchange.sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        start()
    }
    private val tokens = object : TokenRepository by unused() {
        override fun getAccessToken() = "token"
        override fun getRefreshToken() = "refresh"
        override fun getWorkspaceIdSync() = "W"
    }
    private val api = FileApiServiceImpl(OkHttp.create(), tokens)

    init {
        ConfigurationManager.updateConfig(
            ConfigurationManager.current.copy(apiBaseUrl = "http://127.0.0.1:${server.address.port}")
        )
    }

    @AfterTest
    fun stop() {
        server.stop(0)
        ConfigurationManager.resetToDefault()
    }

    @Test
    fun `the file is downloaded by its uid from the current workspace`() = runBlocking {
        assertEquals("<p>Hello</p>", api.download("F").getOrThrow().decodeToString())
        assertEquals(listOf<Pair<String, String?>>("/api/file/v1/images/F/download" to "W"), requests)
    }

    @Test
    fun `a missing or empty file is a failure and not content`() = runBlocking {
        status = 404
        assertTrue(api.download("F").isFailure)

        status = 200
        body = ""
        assertTrue(api.download("F").isFailure)
    }
}
