package com.nexora.backend.adapter.persistence.postgres

import com.nexora.backend.application.enrollment.EnrollmentRepository
import com.nexora.backend.application.enrollment.ListedEnrollment
import com.nexora.backend.application.enrollment.StoredOrderRequest
import com.nexora.backend.application.multitenant.DomainConflictException
import com.nexora.backend.application.multitenant.ForbiddenOperationException
import com.nexora.backend.application.persistence.TransactionalSession
import com.nexora.backend.domain.courses.CourseStatus
import com.nexora.backend.domain.courses.CourseVisibility
import com.nexora.backend.domain.enrollment.CourseInvitation
import com.nexora.backend.domain.enrollment.CourseOffer
import com.nexora.backend.domain.enrollment.Enrollment
import com.nexora.backend.domain.enrollment.EnrollmentSource
import com.nexora.backend.domain.enrollment.InvitationMode
import com.nexora.backend.domain.enrollment.OrderStatus
import com.nexora.backend.domain.enrollment.SimulatedOrder
import com.nexora.backend.domain.multitenant.PageRequest
import com.nexora.backend.domain.multitenant.PagedResult
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Timestamp
import java.time.Instant
import java.util.Currency
import java.util.Locale
import java.util.UUID

/**
 * Phase 4 persistence (V13). Reads and writes go through RLS as `app_runtime`; operations that cross
 * the tenant boundary (course offers, code lookups, consuming a slot, granting an enrollment) use the
 * dedicated SECURITY DEFINER functions, which re-check every rule for the current identity.
 */
class PostgresEnrollmentRepository : EnrollmentRepository {
    override fun lockBuyerCourse(session: TransactionalSession, buyerId: UUID, courseId: UUID) {
        session.connection.prepareStatement(LOCK_BUYER_COURSE).use { statement ->
            statement.setString(1, "enrollment:$buyerId:$courseId")
            statement.executeQuery().use { it.next() }
        }
    }

    override fun lockCourseOffer(session: TransactionalSession, courseId: UUID): CourseOffer? =
        query(session, "SELECT * FROM nexora.lock_course_offer(?)", { setObject(1, courseId) }) { rows ->
            CourseOffer(
                courseId = rows.uuid("course_id"),
                companyId = rows.uuid("company_id"),
                status = CourseStatus.valueOf(rows.getString("course_status").uppercase(Locale.ROOT)),
                visibility = CourseVisibility.valueOf(rows.getString("course_visibility").uppercase(Locale.ROOT)),
                priceMinor = rows.getLong("price_minor"),
                currency = Currency.getInstance(rows.getString("currency")),
                companyActive = rows.getBoolean("company_active"),
            )
        }.firstOrNull()

    override fun isActiveCompanyAdmin(session: TransactionalSession, companyId: UUID): Boolean =
        query(session, "SELECT nexora.is_active_company_admin(?)", { setObject(1, companyId) }) { it.getBoolean(1) }
            .firstOrNull() == true

    override fun findActiveEnrollment(session: TransactionalSession, courseId: UUID, userId: UUID): Enrollment? =
        query(session, "$SELECT_ENROLLMENT WHERE course_id = ? AND user_id = ? AND status = 'active'", {
            setObject(1, courseId)
            setObject(2, userId)
        }, ::enrollment).firstOrNull()

    override fun insertEnrollment(
        session: TransactionalSession,
        courseId: UUID,
        userId: UUID,
        source: EnrollmentSource,
        orderId: UUID?,
        invitationId: UUID?,
    ): Enrollment {
        check(userId == session.principal?.userId) { "Enrollments are granted to the authenticated principal only" }
        return translating {
            if (source == EnrollmentSource.FREE) {
                session.connection.prepareStatement(ENSURE_LEARNER_PROFILE).use { statement ->
                    statement.setObject(1, userId)
                    statement.executeUpdate()
                }
            }
            query(session, "SELECT * FROM nexora.grant_enrollment(?, ?, ?::uuid, ?::uuid)", {
                setObject(1, courseId)
                setString(2, source.name.lowercase(Locale.ROOT))
                setObject(3, orderId)
                setObject(4, invitationId)
            }, ::enrollment).single()
        }
    }

    override fun listEnrollments(session: TransactionalSession, userId: UUID, page: PageRequest): PagedResult<ListedEnrollment> {
        val window = query(session, LIST_ENROLLMENTS, {
            setObject(1, userId)
            setInt(2, page.limit + 1)
            setInt(3, page.offset)
        }) { rows -> ListedEnrollment(enrollment(rows), rows.getString("course_title")) }
        return PagedResult(window.take(page.limit), page.limit, page.offset, window.size > page.limit)
    }

    override fun findOrderByIdempotencyKey(
        session: TransactionalSession,
        buyerId: UUID,
        idempotencyKey: String,
    ): StoredOrderRequest? =
        query(session, "$SELECT_ORDER WHERE buyer_id = ? AND idempotency_key = ?", {
            setObject(1, buyerId)
            setString(2, idempotencyKey)
        }) { rows -> StoredOrderRequest(order(rows), rows.getString("request_hash")) }.firstOrNull()

    override fun findPendingOrder(session: TransactionalSession, buyerId: UUID, courseId: UUID): SimulatedOrder? =
        query(session, "$SELECT_ORDER WHERE buyer_id = ? AND course_id = ? AND status = 'pending'", {
            setObject(1, buyerId)
            setObject(2, courseId)
        }, ::order).firstOrNull()

    override fun insertOrder(
        session: TransactionalSession,
        buyerId: UUID,
        courseId: UUID,
        invitationId: UUID?,
        priceMinor: Long,
        currency: Currency,
        idempotencyKey: String?,
        requestHash: String?,
    ): SimulatedOrder {
        check(buyerId == session.principal?.userId) { "Orders are created for the authenticated principal only" }
        return translating {
            query(session, INSERT_ORDER, {
                setObject(1, courseId)
                setObject(2, invitationId)
                setLong(3, priceMinor)
                setString(4, currency.currencyCode)
                setString(5, idempotencyKey)
                setString(6, requestHash)
            }, ::order).single()
        }
    }

    override fun findOrder(session: TransactionalSession, orderId: UUID): SimulatedOrder? =
        query(session, "$SELECT_ORDER WHERE id = ?", { setObject(1, orderId) }, ::order).firstOrNull()

    override fun lockOrder(session: TransactionalSession, orderId: UUID): SimulatedOrder? =
        query(session, "$SELECT_ORDER WHERE id = ? FOR UPDATE", { setObject(1, orderId) }, ::order).firstOrNull()

    override fun resolveOrder(
        session: TransactionalSession,
        orderId: UUID,
        status: OrderStatus,
        resolvedAt: Instant,
        failureReason: String?,
    ): SimulatedOrder = translating {
        query(session, RESOLVE_ORDER, {
            setString(1, status.name.lowercase(Locale.ROOT))
            setString(2, failureReason)
            setTimestamp(3, Timestamp.from(resolvedAt))
            setObject(4, orderId)
        }, ::order).single()
    }

    override fun insertInvitation(
        session: TransactionalSession,
        courseId: UUID,
        companyId: UUID,
        mode: InvitationMode,
        recipientUserId: UUID?,
        maxUses: Int,
        expiresAt: Instant,
        codeDigest: String,
    ): CourseInvitation = translating {
        query(session, INSERT_INVITATION, {
            setObject(1, courseId)
            setObject(2, companyId)
            setString(3, mode.name.lowercase(Locale.ROOT))
            setObject(4, recipientUserId)
            setString(5, codeDigest)
            setInt(6, maxUses)
            setTimestamp(7, Timestamp.from(expiresAt))
        }, ::invitation).single()
    }

    override fun findInvitationByDigest(session: TransactionalSession, codeDigest: String): CourseInvitation? =
        query(session, "SELECT * FROM nexora.find_course_invitation(?, false)", { setString(1, codeDigest) }, ::invitation)
            .firstOrNull()

    override fun lockInvitationByDigest(session: TransactionalSession, codeDigest: String): CourseInvitation? =
        query(session, "SELECT * FROM nexora.find_course_invitation(?, true)", { setString(1, codeDigest) }, ::invitation)
            .firstOrNull()

    override fun lockInvitation(session: TransactionalSession, invitationId: UUID): CourseInvitation? =
        query(session, "SELECT * FROM nexora.lock_course_invitation(?)", { setObject(1, invitationId) }, ::invitation)
            .firstOrNull()

    override fun withdrawEnrollment(session: TransactionalSession, courseId: UUID): UUID? = translating {
        query(session, "SELECT nexora.withdraw_enrollment(?)", { setObject(1, courseId) }) {
            it.getObject(1, UUID::class.java)
        }.single()
    }

    override fun consumeInvitation(
        session: TransactionalSession,
        invitationId: UUID,
        userId: UUID,
        codeDigest: String?,
    ): CourseInvitation {
        check(userId == session.principal?.userId) { "Invitations are consumed by the authenticated principal only" }
        return translating {
            query(session, "SELECT * FROM nexora.consume_course_invitation(?, ?)", {
                setObject(1, invitationId)
                setString(2, codeDigest)
            }, ::invitation).single()
        }
    }

    override fun revokeInvitation(session: TransactionalSession, invitationId: UUID, revokedAt: Instant): CourseInvitation =
        translating {
            query(session, REVOKE_INVITATION, {
                setTimestamp(1, Timestamp.from(revokedAt))
                setObject(2, invitationId)
            }, ::invitation).single()
        }

    private fun <T> query(
        session: TransactionalSession,
        sql: String,
        bind: PreparedStatement.() -> Unit,
        map: (ResultSet) -> T,
    ): List<T> = session.connection.prepareStatement(sql).use { statement ->
        statement.bind()
        statement.executeQuery().use { rows -> buildList { while (rows.next()) add(map(rows)) } }
    }

    /** Map database invariant violations to stable domain errors instead of a generic 500. */
    private fun <T> translating(block: () -> T): T = try {
        block()
    } catch (error: SQLException) {
        throw when (error.sqlState) {
            FOREIGN_KEY_VIOLATION -> DomainConflictException(
                "profile_required", "Create your profile before enrolling or buying a course",
            )
            UNIQUE_VIOLATION -> DomainConflictException(
                "concurrent_change", "The enrollment or order changed concurrently; retry the request",
            )
            CHECK_VIOLATION -> DomainConflictException(
                "offer_changed", "The course offer or invitation no longer allows this operation",
            )
            INSUFFICIENT_PRIVILEGE -> ForbiddenOperationException(
                "enrollment_forbidden", "This operation is not backed by a valid grant",
            )
            else -> error
        }
    }

    private fun enrollment(rows: ResultSet) = Enrollment(
        id = rows.uuid("id"),
        courseId = rows.uuid("course_id"),
        userId = rows.uuid("user_id"),
        source = EnrollmentSource.valueOf(rows.getString("source").uppercase(Locale.ROOT)),
        orderId = rows.getObject("order_id", UUID::class.java),
        invitationId = rows.getObject("invitation_id", UUID::class.java),
        createdAt = rows.getTimestamp("created_at").toInstant(),
    )

    private fun order(rows: ResultSet) = SimulatedOrder(
        id = rows.uuid("id"),
        buyerId = rows.uuid("buyer_id"),
        courseId = rows.uuid("course_id"),
        invitationId = rows.getObject("invitation_id", UUID::class.java),
        priceMinor = rows.getLong("price_minor"),
        currency = Currency.getInstance(rows.getString("currency")),
        status = OrderStatus.valueOf(rows.getString("status").uppercase(Locale.ROOT)),
        createdAt = rows.getTimestamp("created_at").toInstant(),
        resolvedAt = rows.getTimestamp("resolved_at")?.toInstant(),
        failureReason = rows.getString("failure_reason"),
    )

    private fun invitation(rows: ResultSet) = CourseInvitation(
        id = rows.uuid("id"),
        courseId = rows.uuid("course_id"),
        companyId = rows.uuid("company_id"),
        mode = InvitationMode.valueOf(rows.getString("mode").uppercase(Locale.ROOT)),
        recipientUserId = rows.getObject("recipient_user_id", UUID::class.java),
        maxUses = rows.getInt("max_uses"),
        uses = rows.getInt("uses"),
        expiresAt = rows.getTimestamp("expires_at").toInstant(),
        revokedAt = rows.getTimestamp("revoked_at")?.toInstant(),
        createdBy = rows.uuid("created_by"),
        createdAt = rows.getTimestamp("created_at").toInstant(),
    )

    private fun ResultSet.uuid(column: String): UUID = getObject(column, UUID::class.java)

    private companion object {
        const val FOREIGN_KEY_VIOLATION = "23503"
        const val UNIQUE_VIOLATION = "23505"
        const val CHECK_VIOLATION = "23514"
        const val INSUFFICIENT_PRIVILEGE = "42501"

        const val LOCK_BUYER_COURSE = "SELECT pg_advisory_xact_lock(hashtextextended(?, 0))"

        const val ENROLLMENT_COLUMNS = "id, course_id, user_id, source, order_id, invitation_id, created_at"
        const val SELECT_ENROLLMENT = "SELECT $ENROLLMENT_COLUMNS FROM nexora.enrollments"
        const val ENSURE_LEARNER_PROFILE = """
            INSERT INTO nexora.profiles (id, display_name) VALUES (?, 'Estudiante')
            ON CONFLICT (id) DO NOTHING
        """
        const val LIST_ENROLLMENTS = """
            SELECT e.*, COALESCE(c.title, nexora.enrolled_course_title(e.course_id)) AS course_title
            FROM (
                $SELECT_ENROLLMENT WHERE user_id = ? AND status = 'active' ORDER BY created_at DESC, id LIMIT ? OFFSET ?
            ) e
            LEFT JOIN nexora.public_course_catalog c ON c.id = e.course_id
            ORDER BY e.created_at DESC, e.id
        """

        const val ORDER_COLUMNS = """id, buyer_id, course_id, invitation_id, price_minor, currency, status,
            failure_reason, request_hash, created_at, resolved_at"""
        const val SELECT_ORDER = "SELECT $ORDER_COLUMNS FROM nexora.simulated_orders"
        const val INSERT_ORDER = """
            INSERT INTO nexora.simulated_orders
                (course_id, invitation_id, price_minor, currency, idempotency_key, request_hash)
            VALUES (?, ?::uuid, ?, ?, ?, ?)
            RETURNING $ORDER_COLUMNS
        """
        const val RESOLVE_ORDER = """
            UPDATE nexora.simulated_orders
               SET status = ?, failure_reason = ?, resolved_at = ?
             WHERE id = ? AND status = 'pending'
            RETURNING $ORDER_COLUMNS
        """

        const val INVITATION_COLUMNS = """id, course_id, company_id, mode, recipient_user_id, max_uses, uses,
            expires_at, revoked_at, created_by, created_at"""
        const val INSERT_INVITATION = """
            INSERT INTO nexora.course_invitations
                (course_id, company_id, mode, recipient_user_id, code_digest, max_uses, expires_at)
            VALUES (?, ?, ?, ?::uuid, ?, ?, ?)
            RETURNING $INVITATION_COLUMNS
        """
        const val REVOKE_INVITATION = """
            UPDATE nexora.course_invitations
               SET revoked_at = ?
             WHERE id = ? AND revoked_at IS NULL
            RETURNING $INVITATION_COLUMNS
        """
    }
}
