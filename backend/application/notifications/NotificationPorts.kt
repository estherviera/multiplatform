package com.nexora.backend.application.notifications

import com.nexora.backend.application.persistence.TransactionalSession
import com.nexora.backend.domain.multitenant.PageRequest
import com.nexora.backend.domain.notifications.InAppNotification
import com.nexora.backend.domain.notifications.MarkAllNotificationsReadResult
import com.nexora.backend.domain.notifications.NotificationInboxPage
import com.nexora.backend.domain.notifications.NotificationPreferences
import java.util.UUID

interface NotificationRepository {
    fun listInbox(
        session: TransactionalSession,
        userId: UUID,
        unreadOnly: Boolean,
        page: PageRequest,
    ): NotificationInboxPage

    fun markRead(
        session: TransactionalSession,
        notificationId: UUID,
    ): InAppNotification?

    fun markAllRead(
        session: TransactionalSession,
        userId: UUID,
    ): MarkAllNotificationsReadResult

    fun findPreferences(
        session: TransactionalSession,
        userId: UUID,
    ): NotificationPreferences?

    fun upsertPreferences(
        session: TransactionalSession,
        preferences: NotificationPreferences,
    ): NotificationPreferences
}
