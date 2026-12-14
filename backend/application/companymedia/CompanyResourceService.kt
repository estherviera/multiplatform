package com.nexora.backend.application.companymedia

import com.nexora.backend.application.companyfeed.CompanyFeedService
import com.nexora.backend.application.media.PrivateMediaScanner
import com.nexora.backend.application.media.PrivateMediaService
import com.nexora.backend.application.multitenant.DomainConflictException
import com.nexora.backend.application.multitenant.DomainValidationException
import com.nexora.backend.application.multitenant.ForbiddenOperationException
import com.nexora.backend.application.multitenant.ResourceNotFoundException
import com.nexora.backend.application.multitenant.ValidationViolation
import com.nexora.backend.application.persistence.TransactionManager
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.multitenant.PageRequest
import com.nexora.backend.domain.multitenant.PagedResult
import java.net.URI
import java.util.UUID
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory

/** Where to open a resource: a short-lived signed URL for files, or the HTTPS link itself. */
data class ResourceLink(val url: URI, val expiresInSeconds: Int?)

/**
 * Company resource library (V28): PDF or image files (same 5 MiB limit as other private media, scanned with
 * ClamAV and kept in the private bucket) or HTTPS links. Active company administrators and trainers create
 * resources; the author (while still managing media) or a company administrator edits or deletes them.
 * Every active member reads them.
 */
class CompanyResourceService(
    private val transactions: TransactionManager,
    private val repository: CompanyMediaRepository,
    private val store: CompanyObjectStore,
    private val scanner: PrivateMediaScanner,
    private val quotaBytes: Long = CompanyVideoConfig.DEFAULT_STORAGE_QUOTA_BYTES,
) {
    private val logger = LoggerFactory.getLogger(CompanyResourceService::class.java)

    suspend fun list(principal: AuthenticatedPrincipal, companyId: UUID, page: PageRequest): PagedResult<CompanyResource> =
        transactions.inAuthenticatedTransaction(principal, readOnly = true) { session ->
            if (!repository.access(session, companyId).isMember) throw companyNotFound()
            repository.listResources(session, companyId, page)
        }

    suspend fun createLink(principal: AuthenticatedPrincipal, companyId: UUID, title: String, url: String, correlationId: String?): CompanyResource {
        val cleanTitle = validateTitle(title)
        val cleanUrl = validateUrl(url)
        return create(principal, companyId, UUID.randomUUID(), cleanTitle, ResourceKind.LINK, cleanUrl, null, null, null, correlationId)
    }

    suspend fun uploadFile(
        principal: AuthenticatedPrincipal,
        companyId: UUID,
        title: String,
        contentType: String,
        bytes: ByteArray,
        correlationId: String?,
    ): CompanyResource {
        val cleanTitle = validateTitle(title)
        val kind = when (contentType) {
            "application/pdf" -> ResourceKind.PDF
            "image/png", "image/jpeg" -> ResourceKind.IMAGE
            else -> throw DomainValidationException(listOf(ValidationViolation("file", "must be a PDF, PNG or JPEG file")))
        }
        if (bytes.isEmpty() || bytes.size > PrivateMediaService.MAX_BYTES) throw MediaTooLargeException()
        if (!matchesSignature(contentType, bytes)) throw DomainValidationException(listOf(ValidationViolation("file", "unsupported or invalid file")))
        val access = transactions.inAuthenticatedTransaction(principal, readOnly = true) { repository.access(it, companyId) }
        if (!access.isMember) throw companyNotFound()
        if (!access.canManage) throw forbidden()
        if (!scanner.isClean(bytes)) throw DomainValidationException(listOf(ValidationViolation("file", "failed safety scan")))
        val mediaId = UUID.randomUUID()
        val path = objectPath(companyId, mediaId)
        store.putBytes(path, contentType, bytes)
        return try {
            create(principal, companyId, UUID.randomUUID(), cleanTitle, kind, null, mediaId, contentType, bytes.size, correlationId)
        } catch (failure: Throwable) {
            deleteQuietly(path)
            throw failure
        }
    }

    suspend fun update(principal: AuthenticatedPrincipal, companyId: UUID, id: UUID, title: String?, url: String?, correlationId: String?): CompanyResource {
        val cleanTitle = title?.let(::validateTitle)
        val cleanUrl = url?.let(::validateUrl)
        if (cleanTitle == null && cleanUrl == null) {
            throw DomainValidationException(listOf(ValidationViolation("title", "title or url is required")))
        }
        return transactions.inAuthenticatedTransaction(principal) { session ->
            repository.setCorrelationId(session, correlationId)
            when (repository.changeResource(session, companyId, id, delete = false, cleanTitle, cleanUrl).outcome) {
                "updated" -> repository.findResource(session, companyId, id) ?: throw resourceNotFound()
                "forbidden" -> throw forbidden()
                "invalid" -> throw DomainValidationException(listOf(ValidationViolation("url", "only links have a URL")))
                else -> throw resourceNotFound()
            }
        }
    }

    suspend fun delete(principal: AuthenticatedPrincipal, companyId: UUID, id: UUID, correlationId: String?) {
        val change = transactions.inAuthenticatedTransaction(principal) { session ->
            repository.setCorrelationId(session, correlationId)
            repository.changeResource(session, companyId, id, delete = true, null, null)
        }
        when (change.outcome) {
            "deleted" -> change.mediaId?.let { deleteQuietly(objectPath(companyId, it)) }
            "forbidden" -> throw forbidden()
            else -> throw resourceNotFound()
        }
    }

    suspend fun open(principal: AuthenticatedPrincipal, companyId: UUID, id: UUID): ResourceLink {
        val resource = transactions.inAuthenticatedTransaction(principal, readOnly = true) { session ->
            repository.findResource(session, companyId, id)
        } ?: throw resourceNotFound()
        val mediaId = resource.mediaId ?: return ResourceLink(URI.create(requireNotNull(resource.url)), null)
        return ResourceLink(store.signPath(objectPath(companyId, mediaId), PrivateMediaService.LINK_TTL_SECONDS), PrivateMediaService.LINK_TTL_SECONDS)
    }

    private suspend fun create(
        principal: AuthenticatedPrincipal, companyId: UUID, id: UUID, title: String, kind: ResourceKind, url: String?,
        mediaId: UUID?, contentType: String?, size: Int?, correlationId: String?,
    ): CompanyResource = transactions.inAuthenticatedTransaction(principal) { session ->
        repository.setCorrelationId(session, correlationId)
        when (repository.createResource(session, companyId, id, title, kind, url, mediaId, contentType, size, quotaBytes)) {
            "created" -> repository.findResource(session, companyId, id) ?: throw resourceNotFound()
            "quota" -> throw DomainConflictException("storage_quota_exceeded", "Storage quota exceeded")
            "forbidden" -> throw forbidden()
            else -> throw companyNotFound()
        }
    }

    private suspend fun deleteQuietly(path: String) {
        withContext(NonCancellable) {
            runCatching { store.deletePath(path) }.onFailure { logger.warn("Could not delete stored resource object {}", path) }
        }
    }

    private fun validateTitle(raw: String): String {
        val title = raw.trim()
        if (title.length !in 1..MAX_TITLE || title.any { it == '<' || it == '>' || Character.isISOControl(it) }) {
            throw DomainValidationException(listOf(ValidationViolation("title", "must be plain text of 1..$MAX_TITLE characters")))
        }
        return title
    }

    private fun validateUrl(raw: String): String {
        val url = raw.trim()
        if (!CompanyFeedService.isSafeHttpsUrl(url)) {
            throw DomainValidationException(listOf(ValidationViolation("url", "must be an https URL up to 2048 characters")))
        }
        return url
    }

    private fun matchesSignature(type: String, bytes: ByteArray): Boolean {
        val signature = when (type) {
            "image/png" -> byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
            "image/jpeg" -> byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte())
            "application/pdf" -> "%PDF-".toByteArray()
            else -> return false
        }
        return bytes.size >= signature.size && signature.indices.all { bytes[it] == signature[it] }
    }

    private fun companyNotFound() = ResourceNotFoundException("company_not_found", "Company not found")
    private fun resourceNotFound() = ResourceNotFoundException("resource_not_found", "Resource not found")
    private fun forbidden() = ForbiddenOperationException("media_manager_required", "Only company administrators, trainers or the author can do this")

    companion object {
        const val MAX_TITLE = 200

        fun objectPath(companyId: UUID, mediaId: UUID) = "companies/$companyId/resources/$mediaId"
    }
}
