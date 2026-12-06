package com.nexora.backend.adapter.persistence.postgres

import com.nexora.backend.application.multitenant.DomainConflictException
import com.nexora.backend.application.multitenant.ForbiddenOperationException
import com.nexora.backend.application.notifications.NotificationRepository
import com.nexora.backend.application.persistence.TransactionalSession
import com.nexora.backend.domain.multitenant.PageRequest
import com.nexora.backend.domain.notifications.InAppNotification
import com.nexora.backend.domain.notifications.MarkAllNotificationsReadResult
import com.nexora.backend.domain.notifications.NotificationInboxPage
import com.nexora.backend.domain.notifications.NotificationKind
import com.nexora.backend.domain.notifications.NotificationPreferences
import com.nexora.backend.domain.notifications.NotificationTargetType
import java.sql.ResultSet
import java.time.OffsetDateTime
import java.util.UUID
import org.postgresql.util.PSQLException

class PostgresNotificationRepository : NotificationRepository {
    override fun listInbox(
        session: TransactionalSession,
        userId: UUID,
        unreadOnly: Boolean,
        page: PageRequest,
    ): NotificationInboxPage {
        val unreadCount = session.connection.prepareStatement(COUNT_UNREAD_SQL).use { stmt ->
            stmt.setObject(1, userId)
            stmt.executeQuery().use { rs ->
                rs.next()
                rs.getLong(1)
            }
        }
        val sql = if (unreadOnly) LIST_UNREAD_SQL else LIST_ALL_SQL
        val rows = session.connection.prepareStatement(sql).use { stmt ->
            stmt.setObject(1, userId)
            stmt.setInt(2, page.limit + 1)
            stmt.setInt(3, page.offset)
            stmt.executeQuery().use { rs ->
                buildList {
                    while (rs.next()) add(mapNotification(rs))
                }
            }
        }
        val hasMore = rows.size > page.limit
        return NotificationInboxPage(
            items = if (hasMore) rows.take(page.limit) else rows,
            unreadCount = unreadCount,
            limit = page.limit,
            offset = page.offset,
            hasMore = hasMore,
        )
    }

    override fun markRead(
        session: TransactionalSession,
        notificationId: UUID,
    ): InAppNotification? = translating {
        session.connection.prepareStatement(MARK_READ_SQL).use { stmt ->
            stmt.setObject(1, notificationId)
            stmt.executeQuery().use { rs ->
                if (rs.next()) mapNotification(rs) else null
            }
        }
    }

    override fun markAllRead(
        session: TransactionalSession,
        userId: UUID,
    ): MarkAllNotificationsReadResult = translating {
        val markedCount = session.connection.prepareStatement(MARK_ALL_READ_SQL).use { stmt ->
            stmt.executeQuery().use { rs ->
                rs.next()
                rs.getInt(1)
            }
        }
        val unreadCount = session.connection.prepareStatement(COUNT_UNREAD_SQL).use { stmt ->
            stmt.setObject(1, userId)
            stmt.executeQuery().use { rs ->
                rs.next()
                rs.getLong(1)
            }
        }
        MarkAllNotificationsReadResult(markedCount = markedCount, unreadCount = unreadCount)
    }

    override fun findPreferences(
        session: TransactionalSession,
        userId: UUID,
    ): NotificationPreferences? = session.connection.prepareStatement(FIND_PREFERENCES_SQL).use { stmt ->
        stmt.setObject(1, userId)
        stmt.executeQuery().use { rs ->
            if (rs.next()) mapPreferences(rs) else null
        }
    }

    override fun upsertPreferences(
        session: TransactionalSession,
        preferences: NotificationPreferences,
    ): NotificationPreferences = translating {
        session.connection.prepareStatement(UPSERT_PREFERENCES_SQL).use { stmt ->
            stmt.setObject(1, preferences.userId)
            stmt.setBoolean(2, preferences.inAppEnabled)
            stmt.setBoolean(3, preferences.invitationEventsEnabled)
            stmt.setBoolean(4, preferences.certificateEventsEnabled)
            stmt.setBoolean(5, preferences.communityEventsEnabled)
            stmt.executeQuery().use { rs ->
                rs.next()
                mapPreferences(rs)
            }
        }
    }

    private fun mapNotification(rs: ResultSet): InAppNotification = InAppNotification(
        id = rs.getObject("id", UUID::class.java),
        recipientUserId = rs.getObject("recipient_user_id", UUID::class.java),
        companyId = rs.getObject("company_id", UUID::class.java),
        courseId = rs.getObject("course_id", UUID::class.java),
        kind = NotificationKind.fromWireName(rs.getString("kind")),
        title = rs.getString("title"),
        body = rs.getString("body"),
        targetType = NotificationTargetType.fromWireName(rs.getString("target_type")),
        targetId = rs.getString("target_id"),
        readAt = rs.getObject("read_at", OffsetDateTime::class.java)?.toInstant(),
        createdAt = rs.getObject("created_at", OffsetDateTime::class.java).toInstant(),
    )

    private fun mapPreferences(rs: ResultSet): NotificationPreferences = NotificationPreferences(
        userId = rs.getObject("user_id", UUID::class.java),
        inAppEnabled = rs.getBoolean("in_app_enabled"),
        invitationEventsEnabled = rs.getBoolean("invitation_events_enabled"),
        certificateEventsEnabled = rs.getBoolean("certificate_events_enabled"),
        communityEventsEnabled = rs.getBoolean("community_events_enabled"),
        updatedAt = rs.getObject("updated_at", OffsetDateTime::class.java)?.toInstant(),
    )

    private fun <T> translating(block: () -> T): T = try {
        block()
    } catch (ex: PSQLException) {
        when (ex.sqlState) {
            "23503" -> throw DomainConflictException(
                code = "profile_required",
                message = "Create your user profile before saving notification preferences",
            )
            "42501" -> throw ForbiddenOperationException("notification_forbidden", "Access denied")
            else -> throw ex
        }
    }

    private companion object {
        const val COLUMNS = """
            id, recipient_user_id, company_id, course_id, kind, title, body,
            target_type, target_id, read_at, created_at
        """

        const val COUNT_UNREAD_SQL = """
            SELECT count(*)::bigint
            FROM nexora.notifications
            WHERE recipient_user_id = ?::uuid
              AND read_at IS NULL
        """

        const val LIST_ALL_SQL = """
            SELECT $COLUMNS
            FROM nexora.notifications
            WHERE recipient_user_id = ?::uuid
            ORDER BY created_at DESC, id ASC
            LIMIT ? OFFSET ?
        """

        const val LIST_UNREAD_SQL = """
            SELECT $COLUMNS
            FROM nexora.notifications
            WHERE recipient_user_id = ?::uuid
              AND read_at IS NULL
            ORDER BY created_at DESC, id ASC
            LIMIT ? OFFSET ?
        """

        const val MARK_READ_SQL = """
            SELECT $COLUMNS
            FROM nexora.mark_notification_read(?::uuid)
        """

        const val MARK_ALL_READ_SQL = """
            SELECT nexora.mark_all_notifications_read()
        """

        const val FIND_PREFERENCES_SQL = """
            SELECT user_id, in_app_enabled, invitation_events_enabled,
                   certificate_events_enabled, community_events_enabled, updated_at
            FROM nexora.notification_preferences
            WHERE user_id = ?::uuid
        """

        const val UPSERT_PREFERENCES_SQL = """
            INSERT INTO nexora.notification_preferences (
                user_id,
                in_app_enabled,
                invitation_events_enabled,
                certificate_events_enabled,
                community_events_enabled,
                updated_at
            )
            VALUES (?::uuid, ?, ?, ?, ?, now())
            ON CONFLICT (user_id) DO UPDATE
            SET in_app_enabled = EXCLUDED.in_app_enabled,
                invitation_events_enabled = EXCLUDED.invitation_events_enabled,
                certificate_events_enabled = EXCLUDED.certificate_events_enabled,
                community_events_enabled = EXCLUDED.community_events_enabled,
                updated_at = now()
            RETURNING user_id, in_app_enabled, invitation_events_enabled,
                      certificate_events_enabled, community_events_enabled, updated_at
        """
    }
}
