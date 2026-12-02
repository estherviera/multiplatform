package com.nexora.backend.domain.community

import java.time.Instant
import java.util.UUID

enum class ItemKind { POST, COMMENT }

enum class ItemStatus { VISIBLE, REMOVED }

enum class ReactionKind { LIKE, USEFUL, INSIGHTFUL }

enum class ReportReason { SPAM, ABUSE, OFF_TOPIC, OTHER }

enum class ReportStatus { OPEN, DISMISSED, ACTIONED }

enum class ReportResolution { DISMISS, REMOVE_CONTENT }

/**
 * A post or a comment of a course community. Comments hang directly from a post (one level only).
 * A removed item keeps its text for moderation evidence, but clients never receive it.
 */
data class CommunityItem(
    val id: UUID,
    val courseId: UUID,
    val kind: ItemKind,
    val parentId: UUID?,
    val authorId: UUID,
    val title: String?,
    val body: String,
    val links: List<String>,
    val status: ItemStatus,
    val createdAt: Instant,
    val removedBy: UUID? = null,
    val removedAt: Instant? = null,
)

data class ReactionSummary(val counts: Map<ReactionKind, Int>, val mine: Set<ReactionKind>) {
    companion object {
        val EMPTY = ReactionSummary(emptyMap(), emptySet())
    }
}

data class ContentReport(
    val id: UUID,
    val itemId: UUID,
    val courseId: UUID,
    val reporterId: UUID,
    val reason: ReportReason,
    val details: String?,
    val status: ReportStatus,
    val createdAt: Instant,
    val resolvedBy: UUID? = null,
    val resolvedAt: Instant? = null,
)

/** One tutoring channel between an enrolled student and one trainer assigned to the course. */
data class TutorConversation(
    val id: UUID,
    val courseId: UUID,
    val enrollmentId: UUID,
    val studentId: UUID,
    val tutorId: UUID,
    val createdAt: Instant,
)

data class TutorMessage(
    val conversationId: UUID,
    val seq: Int,
    val senderId: UUID,
    val body: String,
    val createdAt: Instant,
)
