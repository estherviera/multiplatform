package com.nexora.backend.domain.notifications

import java.time.Instant
import java.util.UUID

enum class NotificationKind(val wireName: String) {
    COMPANY_INVITATION("company_invitation"),
    CERTIFICATE_ISSUED("certificate_issued"),
    COMMUNITY_COMMENT("community_comment"),
    COMPANY_FEED_COMMENT("company_feed_comment");

    companion object {
        fun fromWireName(value: String): NotificationKind =
            entries.firstOrNull { it.wireName == value }
                ?: error("Unknown notification kind: $value")
    }
}

enum class NotificationTargetType(val wireName: String) {
    COMPANY_INVITATION("company_invitation"),
    COURSE_CERTIFICATE("course_certificate"),
    COMMUNITY_COMMENT("community_comment"),
    COMPANY_FEED_COMMENT("company_feed_comment");

    companion object {
        fun fromWireName(value: String): NotificationTargetType =
            entries.firstOrNull { it.wireName == value }
                ?: error("Unknown notification target type: $value")
    }
}

data class InAppNotification(
    val id: UUID,
    val recipientUserId: UUID,
    val companyId: UUID?,
    val courseId: UUID?,
    val kind: NotificationKind,
    val title: String,
    val body: String,
    val targetType: NotificationTargetType,
    val targetId: String,
    val readAt: Instant?,
    val createdAt: Instant,
)

data class NotificationInboxPage(
    val items: List<InAppNotification>,
    val unreadCount: Long,
    val limit: Int,
    val offset: Int,
    val hasMore: Boolean,
)

data class NotificationPreferences(
    val userId: UUID,
    val inAppEnabled: Boolean = true,
    val invitationEventsEnabled: Boolean = true,
    val certificateEventsEnabled: Boolean = true,
    val communityEventsEnabled: Boolean = true,
    val updatedAt: Instant? = null,
)

data class MarkAllNotificationsReadResult(
    val markedCount: Int,
    val unreadCount: Long,
)
