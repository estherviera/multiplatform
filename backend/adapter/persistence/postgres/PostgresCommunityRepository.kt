package com.nexora.backend.adapter.persistence.postgres

import com.fasterxml.jackson.databind.ObjectMapper
import com.nexora.backend.application.community.CommunityAccess
import com.nexora.backend.application.community.CommunityPostCursor
import com.nexora.backend.application.community.CommunityRepository
import com.nexora.backend.application.multitenant.DomainConflictException
import com.nexora.backend.application.multitenant.ForbiddenOperationException
import com.nexora.backend.application.persistence.TransactionalSession
import com.nexora.backend.domain.community.CommunityItem
import com.nexora.backend.domain.community.ContentReport
import com.nexora.backend.domain.community.ItemKind
import com.nexora.backend.domain.community.ItemStatus
import com.nexora.backend.domain.community.ReactionKind
import com.nexora.backend.domain.community.ReactionSummary
import com.nexora.backend.domain.community.ReportReason
import com.nexora.backend.domain.community.ReportStatus
import com.nexora.backend.domain.courses.CourseStatus
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Timestamp
import java.time.Instant
import java.util.Locale
import java.util.UUID

/**
 * Phase 6 community persistence (V15). Everything goes through RLS as `app_runtime`; removal and report
 * resolution use SECURITY DEFINER functions because those tables have no UPDATE grant.
 */
class PostgresCommunityRepository : CommunityRepository {
    override fun lockAccess(session: TransactionalSession, courseId: UUID, forWrite: Boolean): CommunityAccess? =
        session.rows("SELECT * FROM nexora.lock_community_access(?, ?)", {
            setObject(1, courseId)
            setBoolean(2, forWrite)
        }) { rows ->
            CommunityAccess(
                courseId = courseId,
                courseStatus = CourseStatus.valueOf(rows.getString("course_status").uppercase(Locale.ROOT)),
                companyActive = rows.getBoolean("company_active"),
                isStudent = rows.getBoolean("is_student"),
                isModerator = rows.getBoolean("is_moderator"),
            )
        }.firstOrNull()

    override fun findItem(session: TransactionalSession, itemId: UUID): CommunityItem? =
        session.rows("$SELECT_ITEM WHERE id = ?", { setObject(1, itemId) }, ::item).firstOrNull()

    override fun insertItem(session: TransactionalSession, item: CommunityItem): CommunityItem = translating {
        session.rows(INSERT_ITEM, {
            setObject(1, item.id)
            setObject(2, item.courseId)
            setString(3, item.kind.name.lowercase(Locale.ROOT))
            setObject(4, item.parentId)
            setString(5, item.title)
            setString(6, item.body)
            setString(7, mapper.writeValueAsString(item.links))
            setTimestamp(8, Timestamp.from(item.createdAt))
        }, ::item).single()
    }

    override fun listPosts(
        session: TransactionalSession,
        courseId: UUID,
        before: CommunityPostCursor?,
        limit: Int,
    ): List<CommunityItem> {
        val filter = when {
            before == null -> ""
            before.id == null -> "AND created_at < ? "
            else -> "AND (created_at, id) < (?, ?) "
        }
        return session.rows(
            "$SELECT_ITEM WHERE course_id = ? AND kind = 'post' " + filter +
                "ORDER BY created_at DESC, id DESC LIMIT ?",
            {
                var index = 1
                setObject(index++, courseId)
                before?.let {
                    setTimestamp(index++, Timestamp.from(it.createdAt))
                    it.id?.let { id -> setObject(index++, id) }
                }
                setInt(index, limit)
            },
            ::item,
        )
    }

    override fun listComments(session: TransactionalSession, postId: UUID): List<CommunityItem> =
        session.rows("$SELECT_ITEM WHERE parent_id = ? AND kind = 'comment' ORDER BY created_at, id", { setObject(1, postId) }, ::item)

    override fun commentCounts(session: TransactionalSession, postIds: Collection<UUID>): Map<UUID, Int> {
        if (postIds.isEmpty()) return emptyMap()
        return session.rows(
            "SELECT parent_id, count(*)::int AS total FROM nexora.community_items " +
                "WHERE kind = 'comment' AND status = 'visible' AND parent_id = ANY(?) GROUP BY parent_id",
            { setArray(1, session.connection.createArrayOf("uuid", postIds.toTypedArray())) },
        ) { it.getObject("parent_id", UUID::class.java) to it.getInt("total") }.toMap()
    }

    override fun reactionSummaries(session: TransactionalSession, itemIds: Collection<UUID>): Map<UUID, ReactionSummary> {
        if (itemIds.isEmpty()) return emptyMap()
        val me = session.principal!!.userId
        val rows = session.rows(
            "SELECT item_id, kind, count(*)::int AS total, bool_or(user_id = ?) AS mine FROM nexora.community_reactions " +
                "WHERE item_id = ANY(?) GROUP BY item_id, kind",
            {
                setObject(1, me)
                setArray(2, session.connection.createArrayOf("uuid", itemIds.toTypedArray()))
            },
        ) { Triple(it.getObject("item_id", UUID::class.java), reactionKind(it.getString("kind")), it.getInt("total") to it.getBoolean("mine")) }
        return rows.groupBy { it.first }.mapValues { (_, entries) ->
            ReactionSummary(
                counts = entries.associate { it.second to it.third.first },
                mine = entries.filter { it.third.second }.map { it.second }.toSet(),
            )
        }
    }

    override fun setReaction(session: TransactionalSession, itemId: UUID, kind: ReactionKind, present: Boolean) {
        translating {
            val sql = if (present) {
                "INSERT INTO nexora.community_reactions (item_id, course_id, kind) " +
                    "SELECT id, course_id, ? FROM nexora.community_items WHERE id = ? ON CONFLICT DO NOTHING"
            } else {
                "DELETE FROM nexora.community_reactions WHERE kind = ? AND item_id = ? AND user_id = ?"
            }
            session.connection.prepareStatement(sql).use { statement ->
                statement.setString(1, kind.name.lowercase(Locale.ROOT))
                statement.setObject(2, itemId)
                if (!present) statement.setObject(3, session.principal!!.userId)
                statement.executeUpdate()
            }
        }
    }

    override fun removeItem(session: TransactionalSession, itemId: UUID, removedAt: Instant): CommunityItem? = translating {
        val removed = session.rows("SELECT nexora.remove_community_item(?, ?) AS removed", {
            setObject(1, itemId)
            setTimestamp(2, Timestamp.from(removedAt))
        }) { it.getBoolean("removed") }.single()
        if (removed) findItem(session, itemId) else null
    }

    override fun findOwnReport(session: TransactionalSession, itemId: UUID): ContentReport? =
        session.rows("$SELECT_REPORT WHERE item_id = ? AND reporter_id = ?", {
            setObject(1, itemId)
            setObject(2, session.principal!!.userId)
        }, ::report).firstOrNull()

    override fun insertReport(session: TransactionalSession, report: ContentReport): ContentReport = translating {
        session.rows(INSERT_REPORT, {
            setObject(1, report.id)
            setObject(2, report.itemId)
            setObject(3, report.courseId)
            setString(4, report.reason.name.lowercase(Locale.ROOT))
            setString(5, report.details)
            setTimestamp(6, Timestamp.from(report.createdAt))
        }, ::report).single()
    }

    override fun listOpenReports(session: TransactionalSession, courseId: UUID): List<ContentReport> =
        session.rows("$SELECT_REPORT WHERE course_id = ? AND status = 'open' ORDER BY created_at, id", { setObject(1, courseId) }, ::report)

    override fun findReport(session: TransactionalSession, reportId: UUID): ContentReport? =
        session.rows("$SELECT_REPORT WHERE id = ?", { setObject(1, reportId) }, ::report).firstOrNull()

    override fun resolveReport(session: TransactionalSession, reportId: UUID, status: ReportStatus, resolvedAt: Instant): ContentReport? =
        translating {
            val resolved = session.rows("SELECT nexora.resolve_content_report(?, ?, ?) AS resolved", {
                setObject(1, reportId)
                setString(2, status.name.lowercase(Locale.ROOT))
                setTimestamp(3, Timestamp.from(resolvedAt))
            }) { it.getBoolean("resolved") }.single()
            if (resolved) findReport(session, reportId) else null
        }

    private fun item(rows: ResultSet) = CommunityItem(
        id = rows.getObject("id", UUID::class.java),
        courseId = rows.getObject("course_id", UUID::class.java),
        kind = ItemKind.valueOf(rows.getString("kind").uppercase(Locale.ROOT)),
        parentId = rows.getObject("parent_id", UUID::class.java),
        authorId = rows.getObject("author_id", UUID::class.java),
        title = rows.getString("title"),
        body = rows.getString("body"),
        links = mapper.readTree(rows.getString("links")).map { it.textValue() },
        status = ItemStatus.valueOf(rows.getString("status").uppercase(Locale.ROOT)),
        createdAt = rows.getTimestamp("created_at").toInstant(),
        removedBy = rows.getObject("removed_by", UUID::class.java),
        removedAt = rows.getTimestamp("removed_at")?.toInstant(),
    )

    private fun report(rows: ResultSet) = ContentReport(
        id = rows.getObject("id", UUID::class.java),
        itemId = rows.getObject("item_id", UUID::class.java),
        courseId = rows.getObject("course_id", UUID::class.java),
        reporterId = rows.getObject("reporter_id", UUID::class.java),
        reason = ReportReason.valueOf(rows.getString("reason").uppercase(Locale.ROOT)),
        details = rows.getString("details"),
        status = ReportStatus.valueOf(rows.getString("status").uppercase(Locale.ROOT)),
        createdAt = rows.getTimestamp("created_at").toInstant(),
        resolvedBy = rows.getObject("resolved_by", UUID::class.java),
        resolvedAt = rows.getTimestamp("resolved_at")?.toInstant(),
    )

    private fun reactionKind(raw: String) = ReactionKind.valueOf(raw.uppercase(Locale.ROOT))

    private companion object {
        val mapper = ObjectMapper()

        const val ITEM_COLUMNS =
            "id, course_id, kind, parent_id, author_id, title, body, links::text AS links, status, created_at, removed_by, removed_at"
        const val SELECT_ITEM = "SELECT $ITEM_COLUMNS FROM nexora.community_items"
        const val INSERT_ITEM = """
            INSERT INTO nexora.community_items (id, course_id, kind, parent_id, title, body, links, created_at)
            VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?)
            RETURNING $ITEM_COLUMNS
        """
        const val REPORT_COLUMNS = "id, item_id, course_id, reporter_id, reason, details, status, created_at, resolved_by, resolved_at"
        const val SELECT_REPORT = "SELECT $REPORT_COLUMNS FROM nexora.content_reports"
        const val INSERT_REPORT = """
            INSERT INTO nexora.content_reports (id, item_id, course_id, reason, details, created_at)
            VALUES (?, ?, ?, ?, ?, ?)
            RETURNING $REPORT_COLUMNS
        """
    }
}

internal fun <T> TransactionalSession.rows(sql: String, bind: PreparedStatement.() -> Unit, map: (ResultSet) -> T): List<T> =
    connection.prepareStatement(sql).use { statement ->
        statement.bind()
        statement.executeQuery().use { rows -> buildList { while (rows.next()) add(map(rows)) } }
    }

/** Maps database invariant violations to stable domain errors instead of a generic 500. */
internal fun <T> translating(block: () -> T): T = try {
    block()
} catch (error: SQLException) {
    throw when (error.sqlState) {
        "23505" -> DomainConflictException("concurrent_change", "The content changed concurrently; retry")
        "23503", "23514" -> DomainConflictException("community_rule_violated", "This change breaks a community rule")
        "42501" -> ForbiddenOperationException("community_forbidden", "This operation is not allowed for you")
        else -> error
    }
}
