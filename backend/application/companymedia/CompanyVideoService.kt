package com.nexora.backend.application.companymedia

import com.nexora.backend.application.media.MediaStorageUnavailableException
import com.nexora.backend.application.multitenant.DomainConflictException
import com.nexora.backend.application.multitenant.DomainValidationException
import com.nexora.backend.application.multitenant.ForbiddenOperationException
import com.nexora.backend.application.multitenant.ResourceNotFoundException
import com.nexora.backend.application.multitenant.ValidationViolation
import com.nexora.backend.application.persistence.TransactionManager
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.multitenant.PageRequest
import com.nexora.backend.domain.multitenant.PagedResult
import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory

data class VideoUploadCommand(
    val companyId: UUID,
    val uploadKey: UUID,
    val title: String,
    val description: String?,
    val declaredSize: Long,
)

/** [replayed] is true when the same upload key already had a published video and nothing was uploaded. */
data class VideoUploadResult(val video: CompanyVideo, val replayed: Boolean)

data class VideoPlayback(val url: URI, val expiresInSeconds: Int)

/**
 * Company videos (V28). Active `company_admin` or `trainer` members upload MP4 files up to
 * [CompanyVideoConfig.maxBytes]; the body goes to a bounded temporary file, is scanned with ClamAV and only
 * then stored in a private Storage bucket and marked `published`. An upload key makes retries idempotent:
 * a published video is returned as is, a failed or abandoned attempt restarts from scratch on the same row,
 * and a live attempt (lease renewed by a heartbeat) answers 409. Playback uses short-lived signed URLs
 * for active members only. There is no byte-range resume.
 */
class CompanyVideoService(
    private val transactions: TransactionManager,
    private val repository: CompanyMediaRepository,
    private val store: CompanyObjectStore,
    private val scanner: MediaFileScanner,
    val config: CompanyVideoConfig = CompanyVideoConfig(),
) {
    private val logger = LoggerFactory.getLogger(CompanyVideoService::class.java)

    suspend fun upload(
        principal: AuthenticatedPrincipal,
        command: VideoUploadCommand,
        source: MediaSource,
        correlationId: String? = null,
    ): VideoUploadResult {
        val title = command.title.trim()
        val description = command.description?.trim()?.takeIf { it.isNotEmpty() }
        validateMetadata(title, description)
        if (command.declaredSize < 1) throw DomainValidationException(listOf(ValidationViolation("file", "must not be empty")))
        if (command.declaredSize > config.maxBytes) throw MediaTooLargeException()

        val start = transactions.inAuthenticatedTransaction(principal) { session ->
            repository.setCorrelationId(session, correlationId)
            repository.beginVideoUpload(
                session, command.companyId, UUID.randomUUID(), command.uploadKey, title, description,
                command.declaredSize, config.leaseSeconds, config.quotaBytes,
            )
        }
        when (start.outcome) {
            "published" -> return VideoUploadResult(requireVideo(principal, command.companyId, start.videoId!!), replayed = true)
            "created", "restarted" -> Unit
            "in_progress" -> throw DomainConflictException("video_upload_in_progress", "Another upload with this key is in progress")
            "key_conflict" -> throw DomainConflictException("upload_key_conflict", "This upload key belongs to another upload")
            "quota" -> throw DomainConflictException("storage_quota_exceeded", "Storage quota exceeded")
            "forbidden" -> throw ForbiddenOperationException("media_manager_required", "Only company administrators or trainers can upload videos")
            else -> throw ResourceNotFoundException("company_not_found", "Company not found")
        }
        val videoId = requireNotNull(start.videoId)
        val attempt = requireNotNull(start.attempt)
        start.previousPath?.let { deleteQuietly(it) }

        val temp = createTempFile()
        try {
            return coroutineScope {
                var phase = VideoStatus.UPLOADING
                val heartbeat = launch {
                    while (true) {
                        delay(config.heartbeatMillis)
                        runCatching { advance(principal, videoId, attempt, phase) }
                            .onFailure { logger.warn("Video upload lease renewal failed for {}", videoId) }
                    }
                }
                try {
                    val received = withContext(Dispatchers.IO) {
                        Files.newOutputStream(temp).use { out -> source.copyTo(out, minOf(command.declaredSize, config.maxBytes)) }
                    }
                    if (received != command.declaredSize) {
                        throw DomainValidationException(listOf(ValidationViolation("file", "size does not match Content-Length")))
                    }
                    if (!isMp4(temp)) throw DomainValidationException(listOf(ValidationViolation("file", "must be an MP4 video")))
                    phase = VideoStatus.SCANNING
                    advance(principal, videoId, attempt, VideoStatus.SCANNING)
                    if (!scanner.isCleanFile(temp)) {
                        fail(principal, videoId, attempt, "failed_scan")
                        throw DomainValidationException(listOf(ValidationViolation("file", "failed safety scan")))
                    }
                    val path = "companies/${command.companyId}/videos/$videoId/$attempt.mp4"
                    store.putFile(path, VIDEO_MP4, temp, received)
                    val published = transactions.inAuthenticatedTransaction(principal) { session ->
                        repository.setCorrelationId(session, correlationId)
                        repository.advanceVideoUpload(session, videoId, attempt, VideoStatus.PUBLISHED, path, null, config.leaseSeconds)
                    }
                    if (!published) {
                        deleteQuietly(path)
                        throw DomainConflictException("video_upload_superseded", "This upload was superseded or is no longer allowed")
                    }
                    VideoUploadResult(requireVideo(principal, command.companyId, videoId), replayed = false)
                } finally {
                    heartbeat.cancel()
                }
            }
        } catch (failure: Throwable) {
            val reason = when (failure) {
                is MediaTooLargeException -> "too_large"
                is DomainValidationException -> "invalid_file"
                is MediaStorageUnavailableException -> "storage_unavailable"
                is DomainConflictException -> null
                is IOException -> "interrupted"
                else -> "interrupted"
            }
            if (reason != null) fail(principal, videoId, attempt, reason)
            throw failure
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { runCatching { Files.deleteIfExists(temp) } }
        }
    }

    suspend fun list(principal: AuthenticatedPrincipal, companyId: UUID, page: PageRequest): PagedResult<CompanyVideo> =
        transactions.inAuthenticatedTransaction(principal, readOnly = true) { session ->
            if (!repository.access(session, companyId).isMember) throw companyNotFound()
            repository.listVideos(session, companyId, page)
        }

    suspend fun playback(principal: AuthenticatedPrincipal, companyId: UUID, videoId: UUID): VideoPlayback {
        val path = transactions.inAuthenticatedTransaction(principal, readOnly = true) { session ->
            repository.publishedVideoPath(session, companyId, videoId)
        } ?: throw ResourceNotFoundException("video_not_found", "Video not found")
        return VideoPlayback(store.signPath(path, config.playbackTtlSeconds), config.playbackTtlSeconds)
    }

    suspend fun delete(principal: AuthenticatedPrincipal, companyId: UUID, videoId: UUID, correlationId: String?) {
        val deletion = transactions.inAuthenticatedTransaction(principal) { session ->
            repository.setCorrelationId(session, correlationId)
            repository.deleteVideo(session, companyId, videoId)
        }
        when (deletion.outcome) {
            "deleted" -> deletion.storagePath?.let { deleteQuietly(it) }
            "forbidden" -> throw ForbiddenOperationException("video_delete_forbidden", "Only a company administrator or the author can delete it")
            "in_progress" -> throw DomainConflictException("video_upload_in_progress", "The video is still uploading")
            else -> throw ResourceNotFoundException("video_not_found", "Video not found")
        }
    }

    suspend fun usage(principal: AuthenticatedPrincipal, companyId: UUID): StorageUsage =
        transactions.inAuthenticatedTransaction(principal, readOnly = true) { session ->
            val access = repository.access(session, companyId)
            if (!access.isMember) throw companyNotFound()
            if (!access.canManage) throw ForbiddenOperationException("media_manager_required", "Only company administrators or trainers can see storage usage")
            repository.usage(session, companyId) ?: throw companyNotFound()
        }

    private suspend fun requireVideo(principal: AuthenticatedPrincipal, companyId: UUID, videoId: UUID): CompanyVideo =
        transactions.inAuthenticatedTransaction(principal, readOnly = true) { repository.findVideo(it, companyId, videoId) }
            ?: throw ResourceNotFoundException("video_not_found", "Video not found")

    private suspend fun advance(principal: AuthenticatedPrincipal, videoId: UUID, attempt: Int, status: VideoStatus) {
        val alive = transactions.inAuthenticatedTransaction(principal) { session ->
            repository.advanceVideoUpload(session, videoId, attempt, status, null, null, config.leaseSeconds)
        }
        if (!alive) throw DomainConflictException("video_upload_superseded", "This upload was superseded or is no longer allowed")
    }

    private suspend fun fail(principal: AuthenticatedPrincipal, videoId: UUID, attempt: Int, reason: String) {
        withContext(NonCancellable) {
            runCatching {
                transactions.inAuthenticatedTransaction(principal) { session ->
                    repository.advanceVideoUpload(session, videoId, attempt, VideoStatus.FAILED, null, reason, config.leaseSeconds)
                }
            }.onFailure { logger.warn("Could not mark video upload {} as failed", videoId) }
        }
    }

    private suspend fun deleteQuietly(path: String) {
        withContext(NonCancellable) {
            runCatching { store.deletePath(path) }.onFailure { logger.warn("Could not delete stored video object {}", path) }
        }
    }

    private suspend fun createTempFile(): Path = withContext(Dispatchers.IO) {
        val directory = config.tempDirectory
        val file = if (directory != null) Files.createTempFile(directory, "nexora-video-", ".part")
        else Files.createTempFile("nexora-video-", ".part")
        runCatching { file.toFile().apply { setReadable(false, false); setReadable(true, true); setWritable(false, false); setWritable(true, true) } }
        file
    }

    private suspend fun isMp4(file: Path): Boolean = withContext(Dispatchers.IO) {
        val header = ByteArray(12)
        val read = Files.newInputStream(file).use { it.readNBytes(header, 0, header.size) }
        read == header.size && header.copyOfRange(4, 8).contentEquals("ftyp".toByteArray(Charsets.US_ASCII))
    }

    private fun validateMetadata(title: String, description: String?) {
        val violations = mutableListOf<ValidationViolation>()
        if (title.length !in 1..MAX_TITLE || title.any { it == '<' || it == '>' || Character.isISOControl(it) }) {
            violations += ValidationViolation("title", "must be plain text of 1..$MAX_TITLE characters")
        }
        if (description != null && description.length > MAX_DESCRIPTION) {
            violations += ValidationViolation("description", "at most $MAX_DESCRIPTION characters")
        }
        if (violations.isNotEmpty()) throw DomainValidationException(violations)
    }

    private fun companyNotFound() = ResourceNotFoundException("company_not_found", "Company not found")

    companion object {
        const val VIDEO_MP4 = "video/mp4"
        const val MAX_TITLE = 200
        const val MAX_DESCRIPTION = 2_000
    }
}
