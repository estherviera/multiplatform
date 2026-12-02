package com.nexora.backend.adapter.http.ktor

import com.nexora.backend.application.media.MediaScope
import com.nexora.backend.application.media.MediaStorageUnavailableException
import com.nexora.backend.application.media.MediaTarget
import com.nexora.backend.application.media.PrivateMediaService
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.request.contentLength
import io.ktor.server.request.contentType
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.utils.io.readAvailable
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.sync.Semaphore

internal fun Route.registerPrivateMediaRoutes(service: PrivateMediaService?) {
    val uploads = Semaphore(4)
    authenticate(NEXORA_JWT_AUTH) {
        post("/api/v1/media/{scope}/{targetId}") {
            val media = service ?: throw persistenceUnavailable()
            val actor = call.requireVerifiedPrincipal()
            val target = call.mediaTarget()
            if (!uploads.tryAcquire()) throw ServiceUnavailableApiException("media_busy", "Too many uploads in progress")
            try {
                val type = call.request.contentType().withoutParameters().toString()
                val uploaded = withStorage { media.upload(actor, target, type, call.receiveMediaBytes()) }
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.respond(HttpStatusCode.Created, uploaded)
            } finally {
                uploads.release()
            }
        }
        get("/api/v1/media/{scope}/{targetId}") {
            val media = service ?: throw persistenceUnavailable()
            call.response.header(HttpHeaders.CacheControl, "no-store")
            call.respond(mapOf("items" to media.list(call.requireVerifiedPrincipal(), call.mediaTarget())))
        }
        post("/api/v1/media/{mediaId}/download") {
            val media = service ?: throw persistenceUnavailable()
            val id = call.parseCanonicalUuidParam("mediaId")
            val url = withStorage { media.download(call.requireVerifiedPrincipal(), id) }
            call.response.header(HttpHeaders.CacheControl, "no-store")
            call.respond(mapOf("url" to url.toString(), "expiresIn" to PrivateMediaService.LINK_TTL_SECONDS))
        }
    }
}

private fun ApplicationCall.mediaTarget(): MediaTarget {
    val scope = MediaScope.entries.firstOrNull { it.wireName == parameters["scope"] }
        ?: throw BadRequestApiException("invalid_media_scope", "Invalid attachment scope")
    val rawSequence = request.queryParameters["sequence"]
    val sequence = if (scope == MediaScope.MESSAGE) {
        rawSequence?.toIntOrNull()?.takeIf { it > 0 }
            ?: throw BadRequestApiException("invalid_message_sequence", "A message sequence is required")
    } else {
        if (rawSequence != null) throw BadRequestApiException("invalid_message_sequence", "Unexpected message sequence")
        0
    }
    return MediaTarget(scope, parseCanonicalUuidParam("targetId"), sequence)
}

private suspend fun ApplicationCall.receiveMediaBytes(): ByteArray {
    val limit = PrivateMediaService.MAX_BYTES
    if (request.contentLength()?.let { it > limit } == true) throw PayloadTooLargeApiException()
    val channel = receiveChannel()
    val bytes = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (!channel.isClosedForRead) {
        val read = channel.readAvailable(buffer, 0, buffer.size)
        if (read < 0) break
        if (bytes.size() + read > limit) throw PayloadTooLargeApiException()
        bytes.write(buffer, 0, read)
    }
    return bytes.toByteArray()
}

private suspend fun <T> withStorage(block: suspend () -> T): T = try {
    block()
} catch (_: MediaStorageUnavailableException) {
    throw ServiceUnavailableApiException("media_storage_unavailable", "Private media storage is unavailable")
}
