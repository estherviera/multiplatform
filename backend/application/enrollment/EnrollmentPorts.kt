package com.nexora.backend.application.enrollment

import com.nexora.backend.application.persistence.TransactionalSession
import com.nexora.backend.domain.enrollment.CourseInvitation
import com.nexora.backend.domain.enrollment.CourseOffer
import com.nexora.backend.domain.enrollment.Enrollment
import com.nexora.backend.domain.enrollment.EnrollmentSource
import com.nexora.backend.domain.enrollment.InvitationMode
import com.nexora.backend.domain.enrollment.OrderStatus
import com.nexora.backend.domain.enrollment.SimulatedOrder
import com.nexora.backend.domain.multitenant.PageRequest
import com.nexora.backend.domain.multitenant.PagedResult
import java.time.Instant
import java.util.Currency
import java.util.UUID

data class StoredOrderRequest(
    val order: SimulatedOrder,
    val requestHash: String,
)

data class ListedEnrollment(val enrollment: Enrollment, val courseTitle: String?)

/**
 * Persistence for phase 4. Every method runs inside the caller's authenticated transaction; the
 * service decides the rules and the adapter keeps the database invariants (uniqueness, locks, RLS).
 */
interface EnrollmentRepository {
    /** Serialize all enrollment and order work of one buyer on one course until commit. */
    fun lockBuyerCourse(session: TransactionalSession, buyerId: UUID, courseId: UUID)

    /** Course status, visibility, price and company state, locked against concurrent changes. */
    fun lockCourseOffer(session: TransactionalSession, courseId: UUID): CourseOffer?

    fun isActiveCompanyAdmin(session: TransactionalSession, companyId: UUID): Boolean

    fun findActiveEnrollment(session: TransactionalSession, courseId: UUID, userId: UUID): Enrollment?

    fun insertEnrollment(
        session: TransactionalSession,
        courseId: UUID,
        userId: UUID,
        source: EnrollmentSource,
        orderId: UUID?,
        invitationId: UUID?,
    ): Enrollment

    fun listEnrollments(session: TransactionalSession, userId: UUID, page: PageRequest): PagedResult<ListedEnrollment>

    /** Marks the caller's active enrollment in the course as withdrawn; returns its id, or null if none. */
    fun withdrawEnrollment(session: TransactionalSession, courseId: UUID): UUID?

    fun findOrderByIdempotencyKey(session: TransactionalSession, buyerId: UUID, idempotencyKey: String): StoredOrderRequest?

    fun findPendingOrder(session: TransactionalSession, buyerId: UUID, courseId: UUID): SimulatedOrder?

    fun insertOrder(
        session: TransactionalSession,
        buyerId: UUID,
        courseId: UUID,
        invitationId: UUID?,
        priceMinor: Long,
        currency: Currency,
        idempotencyKey: String?,
        requestHash: String?,
    ): SimulatedOrder

    /** Read an order of the current principal without locking it. Orders of other buyers are not visible. */
    fun findOrder(session: TransactionalSession, orderId: UUID): SimulatedOrder?

    /** Lock an order of the current principal. Take the buyer/course lock first to keep a stable lock order. */
    fun lockOrder(session: TransactionalSession, orderId: UUID): SimulatedOrder?

    fun resolveOrder(
        session: TransactionalSession,
        orderId: UUID,
        status: OrderStatus,
        resolvedAt: Instant,
        failureReason: String?,
    ): SimulatedOrder

    fun insertInvitation(
        session: TransactionalSession,
        courseId: UUID,
        companyId: UUID,
        mode: InvitationMode,
        recipientUserId: UUID?,
        maxUses: Int,
        expiresAt: Instant,
        codeDigest: String,
    ): CourseInvitation

    /**
     * Resolve a code digest without locking; lock it with [lockInvitationByDigest] after the buyer/course
     * lock. Invitations addressed to another user are not returned.
     */
    fun findInvitationByDigest(session: TransactionalSession, codeDigest: String): CourseInvitation?

    fun lockInvitationByDigest(session: TransactionalSession, codeDigest: String): CourseInvitation?

    /** Lock an invitation visible to the principal: as admin of its company or as buyer of an order that uses it. */
    fun lockInvitation(session: TransactionalSession, invitationId: UUID): CourseInvitation?

    /**
     * Count one use and record that [userId] redeemed the invitation. The caller proves its right to the
     * invitation with [codeDigest] (complimentary redemption) or with a pending order that uses it.
     */
    fun consumeInvitation(session: TransactionalSession, invitationId: UUID, userId: UUID, codeDigest: String?): CourseInvitation

    fun revokeInvitation(session: TransactionalSession, invitationId: UUID, revokedAt: Instant): CourseInvitation
}

/** Decides the outcome of a simulated payment. It never sees or stores real payment data. */
fun interface PaymentSimulator {
    fun decide(order: SimulatedOrder): SimulatedPaymentOutcome
}

enum class SimulatedPaymentOutcome {
    APPROVED,
    DECLINED,
}

object ApprovingPaymentSimulator : PaymentSimulator {
    override fun decide(order: SimulatedOrder): SimulatedPaymentOutcome = SimulatedPaymentOutcome.APPROVED
}
