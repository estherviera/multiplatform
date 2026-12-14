package com.nexora.backend.adapter.http.ktor

import com.nexora.backend.application.companymedia.CompanyResource
import com.nexora.backend.application.companymedia.CompanyResourceService
import com.nexora.backend.application.companymedia.CompanyVideo
import com.nexora.backend.application.companymedia.CompanyVideoService
import com.nexora.backend.application.companymedia.MediaSource
import com.nexora.backend.application.companymedia.MediaTooLargeException
import com.nexora.backend.application.companymedia.VideoUploadCommand
import com.nexora.backend.application.media.MediaStorageUnavailableException
import com.nexora.backend.application.media.PrivateMediaService
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.plugins.callid.callId
import io.ktor.server.request.contentLength
import io.ktor.server.request.contentType
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.utils.io.readAvailable
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext

private data class ResourceLinkRequest(val title: String? = null, val url: String? = null)
private data class ResourceUpdateRequest(val title: String? = null, val url: String? = null)

/**
 * Company videos and resource library (V28). Upload bodies are raw bytes: `video/mp4` for videos (metadata
 * in query parameters, `Content-Length` required) and `application/pdf`, `image/png` or `image/jpeg` for
 * resource files. Signed Storage URLs are short-lived and never cached.
 */
internal fun Route.registerCompanyMediaRoutes(videos: CompanyVideoService?, resources: CompanyResourceService?) {
    val videoUploads = Semaphore(2)
    val fileUploads = Semaphore(4)
    authenticate(NEXORA_JWT_AUTH) {
        get("/api/v1/companies/{companyId}/videos") {
            val service = videos ?: throw mediaUnavailable()
            val page = service.list(call.requireVerifiedPrincipal(), call.parseCanonicalUuidParam("companyId"), call.parsePageRequest())
            call.noStore()
            call.respond(PagedResponse(page.items.map(::videoBody), page.limit, page.offset, page.hasMore))
        }

        post("/api/v1/companies/{companyId}/videos") {
            val service = videos ?: throw mediaUnavailable()
            val principal = call.requireVerifiedPrincipal()
            val companyId = call.parseCanonicalUuidParam("companyId")
            if (call.request.contentType().withoutParameters() != ContentType("video", "mp4")) {
                throw UnsupportedMediaTypeApiException("unsupported_media_type", "Videos must be uploaded as video/mp4")
            }
            val declared = call.request.contentLength()
                ?: throw ApiLengthRequiredException()
            if (declared > service.config.maxBytes) throw PayloadTooLargeApiException()
            val query = call.request.queryParameters
            val uploadKey = query["uploadKey"]?.let { raw ->
                runCatching { UUID.fromString(raw) }.getOrNull()?.takeIf { it.toString().equals(raw, ignoreCase = true) }
            } ?: throw BadRequestApiException("invalid_upload_key", "uploadKey must be a UUID")
            val title = query["title"] ?: throw BadRequestApiException("invalid_title", "title is required")
            if (!videoUploads.tryAcquire()) throw ServiceUnavailableApiException("media_busy", "Too many uploads in progress")
            try {
                val channel = call.receiveChannel()
                val source = MediaSource { out, limit ->
                    var total = 0L
                    val buffer = ByteArray(64 * 1024)
                    while (!channel.isClosedForRead) {
                        val read = channel.readAvailable(buffer, 0, buffer.size)
                        if (read < 0) break
                        if (read == 0) continue
                        total += read
                        if (total > limit) throw MediaTooLargeException()
                        withContext(Dispatchers.IO) { out.write(buffer, 0, read) }
                    }
                    total
                }
                val result = mediaCall {
                    service.upload(principal, VideoUploadCommand(companyId, uploadKey, title, query["description"], declared), source, call.callId)
                }
                call.noStore()
                if (result.replayed) call.response.header("X-Idempotency-Replayed", "true")
                call.respond(if (result.replayed) HttpStatusCode.OK else HttpStatusCode.Created, videoBody(result.video))
            } finally {
                videoUploads.release()
            }
        }

        get("/api/v1/companies/{companyId}/videos/{videoId}/playback") {
            val service = videos ?: throw mediaUnavailable()
            val videoId = call.parseCanonicalUuidParam("videoId", "invalid_video_id", "Invalid video identifier")
            val playback = mediaCall { service.playback(call.requireVerifiedPrincipal(), call.parseCanonicalUuidParam("companyId"), videoId) }
            call.noStore()
            call.respond(mapOf("url" to playback.url.toString(), "expiresIn" to playback.expiresInSeconds))
        }

        delete("/api/v1/companies/{companyId}/videos/{videoId}") {
            val service = videos ?: throw mediaUnavailable()
            val videoId = call.parseCanonicalUuidParam("videoId", "invalid_video_id", "Invalid video identifier")
            mediaCall { service.delete(call.requireVerifiedPrincipal(), call.parseCanonicalUuidParam("companyId"), videoId, call.callId) }
            call.respond(HttpStatusCode.NoContent)
        }

        get("/api/v1/companies/{companyId}/storage-usage") {
            val service = videos ?: throw mediaUnavailable()
            val usage = service.usage(call.requireVerifiedPrincipal(), call.parseCanonicalUuidParam("companyId"))
            call.noStore()
            call.respond(mapOf(
                "companyBytes" to usage.companyBytes,
                "projectBytes" to usage.projectBytes,
                "quotaBytes" to service.config.quotaBytes,
                "remainingBytes" to maxOf(0L, service.config.quotaBytes - usage.projectBytes),
                "videoMaxBytes" to service.config.maxBytes,
                "fileMaxBytes" to PrivateMediaService.MAX_BYTES,
            ))
        }

        get("/api/v1/companies/{companyId}/resources") {
            val service = resources ?: throw mediaUnavailable()
            val page = service.list(call.requireVerifiedPrincipal(), call.parseCanonicalUuidParam("companyId"), call.parsePageRequest())
            call.noStore()
            call.respond(PagedResponse(page.items.map(::resourceBody), page.limit, page.offset, page.hasMore))
        }

        post("/api/v1/companies/{companyId}/resources") {
            val service = resources ?: throw mediaUnavailable()
            val companyId = call.parseCanonicalUuidParam("companyId")
            val request = call.receiveBoundedJson(ResourceLinkRequest::class.java)
            val created = service.createLink(
                call.requireVerifiedPrincipal(), companyId,
                request.title ?: throw BadRequestApiException("invalid_title", "title is required"),
                request.url ?: throw BadRequestApiException("invalid_url", "url is required"),
                call.callId,
            )
            call.noStore()
            call.respond(HttpStatusCode.Created, resourceBody(created))
        }

        post("/api/v1/companies/{companyId}/resources/files") {
            val service = resources ?: throw mediaUnavailable()
            val principal = call.requireVerifiedPrincipal()
            val companyId = call.parseCanonicalUuidParam("companyId")
            val title = call.request.queryParameters["title"] ?: throw BadRequestApiException("invalid_title", "title is required")
            val type = call.request.contentType().withoutParameters().toString().lowercase(Locale.ROOT)
            if (type !in setOf("application/pdf", "image/png", "image/jpeg")) {
                throw UnsupportedMediaTypeApiException("unsupported_media_type", "Resources must be PDF, PNG or JPEG")
            }
            if (!fileUploads.tryAcquire()) throw ServiceUnavailableApiException("media_busy", "Too many uploads in progress")
            try {
                val bytes = call.receiveLimitedBytes(PrivateMediaService.MAX_BYTES)
                val created = mediaCall { service.uploadFile(principal, companyId, title, type, bytes, call.callId) }
                call.noStore()
                call.respond(HttpStatusCode.Created, resourceBody(created))
            } finally {
                fileUploads.release()
            }
        }

        patch("/api/v1/companies/{companyId}/resources/{resourceId}") {
            val service = resources ?: throw mediaUnavailable()
            val companyId = call.parseCanonicalUuidParam("companyId")
            val resourceId = call.parseCanonicalUuidParam("resourceId", "invalid_resource_id", "Invalid resource identifier")
            val request = call.receiveBoundedJson(ResourceUpdateRequest::class.java)
            val updated = service.update(call.requireVerifiedPrincipal(), companyId, resourceId, request.title, request.url, call.callId)
            call.noStore()
            call.respond(resourceBody(updated))
        }

        delete("/api/v1/companies/{companyId}/resources/{resourceId}") {
            val service = resources ?: throw mediaUnavailable()
            val resourceId = call.parseCanonicalUuidParam("resourceId", "invalid_resource_id", "Invalid resource identifier")
            mediaCall { service.delete(call.requireVerifiedPrincipal(), call.parseCanonicalUuidParam("companyId"), resourceId, call.callId) }
            call.respond(HttpStatusCode.NoContent)
        }

        post("/api/v1/companies/{companyId}/resources/{resourceId}/open") {
            val service = resources ?: throw mediaUnavailable()
            val resourceId = call.parseCanonicalUuidParam("resourceId", "invalid_resource_id", "Invalid resource identifier")
            val link = mediaCall { service.open(call.requireVerifiedPrincipal(), call.parseCanonicalUuidParam("companyId"), resourceId) }
            call.noStore()
            call.respond(buildMap {
                put("url", link.url.toString())
                link.expiresInSeconds?.let { put("expiresIn", it) }
            })
        }
    }
}

private fun videoBody(video: CompanyVideo): Map<String, Any?> = mapOf(
    "id" to video.id,
    "companyId" to video.companyId,
    "authorId" to video.authorId,
    "uploadKey" to video.uploadKey,
    "title" to video.title,
    "description" to video.description,
    "contentType" to CompanyVideoService.VIDEO_MP4,
    "sizeBytes" to video.sizeBytes,
    "status" to video.status.name.lowercase(Locale.ROOT),
    "failureReason" to video.failureReason,
    "createdAt" to video.createdAt,
    "publishedAt" to video.publishedAt,
)

private fun resourceBody(resource: CompanyResource): Map<String, Any?> = mapOf(
    "id" to resource.id,
    "companyId" to resource.companyId,
    "authorId" to resource.authorId,
    "title" to resource.title,
    "kind" to resource.kind.name.lowercase(Locale.ROOT),
    "url" to resource.url,
    "contentType" to resource.contentType,
    "sizeBytes" to resource.sizeBytes,
    "createdAt" to resource.createdAt,
    "updatedAt" to resource.updatedAt,
)

private fun ApplicationCall.noStore() = response.header(HttpHeaders.CacheControl, "no-store")

private fun mediaUnavailable() = ServiceUnavailableApiException("media_storage_unavailable", "Private media storage is unavailable")

private suspend fun <T> mediaCall(block: suspend () -> T): T = try {
    block()
} catch (_: MediaStorageUnavailableException) {
    throw mediaUnavailable()
} catch (_: MediaTooLargeException) {
    throw PayloadTooLargeApiException()
}

private suspend fun ApplicationCall.receiveLimitedBytes(limit: Int): ByteArray {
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
