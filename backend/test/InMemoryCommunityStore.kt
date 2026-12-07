package com.nexora.backend

import com.nexora.backend.application.community.CommunityAccess
import com.nexora.backend.application.community.CommunityPostCursor
import com.nexora.backend.application.community.CommunityRepository
import com.nexora.backend.application.persistence.TransactionManager
import com.nexora.backend.application.persistence.TransactionalSession
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.community.CommunityItem
import com.nexora.backend.domain.community.ContentReport
import com.nexora.backend.domain.community.ItemKind
import com.nexora.backend.domain.community.ItemStatus
import com.nexora.backend.domain.community.ReactionKind
import com.nexora.backend.domain.community.ReactionSummary
import com.nexora.backend.domain.community.ReportStatus
import com.nexora.backend.domain.courses.CourseStatus
import java.sql.Connection
import java.time.Instant
import java.util.UUID

/** Single-threaded community store whose transactions restore the previous state when the block throws. */
class InMemoryCommunityStore : CommunityRepository {
    data class CourseState(var status: CourseStatus, var companyActive: Boolean = true)

    val courses = mutableMapOf<UUID, CourseState>()
    val students = mutableSetOf<Pair<UUID, UUID>>()
    val moderators = mutableSetOf<Pair<UUID, UUID>>()
    var items = linkedMapOf<UUID, CommunityItem>()
    var reactions = mutableSetOf<Triple<UUID, UUID, ReactionKind>>()
    var reports = linkedMapOf<UUID, ContentReport>()

    val transactions = object : TransactionManager {
        override suspend fun <T> inAuthenticatedTransaction(
            principal: AuthenticatedPrincipal,
            readOnly: Boolean,
            block: (TransactionalSession) -> T,
        ): T {
            val savedItems = LinkedHashMap(items)
            val savedReactions = reactions.toMutableSet()
            val savedReports = LinkedHashMap(reports)
            return try {
                block(Session(principal))
            } catch (failure: Throwable) {
                items = savedItems
                reactions = savedReactions
                reports = savedReports
                throw failure
            }
        }

        override suspend fun <T> inInfrastructureTransaction(readOnly: Boolean, block: (TransactionalSession) -> T): T =
            error("unused")
    }

    private class Session(override val principal: AuthenticatedPrincipal) : TransactionalSession {
        override val connection: Connection get() = error("in-memory session has no JDBC connection")
    }

    private fun actor(session: TransactionalSession) = session.principal!!.userId

    private fun canRead(courseId: UUID, user: UUID) = (courseId to user) in students || (courseId to user) in moderators

    override fun lockAccess(session: TransactionalSession, courseId: UUID, forWrite: Boolean): CommunityAccess? {
        val course = courses[courseId] ?: return null
        val me = actor(session)
        return CommunityAccess(courseId, course.status, course.companyActive, (courseId to me) in students, (courseId to me) in moderators)
    }

    override fun findItem(session: TransactionalSession, itemId: UUID) =
        items[itemId]?.takeIf { canRead(it.courseId, actor(session)) }

    override fun insertItem(session: TransactionalSession, item: CommunityItem): CommunityItem {
        check(item.authorId == actor(session)) { "author is the caller" }
        if (item.kind == ItemKind.COMMENT) {
            val parent = items.getValue(item.parentId!!)
            check(parent.kind == ItemKind.POST && parent.courseId == item.courseId && parent.status == ItemStatus.VISIBLE) {
                "comments attach to visible posts of the same course"
            }
        }
        check(item.id !in items) { "unique item" }
        return item.also { items[it.id] = it }
    }

    override fun listPosts(session: TransactionalSession, courseId: UUID, before: CommunityPostCursor?, limit: Int) =
        items.values.filter {
            it.courseId == courseId && it.kind == ItemKind.POST && (before == null || it.createdAt < before.createdAt ||
                it.createdAt == before.createdAt && before.id != null && it.id.toString() < before.id.toString())
        }.sortedWith(compareByDescending<CommunityItem> { it.createdAt }.thenByDescending { it.id.toString() }).take(limit)

    override fun listComments(session: TransactionalSession, postId: UUID) =
        items.values.filter { it.parentId == postId }.sortedBy { it.createdAt }

    override fun commentCounts(session: TransactionalSession, postIds: Collection<UUID>) =
        postIds.associateWith { id -> items.values.count { it.parentId == id && it.status == ItemStatus.VISIBLE } }

    override fun reactionSummaries(session: TransactionalSession, itemIds: Collection<UUID>): Map<UUID, ReactionSummary> {
        val me = actor(session)
        return itemIds.associateWith { id ->
            val forItem = reactions.filter { it.first == id }
            ReactionSummary(
                forItem.groupingBy { it.third }.eachCount(),
                forItem.filter { it.second == me }.map { it.third }.toSet(),
            )
        }
    }

    override fun setReaction(session: TransactionalSession, itemId: UUID, kind: ReactionKind, present: Boolean) {
        val entry = Triple(itemId, actor(session), kind)
        if (present) {
            check(items.getValue(itemId).status == ItemStatus.VISIBLE) { "removed content accepts no reactions" }
            reactions += entry
        } else {
            reactions -= entry
        }
    }

    override fun removeItem(session: TransactionalSession, itemId: UUID, removedAt: Instant): CommunityItem? {
        val item = items[itemId] ?: return null
        val me = actor(session)
        if (!canRead(item.courseId, me) || !(item.authorId == me || (item.courseId to me) in moderators)) return null
        if (item.status == ItemStatus.REMOVED) return item
        return item.copy(status = ItemStatus.REMOVED, removedBy = me, removedAt = removedAt).also { items[itemId] = it }
    }

    override fun findOwnReport(session: TransactionalSession, itemId: UUID) =
        reports.values.firstOrNull { it.itemId == itemId && it.reporterId == actor(session) }

    override fun insertReport(session: TransactionalSession, report: ContentReport): ContentReport {
        check(report.reporterId == actor(session)) { "reporter is the caller" }
        check(reports.values.none { it.itemId == report.itemId && it.reporterId == report.reporterId }) { "one report per person" }
        return report.also { reports[it.id] = it }
    }

    override fun listOpenReports(session: TransactionalSession, courseId: UUID) =
        reports.values.filter { it.courseId == courseId && it.status == ReportStatus.OPEN }

    override fun findReport(session: TransactionalSession, reportId: UUID): ContentReport? {
        val me = actor(session)
        return reports[reportId]?.takeIf { it.reporterId == me || (it.courseId to me) in moderators }
    }

    override fun resolveReport(session: TransactionalSession, reportId: UUID, status: ReportStatus, resolvedAt: Instant): ContentReport? {
        val report = reports[reportId] ?: return null
        val me = actor(session)
        if (report.status != ReportStatus.OPEN || (report.courseId to me) !in moderators) return null
        return report.copy(status = status, resolvedBy = me, resolvedAt = resolvedAt).also { reports[reportId] = it }
    }
}
