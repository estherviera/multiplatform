package com.nexora.backend.application.chat

import com.nexora.backend.application.persistence.TransactionalSession
import com.nexora.backend.domain.community.TutorConversation
import com.nexora.backend.domain.community.TutorMessage
import com.nexora.backend.domain.courses.CourseStatus
import java.time.Instant
import java.util.UUID

/** The caller's active enrollment in a course and the trainers it may chat with. */
data class TutorOpening(
    val enrollmentId: UUID,
    val courseStatus: CourseStatus,
    val companyActive: Boolean,
    /** Active trainers assigned to the course, the only valid tutors. */
    val tutorIds: Set<UUID>,
    val primaryTutorId: UUID?,
)

/**
 * A conversation seen by one of its participants. [canWrite] is false once the course stops accepting
 * activity, the enrollment is no longer active or the tutor is no longer assigned; the student keeps
 * read access to the history, the tutor does not.
 */
data class ConversationAccess(
    val conversation: TutorConversation,
    val callerIsStudent: Boolean,
    val canWrite: Boolean,
)

data class ConversationSummary(
    val conversation: TutorConversation,
    val lastSeq: Int,
    val unread: Int,
    val lastMessageAt: Instant?,
    val callerIsStudent: Boolean,
)

interface TutorChatRepository {
    fun lockOpening(session: TransactionalSession, courseId: UUID): TutorOpening?

    fun findConversation(session: TransactionalSession, enrollmentId: UUID, tutorId: UUID): TutorConversation?

    /** True if this transaction inserted the pair. A concurrent opener can win the insert. */
    fun insertConversation(session: TransactionalSession, conversation: TutorConversation): Boolean

    /** Locks the conversation row when [forWrite] (serializing message numbering; read-only transactions pass false) and reports the caller's access, if any. */
    fun lockConversation(session: TransactionalSession, conversationId: UUID, forWrite: Boolean): ConversationAccess?

    /** The database assigns the next consecutive sequence number. */
    fun insertMessage(session: TransactionalSession, conversationId: UUID, body: String, sentAt: Instant): TutorMessage

    fun listMessages(session: TransactionalSession, conversationId: UUID, afterSeq: Int, limit: Int): List<TutorMessage>

    fun listConversations(session: TransactionalSession): List<ConversationSummary>

    /** Moves the caller's read marker forward; it never moves back. */
    fun markRead(session: TransactionalSession, conversationId: UUID, upToSeq: Int)
}
