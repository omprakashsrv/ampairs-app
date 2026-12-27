package com.ampairs.file

import com.ampairs.auth.api.TokenRepository
import com.ampairs.common.config.ConfigurationManager
import com.ampairs.file.api.FileEntityType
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

/** Over real HTTP: a request that did not get through must not look like an empty list or a done delete. */
class FileApiFailureTest {
    private var status = 200
    private var body = ""
    private val requests = mutableListOf<String>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange ->
            requests += "${exchange.requestMethod} ${exchange.requestURI.path}"
            val bytes = body.encodeToByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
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

    private suspend fun photos() = api.getImages(FileEntityType.BRAND, "B", null)

    @Test
    fun `the list is read and an empty one is no failure`() = runBlocking {
        body = """{"success":true,"data":{"images":[{"uid":"F"}],"total_count":1}}"""
        assertEquals(listOf("F"), photos().getOrThrow().images.map { it.uid })

        body = """{"success":true,"data":{"images":[],"total_count":0}}"""
        assertEquals(emptyList(), photos().getOrThrow().images)
    }

    @Test
    fun `a list that could not be loaded is a failure`() = runBlocking {
        status = 500
        body = """{"success":false,"error":{"code":"X","message":"broken"}}"""
        assertTrue(photos().isFailure)

        server.stop(0)
        assertTrue(photos().isFailure)
    }

    @Test
    fun `a delete is done when the server did it or no longer has the file`() = runBlocking {
        status = 204
        assertTrue(api.deleteImage("F").isSuccess)
        assertEquals(listOf("DELETE /api/file/v1/images/F"), requests)

        status = 404
        assertTrue(api.deleteImage("F").isSuccess)
    }

    @Test
    fun `a delete that did not reach the server is a failure`() = runBlocking {
        status = 500
        assertTrue(api.deleteImage("F").isFailure)

        server.stop(0)
        assertTrue(api.deleteImage("F").isFailure)
    }
}
