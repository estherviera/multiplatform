package com.nexora.backend.application.companymedia

import com.nexora.backend.application.persistence.TransactionalSession
import com.nexora.backend.domain.multitenant.PageRequest
import com.nexora.backend.domain.multitenant.PagedResult
import java.io.OutputStream
import java.net.URI
import java.nio.file.Path
import java.time.Instant
import java.util.UUID

enum class VideoStatus { UPLOADING, SCANNING, PUBLISHED, FAILED }

data class CompanyVideo(
    val id: UUID,
    val companyId: UUID,
    val authorId: UUID,
    val uploadKey: UUID,
    val title: String,
    val description: String?,
    val sizeBytes: Long,
    val status: VideoStatus,
    val createdAt: Instant,
    val publishedAt: Instant?,
    val failureReason: String?,
)

enum class ResourceKind { PDF, IMAGE, LINK }

data class CompanyResource(
    val id: UUID,
    val companyId: UUID,
    val authorId: UUID,
    val title: String,
    val kind: ResourceKind,
    val url: String?,
    val mediaId: UUID?,
    val contentType: String?,
    val sizeBytes: Int?,
    val createdAt: Instant,
    val updatedAt: Instant,
)

data class StorageUsage(val companyBytes: Long, val projectBytes: Long)

/** Result of `begin_company_video_upload`; see V28 for the meaning of each outcome. */
data class VideoUploadStart(val outcome: String, val videoId: UUID?, val attempt: Int?, val previousPath: String?)

data class VideoDeletion(val outcome: String, val storagePath: String?)

data class ResourceChange(val outcome: String, val mediaId: UUID?)

/** Access of the caller to a company's media: active member, and whether they can upload (admin or trainer). */
data class CompanyMediaAccess(val isMember: Boolean, val canManage: Boolean)

interface CompanyMediaRepository {
    fun setCorrelationId(session: TransactionalSession, correlationId: String?)
    fun access(session: TransactionalSession, companyId: UUID): CompanyMediaAccess
    fun usage(session: TransactionalSession, companyId: UUID): StorageUsage?

    fun beginVideoUpload(
        session: TransactionalSession, companyId: UUID, newId: UUID, uploadKey: UUID, title: String, description: String?,
        sizeBytes: Long, leaseSeconds: Int, quotaBytes: Long,
    ): VideoUploadStart

    /** Renews the lease (`uploading`/`scanning`), publishes or fails the current attempt; false if superseded. */
    fun advanceVideoUpload(
        session: TransactionalSession, videoId: UUID, attempt: Int, status: VideoStatus, storagePath: String?,
        failureReason: String?, leaseSeconds: Int,
    ): Boolean

    /** Visible video (RLS): members see published videos, media managers also pending ones. */
    fun findVideo(session: TransactionalSession, companyId: UUID, videoId: UUID): CompanyVideo?
    fun publishedVideoPath(session: TransactionalSession, companyId: UUID, videoId: UUID): String?
    fun listVideos(session: TransactionalSession, companyId: UUID, page: PageRequest): PagedResult<CompanyVideo>
    fun deleteVideo(session: TransactionalSession, companyId: UUID, videoId: UUID): VideoDeletion

    fun createResource(
        session: TransactionalSession, companyId: UUID, id: UUID, title: String, kind: ResourceKind, url: String?,
        mediaId: UUID?, contentType: String?, sizeBytes: Int?, quotaBytes: Long,
    ): String
    fun changeResource(session: TransactionalSession, companyId: UUID, id: UUID, delete: Boolean, title: String?, url: String?): ResourceChange
    fun findResource(session: TransactionalSession, companyId: UUID, id: UUID): CompanyResource?
    fun listResources(session: TransactionalSession, companyId: UUID, page: PageRequest): PagedResult<CompanyResource>
}

/** Private Storage bucket addressed by object path. Implementations never expose the service key. */
interface CompanyObjectStore {
    suspend fun putFile(path: String, contentType: String, file: Path, size: Long)
    suspend fun putBytes(path: String, contentType: String, bytes: ByteArray)
    suspend fun signPath(path: String, ttlSeconds: Int): URI
    /** Removes the object; a missing object is not an error. */
    suspend fun deletePath(path: String)
}

fun interface MediaFileScanner {
    suspend fun isCleanFile(file: Path): Boolean
}

/** Supplies an upload body: copies at most [limit] bytes to [out] and returns how many it copied. */
fun interface MediaSource {
    /** Throws [MediaTooLargeException] as soon as more than [limit] bytes arrive. */
    suspend fun copyTo(out: OutputStream, limit: Long): Long
}

class MediaTooLargeException : RuntimeException("Media exceeds the allowed size")

data class CompanyVideoConfig(
    /** `NEXORA_MEDIA_VIDEO_MAX_BYTES`, 20 MB by default. */
    val maxBytes: Long = DEFAULT_VIDEO_MAX_BYTES,
    /** `NEXORA_STORAGE_QUOTA_BYTES`: total Storage budget of the project (Supabase Free: 1 GB). */
    val quotaBytes: Long = DEFAULT_STORAGE_QUOTA_BYTES,
    val leaseSeconds: Int = 120,
    val heartbeatMillis: Long = 30_000,
    val playbackTtlSeconds: Int = 600,
    val tempDirectory: Path? = null,
) {
    init {
        require(maxBytes in 1..HARD_VIDEO_MAX_BYTES) { "NEXORA_MEDIA_VIDEO_MAX_BYTES must be between 1 and $HARD_VIDEO_MAX_BYTES" }
        require(quotaBytes > 0) { "NEXORA_STORAGE_QUOTA_BYTES must be positive" }
        require(leaseSeconds in 10..3600 && heartbeatMillis in 1..(leaseSeconds * 500L))
        require(playbackTtlSeconds in 30..3600)
    }

    companion object {
        const val DEFAULT_VIDEO_MAX_BYTES = 20_000_000L
        const val HARD_VIDEO_MAX_BYTES = 104_857_600L
        const val DEFAULT_STORAGE_QUOTA_BYTES = 1_000_000_000L
    }
}
