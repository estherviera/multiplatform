package com.nexora.backend.adapter.persistence.postgres

import com.nexora.backend.application.chat.ConversationAccess
import com.nexora.backend.application.chat.ConversationSummary
import com.nexora.backend.application.chat.TutorChatRepository
import com.nexora.backend.application.chat.TutorOpening
import com.nexora.backend.application.persistence.TransactionalSession
import com.nexora.backend.domain.community.TutorConversation
import com.nexora.backend.domain.community.TutorMessage
import com.nexora.backend.domain.courses.CourseStatus
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Instant
import java.util.Locale
import java.util.UUID

/**
 * Phase 6 tutor chat persistence (V15). The database numbers messages under a conversation lock and
 * decides who may read or write, so a revoked tutor stops seeing the conversation immediately.
 */
class PostgresTutorChatRepository : TutorChatRepository {
    override fun lockOpening(session: TransactionalSession, courseId: UUID): TutorOpening? =
        session.rows("SELECT * FROM nexora.lock_tutor_opening(?)", { setObject(1, courseId) }) { rows ->
            TutorOpening(
                enrollmentId = rows.getObject("enrollment_id", UUID::class.java),
                courseStatus = CourseStatus.valueOf(rows.getString("course_status").uppercase(Locale.ROOT)),
                companyActive = rows.getBoolean("company_active"),
                tutorIds = (rows.getArray("tutor_ids").array as Array<*>).map { it as UUID }.toSet(),
                primaryTutorId = rows.getObject("primary_tutor", UUID::class.java),
            )
        }.firstOrNull()

    override fun findConversation(session: TransactionalSession, enrollmentId: UUID, tutorId: UUID): TutorConversation? =
        session.rows("$SELECT_CONVERSATION WHERE enrollment_id = ? AND tutor_id = ?", {
            setObject(1, enrollmentId)
            setObject(2, tutorId)
        }, ::conversation).firstOrNull()

    override fun insertConversation(session: TransactionalSession, conversation: TutorConversation): Boolean = translating {
        // The RLS SELECT predicate looks up a visible conversation by ID. Read the row in a new
        // statement so that predicate can see the insert. An explicit conflict target also requires
        // SELECT access on that target, so allow DO NOTHING to use the table's existing UNIQUE keys.
        session.connection.prepareStatement(
            """
            INSERT INTO nexora.tutor_conversations (id, course_id, enrollment_id, student_id, tutor_id, created_at)
            VALUES (?, ?, ?, ?, ?, ?)
            ON CONFLICT DO NOTHING
            """.trimIndent(),
        ).use { statement ->
            statement.setObject(1, conversation.id)
            statement.setObject(2, conversation.courseId)
            statement.setObject(3, conversation.enrollmentId)
            statement.setObject(4, conversation.studentId)
            statement.setObject(5, conversation.tutorId)
            statement.setTimestamp(6, Timestamp.from(conversation.createdAt))
            statement.executeUpdate() == 1
        }
    }

    override fun lockConversation(session: TransactionalSession, conversationId: UUID, forWrite: Boolean): ConversationAccess? =
        session.rows("SELECT * FROM nexora.lock_tutor_conversation(?, ?)", {
            setObject(1, conversationId)
            setBoolean(2, forWrite)
        }) { rows ->
            ConversationAccess(conversation(rows), rows.getBoolean("caller_is_student"), rows.getBoolean("can_write"))
        }.firstOrNull()

    override fun insertMessage(session: TransactionalSession, conversationId: UUID, body: String, sentAt: Instant): TutorMessage =
        translating {
            // seq is replaced by the trigger with the next consecutive number.
            session.rows(
                "INSERT INTO nexora.tutor_messages (conversation_id, seq, body, created_at) VALUES (?, 0, ?, ?) " +
                    "RETURNING conversation_id, seq, sender_id, body, created_at",
                {
                    setObject(1, conversationId)
                    setString(2, body)
                    setTimestamp(3, Timestamp.from(sentAt))
                },
                ::message,
            ).single()
        }

    override fun listMessages(session: TransactionalSession, conversationId: UUID, afterSeq: Int, limit: Int): List<TutorMessage> =
        session.rows(
            "SELECT conversation_id, seq, sender_id, body, created_at FROM nexora.tutor_messages " +
                "WHERE conversation_id = ? AND seq > ? ORDER BY seq LIMIT ?",
            {
                setObject(1, conversationId)
                setInt(2, afterSeq)
                setInt(3, limit)
            },
            ::message,
        )

    override fun listConversations(session: TransactionalSession): List<ConversationSummary> {
        val me = session.principal!!.userId
        return session.rows(
            """
            SELECT v.id, v.course_id, v.enrollment_id, v.student_id, v.tutor_id, v.created_at,
                   coalesce((SELECT max(m.seq) FROM nexora.tutor_messages m WHERE m.conversation_id = v.id), 0) AS last_seq,
                   (SELECT count(*)::int FROM nexora.tutor_messages m
                     WHERE m.conversation_id = v.id AND m.sender_id <> ?
                       AND m.seq > coalesce((SELECT r.last_read_seq FROM nexora.tutor_conversation_reads r
                                              WHERE r.conversation_id = v.id AND r.user_id = ?), 0)) AS unread,
                   (SELECT max(m.created_at) FROM nexora.tutor_messages m WHERE m.conversation_id = v.id) AS last_message_at
              FROM nexora.tutor_conversations v
             ORDER BY coalesce((SELECT max(m.created_at) FROM nexora.tutor_messages m WHERE m.conversation_id = v.id), v.created_at) DESC, v.id
            """.trimIndent(),
            {
                setObject(1, me)
                setObject(2, me)
            },
        ) { rows ->
            ConversationSummary(
                conversation = conversation(rows),
                lastSeq = rows.getInt("last_seq"),
                unread = rows.getInt("unread"),
                lastMessageAt = rows.getTimestamp("last_message_at")?.toInstant(),
                callerIsStudent = rows.getObject("student_id", UUID::class.java) == me,
            )
        }
    }

    override fun markRead(session: TransactionalSession, conversationId: UUID, upToSeq: Int) {
        translating {
            // The trigger clamps the value to the last message and keeps it monotonic.
            session.connection.prepareStatement(
                "INSERT INTO nexora.tutor_conversation_reads (conversation_id, last_read_seq) VALUES (?, ?) " +
                    "ON CONFLICT (conversation_id, user_id) DO UPDATE SET last_read_seq = EXCLUDED.last_read_seq",
            ).use { statement ->
                statement.setObject(1, conversationId)
                statement.setInt(2, upToSeq)
                statement.executeUpdate()
            }
        }
    }

    private fun conversation(rows: ResultSet) = TutorConversation(
        id = rows.getObject("id", UUID::class.java),
        courseId = rows.getObject("course_id", UUID::class.java),
        enrollmentId = rows.getObject("enrollment_id", UUID::class.java),
        studentId = rows.getObject("student_id", UUID::class.java),
        tutorId = rows.getObject("tutor_id", UUID::class.java),
        createdAt = rows.getTimestamp("created_at").toInstant(),
    )

    private fun message(rows: ResultSet) = TutorMessage(
        conversationId = rows.getObject("conversation_id", UUID::class.java),
        seq = rows.getInt("seq"),
        senderId = rows.getObject("sender_id", UUID::class.java),
        body = rows.getString("body"),
        createdAt = rows.getTimestamp("created_at").toInstant(),
    )

    private companion object {
        const val CONVERSATION_COLUMNS = "id, course_id, enrollment_id, student_id, tutor_id, created_at"
        const val SELECT_CONVERSATION = "SELECT $CONVERSATION_COLUMNS FROM nexora.tutor_conversations"
    }
}
