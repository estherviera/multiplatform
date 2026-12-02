package com.nexora.backend

import com.nexora.backend.application.chat.ConversationAccess
import com.nexora.backend.application.chat.ConversationSummary
import com.nexora.backend.application.chat.TutorChatRepository
import com.nexora.backend.application.chat.TutorOpening
import com.nexora.backend.application.persistence.TransactionManager
import com.nexora.backend.application.persistence.TransactionalSession
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.community.TutorConversation
import com.nexora.backend.domain.community.TutorMessage
import com.nexora.backend.domain.courses.CourseStatus
import java.sql.Connection
import java.time.Instant
import java.util.UUID

/** Tutor chat store with the same access rules as V15, rolling back on failure like a transaction. */
class InMemoryChatStore : TutorChatRepository {
    data class CourseState(var status: CourseStatus, var primaryTutor: UUID?, var companyActive: Boolean = true)
    data class EnrollmentState(val id: UUID, val courseId: UUID, val userId: UUID)

    val courses = mutableMapOf<UUID, CourseState>()
    val enrollments = mutableListOf<EnrollmentState>()
    /** Active trainers assigned to each course; removing an entry revokes that tutor. */
    val tutors = mutableSetOf<Pair<UUID, UUID>>()
    var conversations = linkedMapOf<UUID, TutorConversation>()
    var messages = mutableListOf<TutorMessage>()
    var reads = mutableMapOf<Pair<UUID, UUID>, Int>()

    val transactions = object : TransactionManager {
        override suspend fun <T> inAuthenticatedTransaction(
            principal: AuthenticatedPrincipal,
            readOnly: Boolean,
            block: (TransactionalSession) -> T,
        ): T {
            val savedConversations = LinkedHashMap(conversations)
            val savedMessages = messages.toMutableList()
            val savedReads = reads.toMutableMap()
            return try {
                block(Session(principal))
            } catch (failure: Throwable) {
                conversations = savedConversations
                messages = savedMessages
                reads = savedReads
                throw failure
            }
        }

        override suspend fun <T> inInfrastructureTransaction(readOnly: Boolean, block: (TransactionalSession) -> T): T =
            error("unused")
    }

    private class Session(override val principal: AuthenticatedPrincipal) : TransactionalSession {
        override val connection: Connection get() = error("in-memory session has no JDBC connection")
    }

    private fun actor(session: TransactionalSession) = session.principal!!.userId

    private fun enrolled(conversation: TutorConversation) = enrollments.any { it.id == conversation.enrollmentId }

    private fun canRead(conversation: TutorConversation, me: UUID) =
        (conversation.studentId == me && enrolled(conversation)) ||
            (conversation.tutorId == me && (conversation.courseId to me) in tutors)

    private fun canWrite(conversation: TutorConversation, me: UUID): Boolean {
        val course = courses.getValue(conversation.courseId)
        return canRead(conversation, me) && course.status == CourseStatus.PUBLISHED && course.companyActive &&
            enrolled(conversation) && (conversation.courseId to conversation.tutorId) in tutors
    }

    override fun lockOpening(session: TransactionalSession, courseId: UUID): TutorOpening? {
        val enrollment = enrollments.firstOrNull { it.courseId == courseId && it.userId == actor(session) } ?: return null
        val course = courses.getValue(courseId)
        return TutorOpening(
            enrollment.id, course.status, course.companyActive,
            tutors.filter { it.first == courseId }.map { it.second }.toSet(), course.primaryTutor,
        )
    }

    override fun findConversation(session: TransactionalSession, enrollmentId: UUID, tutorId: UUID) =
        conversations.values.firstOrNull { it.enrollmentId == enrollmentId && it.tutorId == tutorId }

    override fun insertConversation(session: TransactionalSession, conversation: TutorConversation): TutorConversation {
        check(conversation.studentId == actor(session)) { "student is the caller" }
        check(findConversation(session, conversation.enrollmentId, conversation.tutorId) == null) { "one conversation per tutor" }
        check((conversation.courseId to conversation.tutorId) in tutors) { "tutor is an active trainer of the course" }
        return conversation.also { conversations[it.id] = it }
    }

    override fun lockConversation(session: TransactionalSession, conversationId: UUID, forWrite: Boolean): ConversationAccess? {
        val me = actor(session)
        val conversation = conversations[conversationId]?.takeIf { canRead(it, me) } ?: return null
        return ConversationAccess(conversation, conversation.studentId == me, canWrite(conversation, me))
    }

    override fun insertMessage(session: TransactionalSession, conversationId: UUID, body: String, sentAt: Instant): TutorMessage {
        val me = actor(session)
        check(canWrite(conversations.getValue(conversationId), me)) { "writer must be allowed" }
        val seq = messages.count { it.conversationId == conversationId } + 1
        return TutorMessage(conversationId, seq, me, body, sentAt).also { messages += it }
    }

    override fun listMessages(session: TransactionalSession, conversationId: UUID, afterSeq: Int, limit: Int) =
        messages.filter { it.conversationId == conversationId && it.seq > afterSeq }.sortedBy { it.seq }.take(limit)

    override fun listConversations(session: TransactionalSession): List<ConversationSummary> {
        val me = actor(session)
        return conversations.values.filter { canRead(it, me) }.map { conversation ->
            val own = messages.filter { it.conversationId == conversation.id }
            val lastRead = reads[conversation.id to me] ?: 0
            ConversationSummary(
                conversation, own.maxOfOrNull { it.seq } ?: 0, own.count { it.senderId != me && it.seq > lastRead },
                own.maxOfOrNull { it.createdAt }, conversation.studentId == me,
            )
        }
    }

    override fun markRead(session: TransactionalSession, conversationId: UUID, upToSeq: Int) {
        val key = conversationId to actor(session)
        val last = messages.filter { it.conversationId == conversationId }.maxOfOrNull { it.seq } ?: 0
        reads[key] = maxOf(reads[key] ?: 0, minOf(upToSeq, last))
    }
}
