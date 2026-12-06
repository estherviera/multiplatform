package com.nexora.backend.adapter.http.ktor

import com.nexora.backend.application.notifications.NotificationService
import com.nexora.backend.domain.notifications.InAppNotification
import com.nexora.backend.domain.notifications.NotificationPreferences
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import java.time.Instant
import java.util.UUID

data class InAppNotificationResponse(
    val id: UUID,
    val recipientUserId: UUID,
    val companyId: UUID? = null,
    val courseId: UUID? = null,
    val kind: String,
    val title: String,
    val body: String,
    val targetType: String,
    val targetId: String,
    val readAt: Instant? = null,
    val createdAt: Instant,
)

data class NotificationInboxResponse(
    val items: List<InAppNotificationResponse>,
    val unreadCount: Long,
    val limit: Int,
    val offset: Int,
    val hasMore: Boolean,
)

data class MarkAllNotificationsReadResponse(
    val markedCount: Int,
    val unreadCount: Long,
)

data class UpdateNotificationPreferencesRequest(
    val inAppEnabled: Boolean? = null,
    val invitationEventsEnabled: Boolean? = null,
    val certificateEventsEnabled: Boolean? = null,
    val communityEventsEnabled: Boolean? = null,
)

data class NotificationPreferencesResponse(
    val userId: UUID,
    val inAppEnabled: Boolean,
    val invitationEventsEnabled: Boolean,
    val certificateEventsEnabled: Boolean,
    val communityEventsEnabled: Boolean,
    val updatedAt: Instant? = null,
)

internal fun Route.registerNotificationRoutes(
    notificationService: NotificationService?,
) {
    authenticate(NEXORA_JWT_AUTH) {
        get("/api/v1/me/notifications") {
            val principal = call.requireVerifiedPrincipal()
            val unreadOnly = when (call.request.queryParameters["unreadOnly"]?.lowercase()) {
                null, "false" -> false
                "true" -> true
                else -> throw BadRequestApiException(
                    code = "invalid_unread_only",
                    message = "Query parameter unreadOnly must be true or false",
                )
            }
            val page = call.parsePageRequest()
            val service = notificationService ?: throw persistenceUnavailable()
            val result = service.listMyNotifications(principal, unreadOnly, page)
            call.response.header(HttpHeaders.CacheControl, "no-store")
            call.respond(
                HttpStatusCode.OK,
                NotificationInboxResponse(
                    items = result.items.map { it.toResponse() },
                    unreadCount = result.unreadCount,
                    limit = result.limit,
                    offset = result.offset,
                    hasMore = result.hasMore,
                ),
            )
        }

        post("/api/v1/me/notifications/read-all") {
            val principal = call.requireVerifiedPrincipal()
            val service = notificationService ?: throw persistenceUnavailable()
            val result = service.markAllNotificationsRead(principal)
            call.response.header(HttpHeaders.CacheControl, "no-store")
            call.respond(
                HttpStatusCode.OK,
                MarkAllNotificationsReadResponse(
                    markedCount = result.markedCount,
                    unreadCount = result.unreadCount,
                ),
            )
        }

        post("/api/v1/me/notifications/{notificationId}/read") {
            val principal = call.requireVerifiedPrincipal()
            val notificationId = call.parseCanonicalUuidParam(
                "notificationId",
                "invalid_notification_id",
                "Invalid notification identifier",
            )
            val service = notificationService ?: throw persistenceUnavailable()
            val updated = service.markNotificationRead(principal, notificationId)
            call.response.header(HttpHeaders.CacheControl, "no-store")
            call.respond(HttpStatusCode.OK, updated.toResponse())
        }

        get("/api/v1/me/notification-preferences") {
            val principal = call.requireVerifiedPrincipal()
            val service = notificationService ?: throw persistenceUnavailable()
            val preferences = service.getMyPreferences(principal)
            call.response.header(HttpHeaders.CacheControl, "no-store")
            call.respond(HttpStatusCode.OK, preferences.toResponse())
        }

        put("/api/v1/me/notification-preferences") {
            val principal = call.requireVerifiedPrincipal()
            val request = call.receiveBoundedJson(UpdateNotificationPreferencesRequest::class.java)
            val service = notificationService ?: throw persistenceUnavailable()
            val updated = service.updateMyPreferences(
                principal = principal,
                inAppEnabled = request.inAppEnabled,
                invitationEventsEnabled = request.invitationEventsEnabled,
                certificateEventsEnabled = request.certificateEventsEnabled,
                communityEventsEnabled = request.communityEventsEnabled,
            )
            call.response.header(HttpHeaders.CacheControl, "no-store")
            call.respond(HttpStatusCode.OK, updated.toResponse())
        }
    }
}

private fun InAppNotification.toResponse() = InAppNotificationResponse(
    id = id,
    recipientUserId = recipientUserId,
    companyId = companyId,
    courseId = courseId,
    kind = kind.wireName,
    title = title,
    body = body,
    targetType = targetType.wireName,
    targetId = targetId,
    readAt = readAt,
    createdAt = createdAt,
)

private fun NotificationPreferences.toResponse() = NotificationPreferencesResponse(
    userId = userId,
    inAppEnabled = inAppEnabled,
    invitationEventsEnabled = invitationEventsEnabled,
    certificateEventsEnabled = certificateEventsEnabled,
    communityEventsEnabled = communityEventsEnabled,
    updatedAt = updatedAt,
)
