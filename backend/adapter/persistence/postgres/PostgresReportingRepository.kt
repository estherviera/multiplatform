package com.nexora.backend.adapter.persistence.postgres

import com.nexora.backend.application.multitenant.DomainValidationException
import com.nexora.backend.application.multitenant.ForbiddenOperationException
import com.nexora.backend.application.multitenant.ValidationViolation
import com.nexora.backend.application.persistence.TransactionalSession
import com.nexora.backend.application.reporting.ReportingRepository
import com.nexora.backend.domain.multitenant.PageRequest
import com.nexora.backend.domain.multitenant.PagedResult
import com.nexora.backend.domain.reporting.AuditEventEntry
import com.nexora.backend.domain.reporting.AuditEventFilter
import com.nexora.backend.domain.reporting.CourseReportSummary
import com.nexora.backend.domain.reporting.LearnerProgressReportEntry
import com.nexora.backend.domain.reporting.ReportDateRange
import java.sql.PreparedStatement
import java.sql.SQLException
import java.sql.Types
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

class PostgresReportingRepository : ReportingRepository {
    override fun loadCompanyOverviewCourses(
        session: TransactionalSession,
        companyId: UUID,
        range: ReportDateRange,
        correlationId: String?,
    ): List<CourseReportSummary> = translating {
        session.connection.prepareStatement(OVERVIEW_SQL).use { stmt ->
            stmt.setObject(1, companyId)
            setNullableInstant(stmt, 2, range.from)
            setNullableInstant(stmt, 3, range.to)
            setNullableCorrelation(stmt, 4, correlationId)
            stmt.executeQuery().use { rs ->
                buildList {
                    while (rs.next()) {
                        val avgExercise = rs.getInt("average_exercise_score_percent").takeUnless { rs.wasNull() }
                        add(
                            CourseReportSummary(
                                courseId = rs.getObject("course_id", UUID::class.java),
                                title = rs.getString("course_title"),
                                status = rs.getString("course_status"),
                                visibility = rs.getString("course_visibility"),
                                enrollmentCount = rs.getLong("enrollment_count"),
                                completedCount = rs.getLong("completed_count"),
                                averageProgressPercent = rs.getInt("average_progress_percent"),
                                averageExerciseScorePercent = avgExercise,
                            ),
                        )
                    }
                }
            }
        }
    }

    override fun countCompanyActiveLearners(
        session: TransactionalSession,
        companyId: UUID,
        range: ReportDateRange,
    ): Long = translating {
        session.connection.prepareStatement(ACTIVE_LEARNERS_SQL).use { stmt ->
            stmt.setObject(1, companyId)
            setNullableInstant(stmt, 2, range.from)
            setNullableInstant(stmt, 3, range.to)
            stmt.executeQuery().use { rs ->
                if (rs.next()) rs.getLong(1) else 0L
            }
        }
    }

    override fun courseExistsInCompany(
        session: TransactionalSession,
        companyId: UUID,
        courseId: UUID,
    ): Boolean = session.connection.prepareStatement(COURSE_EXISTS_SQL).use { stmt ->
        stmt.setObject(1, companyId)
        stmt.setObject(2, courseId)
        stmt.executeQuery().use { rs -> rs.next() && rs.getBoolean(1) }
    }

    override fun canReadCourseReport(
        session: TransactionalSession,
        companyId: UUID,
        courseId: UUID,
    ): Boolean = session.connection.prepareStatement(CAN_READ_COURSE_REPORT_SQL).use { stmt ->
        stmt.setObject(1, companyId)
        stmt.setObject(2, courseId)
        stmt.executeQuery().use { rs -> rs.next() && rs.getBoolean(1) }
    }

    override fun listCourseLearnerProgress(
        session: TransactionalSession,
        companyId: UUID,
        courseId: UUID,
        range: ReportDateRange,
        page: PageRequest,
        correlationId: String?,
    ): PagedResult<LearnerProgressReportEntry> = translating {
        val rows = session.connection.prepareStatement(COURSE_PROGRESS_SQL).use { stmt ->
            stmt.setObject(1, companyId)
            stmt.setObject(2, courseId)
            setNullableInstant(stmt, 3, range.from)
            setNullableInstant(stmt, 4, range.to)
            stmt.setInt(5, page.limit + 1)
            stmt.setInt(6, page.offset)
            setNullableCorrelation(stmt, 7, correlationId)
            stmt.executeQuery().use { rs ->
                buildList {
                    while (rs.next()) {
                        val revNum = rs.getInt("revision_number").takeUnless { rs.wasNull() }
                        val bestScore = rs.getInt("best_average_score_percent").takeUnless { rs.wasNull() }
                        add(
                            LearnerProgressReportEntry(
                                enrollmentId = rs.getObject("enrollment_id", UUID::class.java),
                                userId = rs.getObject("user_id", UUID::class.java),
                                displayName = rs.getString("display_name"),
                                enrollmentSource = rs.getString("enrollment_source"),
                                enrolledAt = rs.getObject("enrolled_at", OffsetDateTime::class.java).toInstant(),
                                revisionNumber = revNum,
                                completedLessons = rs.getInt("completed_lessons"),
                                totalLessons = rs.getInt("total_lessons"),
                                progressPercent = rs.getInt("progress_percent"),
                                exerciseAttemptsCount = rs.getInt("exercise_attempts_count"),
                                passedExercisesCount = rs.getInt("passed_exercises_count"),
                                bestAverageScorePercent = bestScore,
                            ),
                        )
                    }
                }
            }
        }
        val hasMore = rows.size > page.limit
        PagedResult(
            items = if (hasMore) rows.take(page.limit) else rows,
            limit = page.limit,
            offset = page.offset,
            hasMore = hasMore,
        )
    }

    override fun listCompanyAuditEvents(
        session: TransactionalSession,
        companyId: UUID,
        filter: AuditEventFilter,
        page: PageRequest,
    ): PagedResult<AuditEventEntry> = translating {
        val rows = session.connection.prepareStatement(LIST_AUDIT_EVENTS_SQL).use { stmt ->
            stmt.setObject(1, companyId)
            setNullableString(stmt, 2, filter.action)
            setNullableString(stmt, 3, filter.action)
            setNullableString(stmt, 4, filter.outcome)
            setNullableString(stmt, 5, filter.outcome)
            setNullableInstant(stmt, 6, filter.from)
            setNullableInstant(stmt, 7, filter.from)
            setNullableInstant(stmt, 8, filter.to)
            setNullableInstant(stmt, 9, filter.to)
            stmt.setInt(10, page.limit + 1)
            stmt.setInt(11, page.offset)
            stmt.executeQuery().use { rs ->
                buildList {
                    while (rs.next()) {
                        add(
                            AuditEventEntry(
                                id = rs.getObject("id", UUID::class.java),
                                occurredAt = rs.getObject("occurred_at", OffsetDateTime::class.java).toInstant(),
                                actorUserId = rs.getObject("actor_user_id", UUID::class.java),
                                companyId = rs.getObject("company_id", UUID::class.java),
                                action = rs.getString("action"),
                                targetType = rs.getString("target_type"),
                                targetId = rs.getString("target_id"),
                                outcome = rs.getString("outcome"),
                                correlationId = rs.getString("correlation_id"),
                                metadataJson = rs.getString("metadata_json") ?: "{}",
                            ),
                        )
                    }
                }
            }
        }
        val hasMore = rows.size > page.limit
        PagedResult(
            items = if (hasMore) rows.take(page.limit) else rows,
            limit = page.limit,
            offset = page.offset,
            hasMore = hasMore,
        )
    }

    private fun setNullableInstant(stmt: PreparedStatement, index: Int, value: Instant?) {
        if (value == null) {
            stmt.setNull(index, Types.TIMESTAMP_WITH_TIMEZONE)
        } else {
            stmt.setObject(index, OffsetDateTime.ofInstant(value, ZoneOffset.UTC))
        }
    }

    private fun setNullableString(stmt: PreparedStatement, index: Int, value: String?) {
        if (value == null) {
            stmt.setNull(index, Types.VARCHAR)
        } else {
            stmt.setString(index, value)
        }
    }

    private fun setNullableCorrelation(stmt: PreparedStatement, index: Int, value: String?) {
        val sanitized = value?.trim()?.take(64)?.takeIf { it.isNotEmpty() }
        setNullableString(stmt, index, sanitized)
    }

    private fun <T> translating(block: () -> T): T = try {
        block()
    } catch (ex: SQLException) {
        when (ex.sqlState) {
            "42501" -> throw ForbiddenOperationException("reporting_forbidden", "Insufficient permissions for reporting")
            "22023" -> throw DomainValidationException(listOf(ValidationViolation("query", "invalid reporting parameters")))
            else -> throw ex
        }
    }

    private companion object {
        const val COURSE_EXISTS_SQL = "SELECT nexora.course_exists_in_company(?::uuid, ?::uuid)"
        const val CAN_READ_COURSE_REPORT_SQL = "SELECT nexora.can_read_course_report(?::uuid, ?::uuid)"

        const val OVERVIEW_SQL = """
            SELECT course_id, course_title, course_status, course_visibility,
                   enrollment_count, completed_count, average_progress_percent, average_exercise_score_percent
            FROM nexora.report_company_overview(?::uuid, ?, ?, ?)
        """

        const val ACTIVE_LEARNERS_SQL = """
            SELECT nexora.report_company_active_learners(?::uuid, ?, ?)
        """

        const val COURSE_PROGRESS_SQL = """
            SELECT enrollment_id, user_id, display_name, enrollment_source, enrolled_at,
                   revision_number, completed_lessons, total_lessons, progress_percent,
                   exercise_attempts_count, passed_exercises_count, best_average_score_percent
            FROM nexora.report_course_progress(?::uuid, ?::uuid, ?, ?, ?, ?, ?)
        """

        const val LIST_AUDIT_EVENTS_SQL = """
            SELECT id, occurred_at, actor_user_id, company_id, action, target_type, target_id,
                   outcome, correlation_id, metadata::text AS metadata_json
            FROM nexora.audit_events
            WHERE company_id = ?::uuid
              AND (?::text IS NULL OR action = ?::text)
              AND (?::text IS NULL OR outcome = ?::text)
              AND (?::timestamptz IS NULL OR occurred_at >= ?::timestamptz)
              AND (?::timestamptz IS NULL OR occurred_at <= ?::timestamptz)
            ORDER BY occurred_at DESC, id ASC
            LIMIT ? OFFSET ?
        """
    }
}
