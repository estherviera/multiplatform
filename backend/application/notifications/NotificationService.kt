package com.nexora.backend.application.notifications

import com.nexora.backend.application.multitenant.DomainValidationException
import com.nexora.backend.application.multitenant.ResourceNotFoundException
import com.nexora.backend.application.multitenant.ValidationViolation
import com.nexora.backend.application.persistence.TransactionManager
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.multitenant.PageRequest
import com.nexora.backend.domain.notifications.InAppNotification
import com.nexora.backend.domain.notifications.MarkAllNotificationsReadResult
import com.nexora.backend.domain.notifications.NotificationInboxPage
import com.nexora.backend.domain.notifications.NotificationPreferences
import java.util.UUID

/**
 * Manages the caller's persistent in-app notification inbox and opt-out preferences (Phase 8D · T20).
 */
class NotificationService(
    private val transactionManager: TransactionManager,
    private val notificationRepository: NotificationRepository,
) {
    suspend fun listMyNotifications(
        principal: AuthenticatedPrincipal,
        unreadOnly: Boolean,
        page: PageRequest,
    ): NotificationInboxPage =
        transactionManager.inAuthenticatedTransaction(principal, readOnly = true) { session ->
            notificationRepository.listInbox(session, principal.userId, unreadOnly, page)
        }

    suspend fun markNotificationRead(
        principal: AuthenticatedPrincipal,
        notificationId: UUID,
    ): InAppNotification =
        transactionManager.inAuthenticatedTransaction(principal, readOnly = false) { session ->
            notificationRepository.markRead(session, notificationId)
                ?: throw ResourceNotFoundException(
                    code = "notification_not_found",
                    message = "Notification not found",
                )
        }

    suspend fun markAllNotificationsRead(
        principal: AuthenticatedPrincipal,
    ): MarkAllNotificationsReadResult =
        transactionManager.inAuthenticatedTransaction(principal, readOnly = false) { session ->
            notificationRepository.markAllRead(session, principal.userId)
        }

    suspend fun getMyPreferences(
        principal: AuthenticatedPrincipal,
    ): NotificationPreferences =
        transactionManager.inAuthenticatedTransaction(principal, readOnly = true) { session ->
            notificationRepository.findPreferences(session, principal.userId)
                ?: NotificationPreferences(userId = principal.userId)
        }

    suspend fun updateMyPreferences(
        principal: AuthenticatedPrincipal,
        inAppEnabled: Boolean?,
        invitationEventsEnabled: Boolean?,
        certificateEventsEnabled: Boolean?,
        communityEventsEnabled: Boolean?,
    ): NotificationPreferences {
        val violations = mutableListOf<ValidationViolation>()
        if (inAppEnabled == null) violations += ValidationViolation("inAppEnabled", "must be provided as boolean")
        if (invitationEventsEnabled == null) violations += ValidationViolation("invitationEventsEnabled", "must be provided as boolean")
        if (certificateEventsEnabled == null) violations += ValidationViolation("certificateEventsEnabled", "must be provided as boolean")
        if (communityEventsEnabled == null) violations += ValidationViolation("communityEventsEnabled", "must be provided as boolean")
        if (violations.isNotEmpty()) {
            throw DomainValidationException(violations)
        }
        val candidate = NotificationPreferences(
            userId = principal.userId,
            inAppEnabled = inAppEnabled!!,
            invitationEventsEnabled = invitationEventsEnabled!!,
            certificateEventsEnabled = certificateEventsEnabled!!,
            communityEventsEnabled = communityEventsEnabled!!,
        )
        return transactionManager.inAuthenticatedTransaction(principal, readOnly = false) { session ->
            notificationRepository.upsertPreferences(session, candidate)
        }
    }
}
