package com.nexora.backend.application.community

import com.nexora.backend.application.multitenant.DomainConflictException
import com.nexora.backend.application.multitenant.DomainValidationException
import com.nexora.backend.application.multitenant.ForbiddenOperationException
import com.nexora.backend.application.multitenant.ResourceNotFoundException
import com.nexora.backend.application.multitenant.ValidationViolation
import com.nexora.backend.application.persistence.TransactionManager
import com.nexora.backend.application.persistence.TransactionalSession
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.community.CommunityItem
import com.nexora.backend.domain.community.ContentReport
import com.nexora.backend.domain.community.ItemKind
import com.nexora.backend.domain.community.ItemStatus
import com.nexora.backend.domain.community.ReactionKind
import com.nexora.backend.domain.community.ReactionSummary
import com.nexora.backend.domain.community.ReportReason
import com.nexora.backend.domain.community.ReportResolution
import com.nexora.backend.domain.community.ReportStatus
import java.net.URI
import java.time.Clock
import java.time.Instant
import java.util.UUID

data class ItemView(val item: CommunityItem, val reactions: ReactionSummary, val commentCount: Int = 0)

data class CommunityFeedPage(val posts: List<ItemView>, val nextCursor: CommunityPostCursor?)

data class PostThread(val post: ItemView, val comments: List<ItemView>, val canWrite: Boolean, val isModerator: Boolean)

/**
 * Phase 6 (community): one community per course, shared by its enrolled students and its assigned
 * trainers, who act as moderators. Archived or suspended courses stay readable but accept no new
 * content. Every write re-checks the caller's role under a share lock on the course.
 */
class CommunityService(
    private val transactionManager: TransactionManager,
    private val repository: CommunityRepository,
    private val clock: Clock = Clock.systemUTC(),
) {
    suspend fun createPost(
        principal: AuthenticatedPrincipal,
        courseId: UUID,
        title: String,
        body: String,
        links: List<String>,
    ): ItemView {
        val clean = validate(title.trim(), body.trim(), links, MAX_POST_BODY)
        return transactionManager.inAuthenticatedTransaction(principal) { session ->
            requireWriter(repository.lockAccess(session, courseId, true))
            val item = repository.insertItem(session, CommunityItem(
                UUID.randomUUID(), courseId, ItemKind.POST, null, principal.userId, title.trim(), clean, links,
                ItemStatus.VISIBLE, clock.instant(),
            ))
            ItemView(item, ReactionSummary.EMPTY)
        }
    }

    suspend fun addComment(principal: AuthenticatedPrincipal, postId: UUID, body: String, links: List<String>): ItemView {
        val clean = validate(null, body.trim(), links, MAX_COMMENT_BODY)
        return transactionManager.inAuthenticatedTransaction(principal) { session ->
            val post = visibleItem(session, postId)
            if (post.kind != ItemKind.POST) throw DomainConflictException("comment_target_invalid", "Comments attach to posts")
            requireWriter(repository.lockAccess(session, post.courseId, true))
            // Re-read under the course lock: a removal committed meanwhile must stop new comments.
            if (visibleItem(session, postId).status == ItemStatus.REMOVED) throw removed()
            val item = repository.insertItem(session, CommunityItem(
                UUID.randomUUID(), post.courseId, ItemKind.COMMENT, post.id, principal.userId, null, clean, links,
                ItemStatus.VISIBLE, clock.instant(),
            ))
            ItemView(item, ReactionSummary.EMPTY)
        }
    }

    suspend fun listPosts(
        principal: AuthenticatedPrincipal,
        courseId: UUID,
        before: CommunityPostCursor?,
        limit: Int,
    ): CommunityFeedPage {
        if (limit !in 1..MAX_PAGE) throw DomainValidationException(listOf(ValidationViolation("limit", "must be 1..$MAX_PAGE")))
        return transactionManager.inAuthenticatedTransaction(principal, readOnly = true) { session ->
            requireReader(repository.lockAccess(session, courseId, false))
            val window = repository.listPosts(session, courseId, before, limit + 1)
            val posts = window.take(limit)
            val nextCursor = if (window.size > limit) {
                posts.last().let { CommunityPostCursor(it.createdAt, it.id) }
            } else null
            CommunityFeedPage(views(session, posts), nextCursor)
        }
    }

    suspend fun getThread(principal: AuthenticatedPrincipal, postId: UUID): PostThread =
        transactionManager.inAuthenticatedTransaction(principal, readOnly = true) { session ->
            val post = visibleItem(session, postId)
            if (post.kind != ItemKind.POST) throw ResourceNotFoundException("post_not_found", "Post not found")
            val access = requireReader(repository.lockAccess(session, post.courseId, false))
            val comments = repository.listComments(session, post.id)
            val all = views(session, listOf(post) + comments)
            PostThread(all.first(), all.drop(1), access.canWrite, access.isModerator)
        }

    suspend fun setReaction(principal: AuthenticatedPrincipal, itemId: UUID, kind: ReactionKind, present: Boolean): ReactionSummary =
        transactionManager.inAuthenticatedTransaction(principal) { session ->
            val item = visibleItem(session, itemId)
            requireWriter(repository.lockAccess(session, item.courseId, true))
            if (item.status == ItemStatus.REMOVED) throw removed()
            repository.setReaction(session, item.id, kind, present)
            repository.reactionSummaries(session, listOf(item.id))[item.id] ?: ReactionSummary.EMPTY
        }

    /** The author or a moderator removes content. Removal stays possible on archived courses. */
    suspend fun removeItem(principal: AuthenticatedPrincipal, itemId: UUID) {
        transactionManager.inAuthenticatedTransaction(principal) { session ->
            val item = visibleItem(session, itemId)
            val access = requireReader(repository.lockAccess(session, item.courseId, true))
            if (item.authorId != principal.userId && !access.isModerator) {
                throw ForbiddenOperationException("removal_forbidden", "Only the author or a moderator can remove this")
            }
            if (item.status != ItemStatus.REMOVED) {
                repository.removeItem(session, item.id, clock.instant())
                    ?: throw ForbiddenOperationException("removal_forbidden", "Only the author or a moderator can remove this")
            }
        }
    }

    suspend fun report(
        principal: AuthenticatedPrincipal,
        itemId: UUID,
        reason: ReportReason,
        details: String?,
    ): ContentReport {
        val cleanDetails = details?.trim()?.takeIf { it.isNotEmpty() }
        if ((cleanDetails?.length ?: 0) > MAX_REPORT_DETAILS) {
            throw DomainValidationException(listOf(ValidationViolation("details", "at most $MAX_REPORT_DETAILS characters")))
        }
        return transactionManager.inAuthenticatedTransaction(principal) { session ->
            val item = visibleItem(session, itemId)
            requireWriter(repository.lockAccess(session, item.courseId, true))
            if (item.authorId == principal.userId) {
                throw DomainConflictException("cannot_report_own_item", "You cannot report your own content")
            }
            if (item.status == ItemStatus.REMOVED) throw removed()
            if (repository.findOwnReport(session, item.id) != null) {
                throw DomainConflictException("already_reported", "You already reported this content")
            }
            repository.insertReport(session, ContentReport(
                UUID.randomUUID(), item.id, item.courseId, principal.userId, reason, cleanDetails, ReportStatus.OPEN, clock.instant(),
            ))
        }
    }

    suspend fun listReports(principal: AuthenticatedPrincipal, courseId: UUID): List<ContentReport> =
        transactionManager.inAuthenticatedTransaction(principal, readOnly = true) { session ->
            requireModerator(requireReader(repository.lockAccess(session, courseId, false)))
            repository.listOpenReports(session, courseId)
        }

    suspend fun resolveReport(principal: AuthenticatedPrincipal, reportId: UUID, resolution: ReportResolution): ContentReport =
        transactionManager.inAuthenticatedTransaction(principal) { session ->
            val report = repository.findReport(session, reportId)
                ?: throw ResourceNotFoundException("report_not_found", "Report not found")
            requireModerator(requireReader(repository.lockAccess(session, report.courseId, true)))
            if (report.status != ReportStatus.OPEN) throw DomainConflictException("report_already_resolved", "Report already resolved")
            val now = clock.instant()
            if (resolution == ReportResolution.REMOVE_CONTENT) {
                val item = repository.findItem(session, report.itemId)
                if (item != null && item.status != ItemStatus.REMOVED) repository.removeItem(session, item.id, now)
            }
            val status = if (resolution == ReportResolution.DISMISS) ReportStatus.DISMISSED else ReportStatus.ACTIONED
            repository.resolveReport(session, report.id, status, now)
                ?: throw ForbiddenOperationException("report_forbidden", "Only a moderator can resolve reports")
        }

    private fun visibleItem(session: TransactionalSession, itemId: UUID): CommunityItem =
        repository.findItem(session, itemId) ?: throw ResourceNotFoundException("item_not_found", "Content not found")

    private fun views(session: TransactionalSession, items: List<CommunityItem>): List<ItemView> {
        val reactions = repository.reactionSummaries(session, items.map { it.id })
        val counts = repository.commentCounts(session, items.filter { it.kind == ItemKind.POST }.map { it.id })
        return items.map { ItemView(it, reactions[it.id] ?: ReactionSummary.EMPTY, counts[it.id] ?: 0) }
    }

    private fun requireReader(access: CommunityAccess?): CommunityAccess =
        access?.takeIf { it.canRead } ?: throw ResourceNotFoundException("community_not_found", "Community not found")

    private fun requireWriter(access: CommunityAccess?): CommunityAccess {
        val reader = requireReader(access)
        if (!reader.canWrite) throw DomainConflictException("community_read_only", "This community no longer accepts new content")
        return reader
    }

    private fun requireModerator(access: CommunityAccess) {
        if (!access.isModerator) throw ForbiddenOperationException("moderation_forbidden", "Only the course trainers can moderate")
    }

    private fun removed() = DomainConflictException("item_removed", "This content was removed")

    private fun validate(title: String?, body: String, links: List<String>, maxBody: Int): String {
        val violations = mutableListOf<ValidationViolation>()
        if (title != null && title.length !in 1..MAX_TITLE) violations += ValidationViolation("title", "must have 1..$MAX_TITLE characters")
        if (body.length !in 1..maxBody) violations += ValidationViolation("body", "must have 1..$maxBody characters")
        if (links.size > MAX_LINKS) violations += ValidationViolation("links", "at most $MAX_LINKS links")
        links.forEachIndexed { index, link ->
            if (!isSafeLink(link)) violations += ValidationViolation("links[$index]", "must be an https URL up to $MAX_LINK_LENGTH characters")
        }
        if (violations.isNotEmpty()) throw DomainValidationException(violations)
        return body
    }

    private fun isSafeLink(link: String): Boolean {
        if (link.length > MAX_LINK_LENGTH || link.any { it.isWhitespace() || it.isISOControl() }) return false
        val uri = runCatching { URI(link) }.getOrNull() ?: return false
        return uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.rawUserInfo == null
    }

    companion object {
        const val MAX_TITLE = 200
        const val MAX_POST_BODY = 10_000
        const val MAX_COMMENT_BODY = 4_000
        const val MAX_LINKS = 5
        const val MAX_LINK_LENGTH = 2_048
        const val MAX_REPORT_DETAILS = 500
        const val MAX_PAGE = 100
    }
}
