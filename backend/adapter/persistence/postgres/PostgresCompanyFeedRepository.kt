package com.nexora.backend.adapter.persistence.postgres

import com.fasterxml.jackson.databind.ObjectMapper
import com.nexora.backend.application.community.CommunityPostCursor
import com.nexora.backend.application.companyfeed.CompanyFeedAccess
import com.nexora.backend.application.companyfeed.CompanyFeedRepository
import com.nexora.backend.application.persistence.TransactionalSession
import com.nexora.backend.domain.community.ItemKind
import com.nexora.backend.domain.community.ItemStatus
import com.nexora.backend.domain.community.ReactionKind
import com.nexora.backend.domain.community.ReactionSummary
import com.nexora.backend.domain.community.ReportReason
import com.nexora.backend.domain.community.ReportStatus
import com.nexora.backend.domain.companyfeed.CompanyFeedItem
import com.nexora.backend.domain.companyfeed.CompanyFeedReport
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Instant
import java.util.Locale
import java.util.UUID

/**
 * Company wall persistence (V27). Reads and inserts go through RLS as `app_runtime`; removal and report
 * resolution use audited SECURITY DEFINER functions because those tables have no UPDATE grant.
 */
class PostgresCompanyFeedRepository : CompanyFeedRepository {
    override fun lockAccess(session: TransactionalSession, companyId: UUID, forWrite: Boolean): CompanyFeedAccess =
        session.rows("SELECT * FROM nexora.lock_company_feed_access(?, ?)", {
            setObject(1, companyId)
            setBoolean(2, forWrite)
        }) { CompanyFeedAccess(companyId, it.getBoolean("is_member"), it.getBoolean("is_admin")) }
            .firstOrNull() ?: CompanyFeedAccess(companyId, isMember = false, isAdmin = false)

    override fun findItem(session: TransactionalSession, itemId: UUID): CompanyFeedItem? =
        session.rows("$SELECT_ITEM WHERE id = ?", { setObject(1, itemId) }, ::item).firstOrNull()

    override fun insertItem(session: TransactionalSession, item: CompanyFeedItem): CompanyFeedItem = translating {
        session.rows(INSERT_ITEM, {
            setObject(1, item.id)
            setObject(2, item.companyId)
            setString(3, item.kind.name.lowercase(Locale.ROOT))
            setObject(4, item.parentId)
            setString(5, item.title)
            setString(6, item.body)
            setString(7, mapper.writeValueAsString(item.links))
            setTimestamp(8, Timestamp.from(item.createdAt))
        }, ::item).single()
    }

    override fun listPosts(session: TransactionalSession, companyId: UUID, before: CommunityPostCursor?, limit: Int): List<CompanyFeedItem> {
        val filter = when {
            before == null -> ""
            before.id == null -> "AND created_at < ? "
            else -> "AND (created_at, id) < (?, ?) "
        }
        return session.rows(
            "$SELECT_ITEM WHERE company_id = ? AND kind = 'post' " + filter + "ORDER BY created_at DESC, id DESC LIMIT ?",
            {
                var index = 1
                setObject(index++, companyId)
                before?.let {
                    setTimestamp(index++, Timestamp.from(it.createdAt))
                    it.id?.let { id -> setObject(index++, id) }
                }
                setInt(index, limit)
            },
            ::item,
        )
    }

    override fun listComments(session: TransactionalSession, postId: UUID): List<CompanyFeedItem> =
        session.rows("$SELECT_ITEM WHERE parent_id = ? AND kind = 'comment' ORDER BY created_at, id", { setObject(1, postId) }, ::item)

    override fun commentCounts(session: TransactionalSession, postIds: Collection<UUID>): Map<UUID, Int> {
        if (postIds.isEmpty()) return emptyMap()
        return session.rows(
            "SELECT parent_id, count(*)::int AS total FROM nexora.company_feed_items " +
                "WHERE kind = 'comment' AND status = 'visible' AND parent_id = ANY(?) GROUP BY parent_id",
            { setArray(1, session.connection.createArrayOf("uuid", postIds.toTypedArray())) },
        ) { it.getObject("parent_id", UUID::class.java) to it.getInt("total") }.toMap()
    }

    override fun reactionSummaries(session: TransactionalSession, itemIds: Collection<UUID>): Map<UUID, ReactionSummary> {
        if (itemIds.isEmpty()) return emptyMap()
        val rows = session.rows(
            "SELECT item_id, kind, count(*)::int AS total, bool_or(user_id = ?) AS mine FROM nexora.company_feed_reactions " +
                "WHERE item_id = ANY(?) GROUP BY item_id, kind",
            {
                setObject(1, session.principal!!.userId)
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
                "INSERT INTO nexora.company_feed_reactions (item_id, company_id, kind) " +
                    "SELECT id, company_id, ? FROM nexora.company_feed_items WHERE id = ? ON CONFLICT DO NOTHING"
            } else {
                "DELETE FROM nexora.company_feed_reactions WHERE kind = ? AND item_id = ? AND user_id = ?"
            }
            session.connection.prepareStatement(sql).use { statement ->
                statement.setString(1, kind.name.lowercase(Locale.ROOT))
                statement.setObject(2, itemId)
                if (!present) statement.setObject(3, session.principal!!.userId)
                statement.executeUpdate()
            }
        }
    }

    override fun removeItem(session: TransactionalSession, itemId: UUID, correlationId: String?): Boolean = translating {
        session.setCorrelationId(correlationId)
        session.rows("SELECT nexora.remove_company_feed_item(?, ?) AS removed", {
            setObject(1, itemId)
            setTimestamp(2, Timestamp.from(Instant.now()))
        }) { it.getBoolean("removed") }.single()
    }

    override fun findOwnReport(session: TransactionalSession, itemId: UUID): CompanyFeedReport? =
        session.rows("$SELECT_REPORT WHERE item_id = ? AND reporter_id = ?", {
            setObject(1, itemId)
            setObject(2, session.principal!!.userId)
        }, ::report).firstOrNull()

    override fun insertReport(session: TransactionalSession, report: CompanyFeedReport): CompanyFeedReport = translating {
        session.rows(INSERT_REPORT, {
            setObject(1, report.id)
            setObject(2, report.itemId)
            setObject(3, report.companyId)
            setString(4, report.reason.name.lowercase(Locale.ROOT))
            setString(5, report.details)
            setTimestamp(6, Timestamp.from(report.createdAt))
        }, ::report).single()
    }

    override fun listOpenReports(session: TransactionalSession, companyId: UUID): List<CompanyFeedReport> =
        session.rows("$SELECT_REPORT WHERE company_id = ? AND status = 'open' ORDER BY created_at, id", { setObject(1, companyId) }, ::report)

    override fun findReport(session: TransactionalSession, reportId: UUID): CompanyFeedReport? =
        session.rows("$SELECT_REPORT WHERE id = ?", { setObject(1, reportId) }, ::report).firstOrNull()

    override fun resolveReport(session: TransactionalSession, reportId: UUID, status: ReportStatus, correlationId: String?): CompanyFeedReport? =
        translating {
            session.setCorrelationId(correlationId)
            val resolved = session.rows("SELECT nexora.resolve_company_feed_report(?, ?, ?) AS resolved", {
                setObject(1, reportId)
                setString(2, status.name.lowercase(Locale.ROOT))
                setTimestamp(3, Timestamp.from(Instant.now()))
            }) { it.getBoolean("resolved") }.single()
            if (resolved) findReport(session, reportId) else null
        }

    private fun item(rows: ResultSet) = CompanyFeedItem(
        id = rows.getObject("id", UUID::class.java),
        companyId = rows.getObject("company_id", UUID::class.java),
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

    private fun report(rows: ResultSet) = CompanyFeedReport(
        id = rows.getObject("id", UUID::class.java),
        itemId = rows.getObject("item_id", UUID::class.java),
        companyId = rows.getObject("company_id", UUID::class.java),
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
            "id, company_id, kind, parent_id, author_id, title, body, links::text AS links, status, created_at, removed_by, removed_at"
        const val SELECT_ITEM = "SELECT $ITEM_COLUMNS FROM nexora.company_feed_items"
        const val INSERT_ITEM = """
            INSERT INTO nexora.company_feed_items (id, company_id, kind, parent_id, title, body, links, created_at)
            VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?)
            RETURNING $ITEM_COLUMNS
        """
        const val REPORT_COLUMNS = "id, item_id, company_id, reporter_id, reason, details, status, created_at, resolved_by, resolved_at"
        const val SELECT_REPORT = "SELECT $REPORT_COLUMNS FROM nexora.company_feed_reports"
        const val INSERT_REPORT = """
            INSERT INTO nexora.company_feed_reports (id, item_id, company_id, reason, details, created_at)
            VALUES (?, ?, ?, ?, ?, ?)
            RETURNING $REPORT_COLUMNS
        """
    }
}

/** Transaction-local correlation ID read by audited SECURITY DEFINER functions (`app.correlation_id`). */
internal fun TransactionalSession.setCorrelationId(correlationId: String?) {
    connection.prepareStatement("SELECT set_config('app.correlation_id', ?, true)").use { statement ->
        statement.setString(1, correlationId?.trim()?.take(64).orEmpty())
        statement.executeQuery().close()
    }
}
