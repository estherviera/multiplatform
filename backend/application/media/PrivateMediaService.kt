package com.nexora.backend.application.media

import com.nexora.backend.application.multitenant.DomainConflictException
import com.nexora.backend.application.multitenant.DomainValidationException
import com.nexora.backend.application.multitenant.ResourceNotFoundException
import com.nexora.backend.application.multitenant.ValidationViolation
import com.nexora.backend.application.persistence.TransactionManager
import com.nexora.backend.application.persistence.TransactionalSession
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import java.net.URI
import java.util.UUID

enum class MediaScope(val wireName: String) {
    LESSON("lesson"), COMMUNITY("community"), MESSAGE("message"),
}

data class MediaTarget(val scope: MediaScope, val id: UUID, val sequence: Int = 0)

data class PrivateMedia(val id: UUID, val contentType: String, val size: Int)

interface PrivateMediaRepository {
    fun reserve(session: TransactionalSession, target: MediaTarget, media: PrivateMedia)
    fun publish(session: TransactionalSession, id: UUID): Boolean
    fun releaseUnstored(session: TransactionalSession, id: UUID)
    fun list(session: TransactionalSession, target: MediaTarget): List<PrivateMedia>
    fun findVisible(session: TransactionalSession, id: UUID): PrivateMedia?
}

interface PrivateObjectStore {
    suspend fun put(id: UUID, contentType: String, bytes: ByteArray)
    suspend fun sign(id: UUID, ttlSeconds: Int): URI
}

fun interface PrivateMediaScanner {
    suspend fun isClean(bytes: ByteArray): Boolean
}

class MediaStorageUnavailableException : RuntimeException("Private media storage is unavailable")

class PrivateMediaService(
    private val transactions: TransactionManager,
    private val repository: PrivateMediaRepository,
    private val storage: PrivateObjectStore,
    private val scanner: PrivateMediaScanner,
) {
    suspend fun upload(
        actor: AuthenticatedPrincipal, target: MediaTarget, contentType: String, bytes: ByteArray,
    ): PrivateMedia {
        if (bytes.size !in 1..MAX_BYTES || !matchesContent(contentType, bytes)) {
            throw DomainValidationException(listOf(ValidationViolation("file", "unsupported or invalid file")))
        }
        val media = PrivateMedia(UUID.randomUUID(), contentType, bytes.size)
        transactions.inAuthenticatedTransaction(actor) { repository.reserve(it, target, media) }
        val clean = try {
            scanner.isClean(bytes)
        } catch (failure: MediaStorageUnavailableException) {
            transactions.inAuthenticatedTransaction(actor) { repository.releaseUnstored(it, media.id) }
            throw failure
        }
        if (!clean) {
            transactions.inAuthenticatedTransaction(actor) { repository.releaseUnstored(it, media.id) }
            throw DomainValidationException(listOf(ValidationViolation("file", "failed safety scan")))
        }
        storage.put(media.id, contentType, bytes)
        val published = transactions.inAuthenticatedTransaction(actor) { repository.publish(it, media.id) }
        if (!published) throw DomainConflictException("media_target_changed", "The attachment is no longer writable")
        return media
    }

    suspend fun list(actor: AuthenticatedPrincipal, target: MediaTarget): List<PrivateMedia> =
        transactions.inAuthenticatedTransaction(actor, readOnly = true) { repository.list(it, target) }

    suspend fun download(actor: AuthenticatedPrincipal, id: UUID): URI {
        transactions.inAuthenticatedTransaction(actor, readOnly = true) { repository.findVisible(it, id) }
            ?: throw ResourceNotFoundException("media_not_found", "Attachment not found")
        return storage.sign(id, LINK_TTL_SECONDS)
    }

    private fun matchesContent(type: String, bytes: ByteArray): Boolean = when (type) {
        "image/png" -> bytes.startsWith(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a))
        "image/jpeg" -> bytes.startsWith(byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte()))
        "application/pdf" -> bytes.startsWith("%PDF-".toByteArray())
        "video/mp4" -> bytes.size >= 16 && bytes.copyOfRange(4, 8).contentEquals("ftyp".toByteArray())
        else -> false
    }

    private fun ByteArray.startsWith(signature: ByteArray): Boolean =
        size >= signature.size && signature.indices.all { this[it] == signature[it] }

    companion object {
        const val MAX_BYTES = 5 * 1024 * 1024
        const val LINK_TTL_SECONDS = 60
    }
}
