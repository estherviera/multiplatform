package com.nexora.backend.application.companyfeed

import com.nexora.backend.application.community.CommunityPostCursor
import com.nexora.backend.application.community.CommunityService
import com.nexora.backend.application.multitenant.DomainConflictException
import com.nexora.backend.application.multitenant.DomainValidationException
import com.nexora.backend.application.multitenant.ForbiddenOperationException
import com.nexora.backend.application.multitenant.ResourceNotFoundException
import com.nexora.backend.application.multitenant.ValidationViolation
import com.nexora.backend.application.persistence.TransactionManager
import com.nexora.backend.application.persistence.TransactionalSession
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.community.ItemKind
import com.nexora.backend.domain.community.ItemStatus
import com.nexora.backend.domain.community.ReactionKind
import com.nexora.backend.domain.community.ReactionSummary
import com.nexora.backend.domain.community.ReportReason
import com.nexora.backend.domain.community.ReportResolution
import com.nexora.backend.domain.community.ReportStatus
import com.nexora.backend.domain.companyfeed.CompanyFeedItem
import com.nexora.backend.domain.companyfeed.CompanyFeedReport
import java.net.URI
import java.time.Clock
import java.util.UUID

/** The caller in a company wall: an active member of an active company, and whether they moderate it. */
data class CompanyFeedAccess(val companyId: UUID, val isMember: Boolean, val isAdmin: Boolean)

interface CompanyFeedRepository {
    /** [forWrite] takes share locks on the company and the caller's membership; read-only transactions pass false. */
    fun lockAccess(session: TransactionalSession, companyId: UUID, forWrite: Boolean): CompanyFeedAccess

    fun findItem(session: TransactionalSession, itemId: UUID): CompanyFeedItem?

    fun insertItem(session: TransactionalSession, item: CompanyFeedItem): CompanyFeedItem

    /** Newest first by creation time and ID, strictly before [before]. */
    fun listPosts(session: TransactionalSession, companyId: UUID, before: CommunityPostCursor?, limit: Int): List<CompanyFeedItem>

    fun listComments(session: TransactionalSession, postId: UUID): List<CompanyFeedItem>

    fun commentCounts(session: TransactionalSession, postIds: Collection<UUID>): Map<UUID, Int>

    fun reactionSummaries(session: TransactionalSession, itemIds: Collection<UUID>): Map<UUID, ReactionSummary>

    fun setReaction(session: TransactionalSession, itemId: UUID, kind: ReactionKind, present: Boolean)

    /** Marks the item removed (audited when a moderator removes someone else's content); false if not allowed. */
    fun removeItem(session: TransactionalSession, itemId: UUID, correlationId: String?): Boolean

    fun findOwnReport(session: TransactionalSession, itemId: UUID): CompanyFeedReport?

    fun insertReport(session: TransactionalSession, report: CompanyFeedReport): CompanyFeedReport

    fun listOpenReports(session: TransactionalSession, companyId: UUID): List<CompanyFeedReport>

    fun findReport(session: TransactionalSession, reportId: UUID): CompanyFeedReport?

    /** Closes an open report (audited); null if the caller may not resolve it. */
    fun resolveReport(session: TransactionalSession, reportId: UUID, status: ReportStatus, correlationId: String?): CompanyFeedReport?
}

data class FeedItemView(val item: CompanyFeedItem, val reactions: ReactionSummary, val commentCount: Int = 0)

data class CompanyFeedPage(val posts: List<FeedItemView>, val nextCursor: CommunityPostCursor?, val isModerator: Boolean)

data class FeedThread(val post: FeedItemView, val comments: List<FeedItemView>, val isModerator: Boolean)

/**
 * Company wall (V27), modelled on the course community: active members of an active company read and
 * write; an active `company_admin` moderates (removes content of others, resolves reports). Non-members
 * get the same 404 as for an unknown company. Comments notify the post author through the database trigger
 * that feeds the notification inbox ([com.nexora.backend.application.notifications.NotificationService]).
 */
class CompanyFeedService(
    private val transactions: TransactionManager,
    private val repository: CompanyFeedRepository,
    private val clock: Clock = Clock.systemUTC(),
) {
    suspend fun createPost(principal: AuthenticatedPrincipal, companyId: UUID, title: String?, body: String, links: List<String>): FeedItemView {
        val cleanTitle = title?.trim()?.takeIf { it.isNotEmpty() }
        val cleanBody = validate(cleanTitle, body.trim(), links, CommunityService.MAX_POST_BODY)
        return transactions.inAuthenticatedTransaction(principal) { session ->
            requireMember(repository.lockAccess(session, companyId, true))
            val item = repository.insertItem(session, CompanyFeedItem(
                UUID.randomUUID(), companyId, ItemKind.POST, null, principal.userId, cleanTitle, cleanBody, links,
                ItemStatus.VISIBLE, clock.instant(),
            ))
            FeedItemView(item, ReactionSummary.EMPTY)
        }
    }

    suspend fun addComment(principal: AuthenticatedPrincipal, postId: UUID, body: String, links: List<String>): FeedItemView {
        val cleanBody = validate(null, body.trim(), links, CommunityService.MAX_COMMENT_BODY)
        return transactions.inAuthenticatedTransaction(principal) { session ->
            val post = visibleItem(session, postId)
            if (post.kind != ItemKind.POST) throw DomainConflictException("comment_target_invalid", "Comments attach to posts")
            requireMember(repository.lockAccess(session, post.companyId, true))
            if (visibleItem(session, postId).status == ItemStatus.REMOVED) throw removed()
            val item = repository.insertItem(session, CompanyFeedItem(
                UUID.randomUUID(), post.companyId, ItemKind.COMMENT, post.id, principal.userId, null, cleanBody, links,
                ItemStatus.VISIBLE, clock.instant(),
            ))
            FeedItemView(item, ReactionSummary.EMPTY)
        }
    }

    suspend fun listPosts(principal: AuthenticatedPrincipal, companyId: UUID, before: CommunityPostCursor?, limit: Int): CompanyFeedPage {
        if (limit !in 1..CommunityService.MAX_PAGE) {
            throw DomainValidationException(listOf(ValidationViolation("limit", "must be 1..${CommunityService.MAX_PAGE}")))
        }
        return transactions.inAuthenticatedTransaction(principal, readOnly = true) { session ->
            val access = requireMember(repository.lockAccess(session, companyId, false))
            val window = repository.listPosts(session, companyId, before, limit + 1)
            val posts = window.take(limit)
            val next = if (window.size > limit) posts.last().let { CommunityPostCursor(it.createdAt, it.id) } else null
            CompanyFeedPage(views(session, posts), next, access.isAdmin)
        }
    }

    suspend fun getThread(principal: AuthenticatedPrincipal, postId: UUID): FeedThread =
        transactions.inAuthenticatedTransaction(principal, readOnly = true) { session ->
            val post = visibleItem(session, postId)
            if (post.kind != ItemKind.POST) throw ResourceNotFoundException("post_not_found", "Post not found")
            val access = requireMember(repository.lockAccess(session, post.companyId, false))
            val all = views(session, listOf(post) + repository.listComments(session, post.id))
            FeedThread(all.first(), all.drop(1), access.isAdmin)
        }

    suspend fun setReaction(principal: AuthenticatedPrincipal, itemId: UUID, kind: ReactionKind, present: Boolean): ReactionSummary =
        transactions.inAuthenticatedTransaction(principal) { session ->
            val item = visibleItem(session, itemId)
            requireMember(repository.lockAccess(session, item.companyId, true))
            if (item.status == ItemStatus.REMOVED) throw removed()
            repository.setReaction(session, item.id, kind, present)
            repository.reactionSummaries(session, listOf(item.id))[item.id] ?: ReactionSummary.EMPTY
        }

    /** The author or a company administrator removes content; repeated removal is a no-op. */
    suspend fun removeItem(principal: AuthenticatedPrincipal, itemId: UUID, correlationId: String?) {
        transactions.inAuthenticatedTransaction(principal) { session ->
            val item = visibleItem(session, itemId)
            val access = requireMember(repository.lockAccess(session, item.companyId, true))
            if (item.authorId != principal.userId && !access.isAdmin) throw removalForbidden()
            if (item.status != ItemStatus.REMOVED && !repository.removeItem(session, item.id, correlationId)) throw removalForbidden()
        }
    }

    suspend fun report(principal: AuthenticatedPrincipal, itemId: UUID, reason: ReportReason, details: String?): CompanyFeedReport {
        val cleanDetails = details?.trim()?.takeIf { it.isNotEmpty() }
        if ((cleanDetails?.length ?: 0) > CommunityService.MAX_REPORT_DETAILS) {
            throw DomainValidationException(listOf(ValidationViolation("details", "at most ${CommunityService.MAX_REPORT_DETAILS} characters")))
        }
        return transactions.inAuthenticatedTransaction(principal) { session ->
            val item = visibleItem(session, itemId)
            requireMember(repository.lockAccess(session, item.companyId, true))
            if (item.authorId == principal.userId) throw DomainConflictException("cannot_report_own_item", "You cannot report your own content")
            if (item.status == ItemStatus.REMOVED) throw removed()
            if (repository.findOwnReport(session, item.id) != null) {
                throw DomainConflictException("already_reported", "You already reported this content")
            }
            repository.insertReport(session, CompanyFeedReport(
                UUID.randomUUID(), item.id, item.companyId, principal.userId, reason, cleanDetails, ReportStatus.OPEN, clock.instant(),
            ))
        }
    }

    suspend fun listReports(principal: AuthenticatedPrincipal, companyId: UUID): List<CompanyFeedReport> =
        transactions.inAuthenticatedTransaction(principal, readOnly = true) { session ->
            requireModerator(requireMember(repository.lockAccess(session, companyId, false)))
            repository.listOpenReports(session, companyId)
        }

    suspend fun resolveReport(
        principal: AuthenticatedPrincipal,
        reportId: UUID,
        resolution: ReportResolution,
        correlationId: String?,
    ): CompanyFeedReport = transactions.inAuthenticatedTransaction(principal) { session ->
        val report = repository.findReport(session, reportId) ?: throw ResourceNotFoundException("report_not_found", "Report not found")
        requireModerator(requireMember(repository.lockAccess(session, report.companyId, true)))
        if (report.status != ReportStatus.OPEN) throw DomainConflictException("report_already_resolved", "Report already resolved")
        if (resolution == ReportResolution.REMOVE_CONTENT) {
            val item = repository.findItem(session, report.itemId)
            if (item != null && item.status != ItemStatus.REMOVED) repository.removeItem(session, item.id, correlationId)
        }
        val status = if (resolution == ReportResolution.DISMISS) ReportStatus.DISMISSED else ReportStatus.ACTIONED
        repository.resolveReport(session, report.id, status, correlationId)
            ?: throw ForbiddenOperationException("report_forbidden", "Only a company administrator can resolve reports")
    }

    private fun visibleItem(session: TransactionalSession, itemId: UUID): CompanyFeedItem =
        repository.findItem(session, itemId) ?: throw ResourceNotFoundException("item_not_found", "Content not found")

    private fun views(session: TransactionalSession, items: List<CompanyFeedItem>): List<FeedItemView> {
        val reactions = repository.reactionSummaries(session, items.map { it.id })
        val counts = repository.commentCounts(session, items.filter { it.kind == ItemKind.POST }.map { it.id })
        return items.map { FeedItemView(it, reactions[it.id] ?: ReactionSummary.EMPTY, counts[it.id] ?: 0) }
    }

    private fun requireMember(access: CompanyFeedAccess): CompanyFeedAccess =
        access.takeIf { it.isMember } ?: throw ResourceNotFoundException("company_not_found", "Company not found")

    private fun requireModerator(access: CompanyFeedAccess) {
        if (!access.isAdmin) throw ForbiddenOperationException("moderation_forbidden", "Only company administrators can moderate")
    }

    private fun removed() = DomainConflictException("item_removed", "This content was removed")

    private fun removalForbidden() = ForbiddenOperationException("removal_forbidden", "Only the author or an administrator can remove this")

    private fun validate(title: String?, body: String, links: List<String>, maxBody: Int): String {
        val violations = mutableListOf<ValidationViolation>()
        if (title != null && title.length > CommunityService.MAX_TITLE) {
            violations += ValidationViolation("title", "must have 1..${CommunityService.MAX_TITLE} characters")
        }
        if (body.length !in 1..maxBody) violations += ValidationViolation("body", "must have 1..$maxBody characters")
        if (links.size > CommunityService.MAX_LINKS) violations += ValidationViolation("links", "at most ${CommunityService.MAX_LINKS} links")
        links.forEachIndexed { index, link ->
            if (!isSafeHttpsUrl(link)) {
                violations += ValidationViolation("links[$index]", "must be an https URL up to ${CommunityService.MAX_LINK_LENGTH} characters")
            }
        }
        if (violations.isNotEmpty()) throw DomainValidationException(violations)
        return body
    }

    companion object {
        fun isSafeHttpsUrl(link: String, maxLength: Int = CommunityService.MAX_LINK_LENGTH): Boolean {
            if (link.length > maxLength || link.any { it.isWhitespace() || it.isISOControl() }) return false
            val uri = runCatching { URI(link) }.getOrNull() ?: return false
            return uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.rawUserInfo == null
        }
    }
}
