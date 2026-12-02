package com.nexora.backend

import com.fasterxml.jackson.databind.ObjectMapper
import com.nexora.backend.adapter.http.ktor.nexoraSaasModule
import com.nexora.backend.application.auth.AccessTokenVerifier
import com.nexora.backend.application.auth.TokenRejectionReason
import com.nexora.backend.application.auth.TokenVerificationResult
import com.nexora.backend.application.media.MediaStorageUnavailableException
import com.nexora.backend.application.media.MediaTarget
import com.nexora.backend.application.media.PrivateMedia
import com.nexora.backend.application.media.PrivateMediaRepository
import com.nexora.backend.application.media.PrivateMediaService
import com.nexora.backend.application.media.PrivateObjectStore
import com.nexora.backend.application.multitenant.ResourceNotFoundException
import com.nexora.backend.application.persistence.TransactionalSession
import com.nexora.backend.bootstrap.AppConfig
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.net.URI
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PrivateMediaRoutesTest {
    private val lesson = UUID.randomUUID()
    private val trainer = principal()
    private val student = principal()
    private val outsider = principal()
    private val readers = mutableSetOf(trainer, student)
    private val mapper = ObjectMapper()
    private val mediaPath = "/api/v1/media/lesson/$lesson"
    private val pdf = "%PDF-1.7".toByteArray()
    private val store = RecordingStore()
    private val metadata = MediaMetadata()
    private var scanClean = true

    @Test
    fun `trainer uploads and only a current reader can request a short signed URL`() = testApplication {
        app()
        val deniedUpload = client.post(mediaPath) {
            bearerAuth("student")
            contentType(ContentType.Application.Pdf)
            setBody(pdf)
        }
        assertEquals(HttpStatusCode.NotFound, deniedUpload.status)
        assertTrue(store.uploads.isEmpty())

        val uploaded = client.post(mediaPath) {
            bearerAuth("trainer")
            contentType(ContentType.Application.Pdf)
            setBody(pdf)
        }
        assertEquals(HttpStatusCode.Created, uploaded.status)
        val id = mapper.readTree(uploaded.bodyAsText())["id"].asText()
        assertEquals(listOf(UUID.fromString(id)), store.uploads)
        val downloadPath = "/api/v1/media/$id/download"
        assertEquals(HttpStatusCode.NotFound, client.post(downloadPath) { bearerAuth("outsider") }.status)
        assertEquals(0, store.signs)
        val link = client.post(downloadPath) { bearerAuth("student") }
        assertEquals(HttpStatusCode.OK, link.status)
        assertEquals("no-store", link.headers[HttpHeaders.CacheControl])
        assertEquals(60, mapper.readTree(link.bodyAsText())["expiresIn"].asInt())
        readers.remove(student)
        assertEquals(HttpStatusCode.NotFound, client.post(downloadPath) { bearerAuth("student") }.status)
        assertEquals(1, store.signs)
    }

    @Test
    fun `invalid or oversized bytes and failed storage never lead to visible attachments`() = testApplication {
        app()
        assertEquals(HttpStatusCode.Unauthorized, client.get(mediaPath).status)
        val invalid = client.post(mediaPath) {
            bearerAuth("trainer")
            contentType(ContentType.Application.Pdf)
            setBody("not a PDF".toByteArray())
        }
        assertEquals(HttpStatusCode.BadRequest, invalid.status)
        val oversized = client.post(mediaPath) {
            bearerAuth("trainer")
            contentType(ContentType.Application.Pdf)
            setBody(ByteArray(PrivateMediaService.MAX_BYTES + 1))
        }
        assertEquals(HttpStatusCode.PayloadTooLarge, oversized.status)
        assertTrue(store.uploads.isEmpty())

        scanClean = false
        val flagged = client.post(mediaPath) {
            bearerAuth("trainer")
            contentType(ContentType.Application.Pdf)
            setBody(pdf)
        }
        assertEquals(HttpStatusCode.BadRequest, flagged.status)
        assertTrue(store.uploads.isEmpty())
        assertEquals(0, metadata.pendingCount)

        scanClean = true
        store.failing = true
        val failure = client.post(mediaPath) {
            bearerAuth("trainer")
            contentType(ContentType.Application.Pdf)
            setBody(pdf)
        }
        assertEquals(HttpStatusCode.ServiceUnavailable, failure.status)
        val listed = client.get(mediaPath) { bearerAuth("student") }
        assertEquals(0, mapper.readTree(listed.bodyAsText())["items"].size())
    }

    private fun ApplicationTestBuilder.app() = application {
        val tokens = mapOf("trainer" to trainer, "student" to student, "outsider" to outsider)
        val verifier = AccessTokenVerifier { token ->
            tokens[token]?.let { TokenVerificationResult.Valid(it) }
                ?: TokenVerificationResult.Invalid(TokenRejectionReason.INVALID_SIGNATURE)
        }
        nexoraSaasModule(
            AppConfig.fromEnv(emptyMap()), accessTokenVerifier = verifier,
            privateMediaService = PrivateMediaService(InMemoryLearningStore().transactions, metadata, store) { scanClean },
        )
    }

    private inner class MediaMetadata : PrivateMediaRepository {
        private val reserved = mutableMapOf<UUID, PrivateMedia>()
        private val visible = mutableMapOf<UUID, PrivateMedia>()
        val pendingCount get() = reserved.size

        override fun reserve(session: TransactionalSession, target: MediaTarget, media: PrivateMedia) {
            if (session.principal != trainer || target.id != lesson) {
                throw ResourceNotFoundException("media_target_not_found", "Attachment target not found")
            }
            reserved[media.id] = media
        }

        override fun publish(session: TransactionalSession, id: UUID): Boolean {
            visible[id] = reserved.remove(id) ?: return false
            return true
        }

        override fun releaseUnstored(session: TransactionalSession, id: UUID) {
            reserved.remove(id)
        }

        override fun list(session: TransactionalSession, target: MediaTarget): List<PrivateMedia> =
            if (session.principal in readers && target.id == lesson) visible.values.toList() else emptyList()

        override fun findVisible(session: TransactionalSession, id: UUID): PrivateMedia? =
            visible[id].takeIf { session.principal in readers }
    }

    private class RecordingStore : PrivateObjectStore {
        val uploads = mutableListOf<UUID>()
        var signs = 0
        var failing = false

        override suspend fun put(id: UUID, contentType: String, bytes: ByteArray) {
            uploads += id
            if (failing) throw MediaStorageUnavailableException()
        }

        override suspend fun sign(id: UUID, ttlSeconds: Int): URI {
            assertEquals(60, ttlSeconds)
            signs++
            return URI.create("https://storage.example.test/object/$id")
        }
    }

    private fun principal() = AuthenticatedPrincipal(
        userId = UUID.randomUUID(),
        issuer = "https://auth.example.test",
        audience = "authenticated",
        expiresAt = Instant.parse("2030-01-01T00:00:00Z"),
    )
}
