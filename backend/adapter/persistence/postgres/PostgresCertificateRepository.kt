package com.nexora.backend.adapter.persistence.postgres

import com.nexora.backend.application.certificates.CertificateRepository
import com.nexora.backend.application.multitenant.DomainConflictException
import com.nexora.backend.application.multitenant.ForbiddenOperationException
import com.nexora.backend.application.persistence.TransactionalSession
import com.nexora.backend.domain.certificates.CertificateIssuanceResult
import com.nexora.backend.domain.certificates.CourseCertificate
import com.nexora.backend.domain.multitenant.PageRequest
import com.nexora.backend.domain.multitenant.PagedResult
import java.sql.ResultSet
import java.sql.Types
import java.time.OffsetDateTime
import java.util.UUID
import org.postgresql.util.PSQLException

class PostgresCertificateRepository : CertificateRepository {
    override fun issueForEnrollment(
        session: TransactionalSession,
        enrollmentId: UUID,
        correlationId: String?,
    ): CertificateIssuanceResult? = translating {
        session.connection.prepareStatement(ISSUE_SQL).use { stmt ->
            stmt.setObject(1, enrollmentId)
            val sanitizedCorr = correlationId?.trim()?.take(64)?.takeIf { it.isNotEmpty() }
            if (sanitizedCorr == null) {
                stmt.setNull(2, Types.VARCHAR)
            } else {
                stmt.setString(2, sanitizedCorr)
            }
            stmt.executeQuery().use { rs ->
                if (!rs.next()) {
                    null
                } else {
                    CertificateIssuanceResult(
                        certificate = mapCertificate(rs),
                        created = rs.getBoolean("created"),
                    )
                }
            }
        }
    }

    override fun listMyCertificates(
        session: TransactionalSession,
        userId: UUID,
        page: PageRequest,
    ): PagedResult<CourseCertificate> {
        val rows = session.connection.prepareStatement(LIST_MY_SQL).use { stmt ->
            stmt.setObject(1, userId)
            stmt.setInt(2, page.limit + 1)
            stmt.setInt(3, page.offset)
            stmt.executeQuery().use { rs ->
                buildList {
                    while (rs.next()) add(mapCertificate(rs))
                }
            }
        }
        val hasMore = rows.size > page.limit
        return PagedResult(
            items = if (hasMore) rows.take(page.limit) else rows,
            limit = page.limit,
            offset = page.offset,
            hasMore = hasMore,
        )
    }

    override fun findMyCertificateById(
        session: TransactionalSession,
        userId: UUID,
        certificateId: UUID,
    ): CourseCertificate? = session.connection.prepareStatement(FIND_MY_BY_ID_SQL).use { stmt ->
        stmt.setObject(1, certificateId)
        stmt.setObject(2, userId)
        stmt.executeQuery().use { rs ->
            if (rs.next()) mapCertificate(rs) else null
        }
    }

    override fun listCompanyCertificates(
        session: TransactionalSession,
        companyId: UUID,
        courseId: UUID?,
        page: PageRequest,
    ): PagedResult<CourseCertificate> {
        val rows = session.connection.prepareStatement(LIST_COMPANY_SQL).use { stmt ->
            stmt.setObject(1, companyId)
            if (courseId == null) {
                stmt.setNull(2, Types.OTHER)
                stmt.setNull(3, Types.OTHER)
            } else {
                stmt.setObject(2, courseId)
                stmt.setObject(3, courseId)
            }
            stmt.setInt(4, page.limit + 1)
            stmt.setInt(5, page.offset)
            stmt.executeQuery().use { rs ->
                buildList {
                    while (rs.next()) add(mapCertificate(rs))
                }
            }
        }
        val hasMore = rows.size > page.limit
        return PagedResult(
            items = if (hasMore) rows.take(page.limit) else rows,
            limit = page.limit,
            offset = page.offset,
            hasMore = hasMore,
        )
    }

    private fun mapCertificate(rs: ResultSet): CourseCertificate = CourseCertificate(
        id = rs.getObject("id", UUID::class.java),
        certificateNumber = rs.getString("certificate_number"),
        enrollmentId = rs.getObject("enrollment_id", UUID::class.java),
        courseId = rs.getObject("course_id", UUID::class.java),
        companyId = rs.getObject("company_id", UUID::class.java),
        userId = rs.getObject("user_id", UUID::class.java),
        revisionId = rs.getObject("revision_id", UUID::class.java),
        revisionNumber = rs.getInt("revision_number"),
        courseTitle = rs.getString("course_title_snapshot"),
        companyName = rs.getString("company_name_snapshot"),
        learnerName = rs.getString("learner_name_snapshot"),
        completedLessons = rs.getInt("completed_lessons"),
        totalLessons = rs.getInt("total_lessons"),
        averageExerciseScorePercent = rs.getInt("average_exercise_score_percent").takeUnless { rs.wasNull() },
        issuedAt = rs.getObject("issued_at", OffsetDateTime::class.java).toInstant(),
    )

    private fun <T> translating(block: () -> T): T = try {
        block()
    } catch (ex: PSQLException) {
        when (ex.sqlState) {
            "P0001" -> {
                val code = ex.serverErrorMessage?.message?.trim() ?: "certificate_conflict"
                if (code == "course_not_completed") {
                    throw DomainConflictException(
                        code = "course_not_completed",
                        message = "Complete all lessons and required exercises before requesting a certificate",
                    )
                }
                throw DomainConflictException(code = code, message = "Certificate cannot be issued")
            }
            "42501" -> throw ForbiddenOperationException("certificate_forbidden", "Access denied")
            else -> throw ex
        }
    }

    private companion object {
        const val COLUMNS = """
            id, certificate_number, enrollment_id, course_id, company_id, user_id,
            revision_id, revision_number, course_title_snapshot, company_name_snapshot,
            learner_name_snapshot, completed_lessons, total_lessons, average_exercise_score_percent, issued_at
        """

        const val ISSUE_SQL = """
            SELECT $COLUMNS, created
            FROM nexora.issue_course_certificate(?::uuid, ?)
        """

        const val LIST_MY_SQL = """
            SELECT $COLUMNS
            FROM nexora.course_certificates
            WHERE user_id = ?::uuid
            ORDER BY issued_at DESC, id ASC
            LIMIT ? OFFSET ?
        """

        const val FIND_MY_BY_ID_SQL = """
            SELECT $COLUMNS
            FROM nexora.course_certificates
            WHERE id = ?::uuid
              AND user_id = ?::uuid
        """

        const val LIST_COMPANY_SQL = """
            SELECT $COLUMNS
            FROM nexora.course_certificates
            WHERE company_id = ?::uuid
              AND (?::uuid IS NULL OR course_id = ?::uuid)
            ORDER BY issued_at DESC, id ASC
            LIMIT ? OFFSET ?
        """
    }
}
