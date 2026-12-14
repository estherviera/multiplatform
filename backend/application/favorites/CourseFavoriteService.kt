package com.nexora.backend.application.favorites

import com.nexora.backend.application.multitenant.ResourceNotFoundException
import com.nexora.backend.application.persistence.TransactionManager
import com.nexora.backend.application.persistence.TransactionalSession
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.multitenant.PageRequest
import com.nexora.backend.domain.multitenant.PagedResult
import java.time.Instant
import java.util.UUID

/** A course the caller marked. [available] is false once the course can no longer be marked (archived, private). */
data class CourseFavorite(
    val courseId: UUID,
    val createdAt: Instant,
    val companyId: UUID? = null,
    val companyName: String? = null,
    val title: String? = null,
    val available: Boolean = true,
)

interface CourseFavoriteRepository {
    fun list(session: TransactionalSession, page: PageRequest): PagedResult<CourseFavorite>

    /** Marks the course for the caller; null when the course cannot be marked by them. Idempotent. */
    fun add(session: TransactionalSession, courseId: UUID): CourseFavorite?

    fun remove(session: TransactionalSession, courseId: UUID)
}

/**
 * Server-side course favorites (V26). A course can be marked when it is published by an active company and
 * either public or one the caller is actively enrolled in. Both writes are idempotent.
 */
class CourseFavoriteService(
    private val transactions: TransactionManager,
    private val repository: CourseFavoriteRepository,
) {
    suspend fun list(principal: AuthenticatedPrincipal, page: PageRequest): PagedResult<CourseFavorite> =
        transactions.inAuthenticatedTransaction(principal, readOnly = true) { repository.list(it, page) }

    suspend fun add(principal: AuthenticatedPrincipal, courseId: UUID): CourseFavorite =
        transactions.inAuthenticatedTransaction(principal) { repository.add(it, courseId) }
            ?: throw ResourceNotFoundException("course_not_found", "Course not found")

    suspend fun remove(principal: AuthenticatedPrincipal, courseId: UUID) {
        transactions.inAuthenticatedTransaction(principal) { repository.remove(it, courseId) }
    }
}
