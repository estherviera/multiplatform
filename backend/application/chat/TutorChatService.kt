package com.nexora.backend.application.chat

import com.nexora.backend.application.multitenant.DomainConflictException
import com.nexora.backend.application.multitenant.DomainValidationException
import com.nexora.backend.application.multitenant.ResourceNotFoundException
import com.nexora.backend.application.multitenant.ValidationViolation
import com.nexora.backend.application.persistence.TransactionManager
import com.nexora.backend.application.persistence.TransactionalSession
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.community.TutorConversation
import com.nexora.backend.domain.community.TutorMessage
import com.nexora.backend.domain.courses.CourseStatus
import java.time.Clock
import java.util.UUID

data class OpenedConversation(val conversation: TutorConversation, val created: Boolean)

data class MessagePage(val access: ConversationAccess, val messages: List<TutorMessage>)

/**
 * Phase 6 (chat): 1:1 tutoring between an enrolled student and a trainer assigned to the course.
 * The student opens the conversation, choosing a tutor or defaulting to the primary trainer. Messages are
 * immutable and numbered by the database; clients poll with an `after` cursor. A tutor who is unassigned
 * loses access immediately, and nobody can write once the course stops accepting activity.
 */
class TutorChatService(
    private val transactionManager: TransactionManager,
    private val repository: TutorChatRepository,
    private val clock: Clock = Clock.systemUTC(),
) {
    suspend fun openConversation(principal: AuthenticatedPrincipal, courseId: UUID, tutorId: UUID?): OpenedConversation =
        transactionManager.inAuthenticatedTransaction(principal) { session ->
            val opening = repository.lockOpening(session, courseId)
                ?: throw ResourceNotFoundException("enrollment_not_found", "You are not enrolled in this course")
            if (opening.courseStatus != CourseStatus.PUBLISHED || !opening.companyActive) {
                throw DomainConflictException("chat_read_only", "This course no longer accepts new conversations")
            }
            val tutor = tutorId ?: opening.primaryTutorId
                ?: throw DomainConflictException("tutor_not_available", "This course has no tutor available")
            if (tutor == principal.userId || tutor !in opening.tutorIds) {
                throw DomainConflictException("tutor_not_available", "That trainer is not an active tutor of this course")
            }
            repository.findConversation(session, opening.enrollmentId, tutor)?.let { return@inAuthenticatedTransaction OpenedConversation(it, false) }
            val created = repository.insertConversation(session, TutorConversation(
                UUID.randomUUID(), courseId, opening.enrollmentId, principal.userId, tutor, clock.instant(),
            ))
            val stored = repository.findConversation(session, opening.enrollmentId, tutor)
                ?: throw ResourceNotFoundException("conversation_not_found", "Conversation is no longer available")
            OpenedConversation(stored, created)
        }

    suspend fun listConversations(principal: AuthenticatedPrincipal): List<ConversationSummary> =
        transactionManager.inAuthenticatedTransaction(principal, readOnly = true) { session ->
            repository.listConversations(session)
        }

    suspend fun send(principal: AuthenticatedPrincipal, conversationId: UUID, body: String): TutorMessage {
        val clean = body.trim()
        if (clean.length !in 1..MAX_MESSAGE) {
            throw DomainValidationException(listOf(ValidationViolation("body", "must have 1..$MAX_MESSAGE characters")))
        }
        return transactionManager.inAuthenticatedTransaction(principal) { session ->
            val access = access(session, conversationId, true)
            if (!access.canWrite) throw DomainConflictException("chat_read_only", "This conversation no longer accepts messages")
            repository.insertMessage(session, conversationId, clean, clock.instant())
        }
    }

    suspend fun messages(principal: AuthenticatedPrincipal, conversationId: UUID, afterSeq: Int, limit: Int): MessagePage {
        val violations = mutableListOf<ValidationViolation>()
        if (afterSeq < 0) violations += ValidationViolation("after", "must be zero or greater")
        if (limit !in 1..MAX_PAGE) violations += ValidationViolation("limit", "must be 1..$MAX_PAGE")
        if (violations.isNotEmpty()) throw DomainValidationException(violations)
        return transactionManager.inAuthenticatedTransaction(principal, readOnly = true) { session ->
            MessagePage(access(session, conversationId, false), repository.listMessages(session, conversationId, afterSeq, limit))
        }
    }

    suspend fun markRead(principal: AuthenticatedPrincipal, conversationId: UUID, upToSeq: Int) {
        if (upToSeq < 0) throw DomainValidationException(listOf(ValidationViolation("upTo", "must be zero or greater")))
        transactionManager.inAuthenticatedTransaction(principal) { session ->
            access(session, conversationId, true)
            repository.markRead(session, conversationId, upToSeq)
        }
    }

    private fun access(session: TransactionalSession, conversationId: UUID, forWrite: Boolean): ConversationAccess =
        repository.lockConversation(session, conversationId, forWrite)
            ?: throw ResourceNotFoundException("conversation_not_found", "Conversation not found")

    companion object {
        const val MAX_MESSAGE = 4_000
        const val MAX_PAGE = 200
    }
}
