package com.nexora.backend

import com.nexora.backend.adapter.storage.ClamAvMediaScanner
import com.nexora.backend.adapter.storage.SupabasePrivateObjectStore
import com.nexora.backend.application.media.MediaStorageUnavailableException
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import java.io.DataInputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URI
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PrivateStorageAdaptersTest {
    @Test
    fun `storage upload disables upsert and the signer rejects a returned external URL`(): Unit = runBlocking {
        val id = UUID.randomUUID()
        val data = "%PDF-1.7".toByteArray()
        val bucket = "nexora-private"
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var upload: ByteArray? = null
        var uploadUpsert: String? = null
        var signBody: String? = null
        var signedPath = "/object/sign/$bucket/$id?token=example"
        server.createContext("/storage/v1/object/$bucket/$id") { exchange ->
            exchange.use {
                uploadUpsert = it.requestHeaders.getFirst("x-upsert")
                upload = it.requestBody.readAllBytes()
                it.sendResponseHeaders(201, -1)
            }
        }
        server.createContext("/storage/v1/object/sign/$bucket/$id") { exchange ->
            exchange.use {
                signBody = it.requestBody.readAllBytes().decodeToString()
                val response = """{"signedURL":"$signedPath"}""".toByteArray()
                it.sendResponseHeaders(200, response.size.toLong())
                it.responseBody.write(response)
            }
        }
        server.start()
        try {
            val origin = URI.create("http://127.0.0.1:${server.address.port}")
            val store = SupabasePrivateObjectStore(origin, bucket, "sb_secret_test")
            store.put(id, "application/pdf", data)
            assertContentEquals(data, upload)
            assertEquals("false", uploadUpsert)
            assertEquals(URI.create("$origin/storage/v1$signedPath"), store.sign(id, 60))
            assertEquals("""{"expiresIn":60}""", signBody)
            signedPath = "https://example.test/object/sign/$bucket/$id?token=example"
            assertFailsWith<MediaStorageUnavailableException> { store.sign(id, 60) }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `scanner accepts a clean verdict and fails closed on unknown replies`(): Unit = runBlocking {
        assertTrue(scan("stream: OK"))
        assertFalse(scan("stream: Test verdict FOUND"))
        assertFailsWith<MediaStorageUnavailableException> { scan("stream: unavailable ERROR") }
    }

    private suspend fun scan(verdict: String): Boolean = kotlinx.coroutines.coroutineScope {
        ServerSocket().use { listener ->
            listener.bind(InetSocketAddress("127.0.0.1", 0))
            listener.soTimeout = 5_000
            val bytes = byteArrayOf(1, 2, 3)
            val reply = async(Dispatchers.IO) {
                listener.accept().use { socket ->
                    socket.soTimeout = 5_000
                    val input = DataInputStream(socket.getInputStream())
                    assertEquals("zINSTREAM\u0000", input.readNBytes(10).decodeToString())
                    assertContentEquals(bytes, input.readNBytes(input.readInt()))
                    assertEquals(0, input.readInt())
                    socket.getOutputStream().write((verdict + "\u0000").toByteArray())
                }
            }
            try {
                ClamAvMediaScanner(listener.localPort).isClean(bytes)
            } finally {
                reply.await()
            }
        }
    }
}
