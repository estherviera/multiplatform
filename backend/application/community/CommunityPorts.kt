package com.nexora.backend.application.community

import com.nexora.backend.application.persistence.TransactionalSession
import com.nexora.backend.domain.community.CommunityItem
import com.nexora.backend.domain.community.ContentReport
import com.nexora.backend.domain.community.ReactionKind
import com.nexora.backend.domain.community.ReactionSummary
import com.nexora.backend.domain.community.ReportStatus
import com.nexora.backend.domain.courses.CourseStatus
import java.time.Instant
import java.util.UUID

/**
 * What the caller is in a course community: an enrolled student, an assigned active trainer (moderator),
 * or neither. The course row is locked in share mode so archiving cannot interleave with a write.
 */
data class CommunityAccess(
    val courseId: UUID,
    val courseStatus: CourseStatus,
    val companyActive: Boolean,
    val isStudent: Boolean,
    val isModerator: Boolean,
) {
    val canRead: Boolean get() = isStudent || isModerator
    val canWrite: Boolean get() = canRead && courseStatus == CourseStatus.PUBLISHED && companyActive
}

data class CommunityPostCursor(val createdAt: Instant, val id: UUID? = null)

interface CommunityRepository {
    /** [forWrite] takes the share lock; read-only transactions pass false because they cannot lock rows. */
    fun lockAccess(session: TransactionalSession, courseId: UUID, forWrite: Boolean): CommunityAccess?

    fun findItem(session: TransactionalSession, itemId: UUID): CommunityItem?

    fun insertItem(session: TransactionalSession, item: CommunityItem): CommunityItem

    /** Newest first, ordered by creation time and ID. A cursor without an ID uses the legacy timestamp cutoff. */
    fun listPosts(session: TransactionalSession, courseId: UUID, before: CommunityPostCursor?, limit: Int): List<CommunityItem>

    fun listComments(session: TransactionalSession, postId: UUID): List<CommunityItem>

    fun commentCounts(session: TransactionalSession, postIds: Collection<UUID>): Map<UUID, Int>

    /** Reaction totals and the caller's own reactions per item. */
    fun reactionSummaries(session: TransactionalSession, itemIds: Collection<UUID>): Map<UUID, ReactionSummary>

    fun setReaction(session: TransactionalSession, itemId: UUID, kind: ReactionKind, present: Boolean)

    /** Marks the item removed; returns the stored item, or null if the caller may not remove it. */
    fun removeItem(session: TransactionalSession, itemId: UUID, removedAt: Instant): CommunityItem?

    fun findOwnReport(session: TransactionalSession, itemId: UUID): ContentReport?

    fun insertReport(session: TransactionalSession, report: ContentReport): ContentReport

    fun listOpenReports(session: TransactionalSession, courseId: UUID): List<ContentReport>

    fun findReport(session: TransactionalSession, reportId: UUID): ContentReport?

    fun resolveReport(session: TransactionalSession, reportId: UUID, status: ReportStatus, resolvedAt: Instant): ContentReport?
}
