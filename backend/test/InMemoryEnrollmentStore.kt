package com.nexora.backend

import com.nexora.backend.application.enrollment.EnrollmentRepository
import com.nexora.backend.application.enrollment.ListedEnrollment
import com.nexora.backend.application.enrollment.EnrollmentService
import com.nexora.backend.application.enrollment.InvitationRedemptionResult
import com.nexora.backend.application.enrollment.IssueInvitationCommand
import com.nexora.backend.application.enrollment.PaymentSimulator
import com.nexora.backend.application.enrollment.SimulatedPaymentOutcome
import com.nexora.backend.application.enrollment.StoredOrderRequest
import com.nexora.backend.application.multitenant.DomainConflictException
import com.nexora.backend.application.multitenant.DomainValidationException
import com.nexora.backend.application.multitenant.ForbiddenOperationException
import com.nexora.backend.application.multitenant.ResourceNotFoundException
import com.nexora.backend.application.persistence.TransactionManager
import com.nexora.backend.application.persistence.TransactionalSession
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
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
import java.sql.Connection
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.Currency
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

data class StoredOrder(val order: SimulatedOrder, val key: String?, val hash: String?)
data class StoredInvitation(val invitation: CourseInvitation, val digest: String, val redeemedBy: Set<UUID>)

/** Single-threaded store whose transactions restore the previous state when the block throws. */
class InMemoryEnrollmentStore(private val clock: Clock) : EnrollmentRepository {
    val offers = mutableMapOf<UUID, CourseOffer>()
    val admins = mutableSetOf<Pair<UUID, UUID>>()
    var enrollments = linkedMapOf<UUID, Enrollment>()
    var orders = linkedMapOf<UUID, StoredOrder>()
    var invitations = linkedMapOf<UUID, StoredInvitation>()
    var failNextEnrollmentInsert = false

    val transactions = object : TransactionManager {
        override suspend fun <T> inAuthenticatedTransaction(
            principal: AuthenticatedPrincipal,
            readOnly: Boolean,
            block: (TransactionalSession) -> T,
        ): T {
            val snapshot = Triple(LinkedHashMap(enrollments), LinkedHashMap(orders), LinkedHashMap(invitations))
            return try {
                block(FakeSession(principal))
            } catch (failure: Throwable) {
                enrollments = snapshot.first
                orders = snapshot.second
                invitations = snapshot.third
                throw failure
            }
        }

        override suspend fun <T> inInfrastructureTransaction(readOnly: Boolean, block: (TransactionalSession) -> T): T =
            error("unused")
    }

    private inner class FakeSession(override val principal: AuthenticatedPrincipal) : TransactionalSession {
        override val connection: Connection get() = error("in-memory session has no JDBC connection")
    }

    private fun actor(session: TransactionalSession) = session.principal!!.userId

    override fun lockBuyerCourse(session: TransactionalSession, buyerId: UUID, courseId: UUID) = Unit

    override fun lockCourseOffer(session: TransactionalSession, courseId: UUID) = offers[courseId]

    override fun isActiveCompanyAdmin(session: TransactionalSession, companyId: UUID) =
        (companyId to actor(session)) in admins

    override fun findActiveEnrollment(session: TransactionalSession, courseId: UUID, userId: UUID) =
        enrollments.values.firstOrNull { it.courseId == courseId && it.userId == userId }

    override fun insertEnrollment(
        session: TransactionalSession, courseId: UUID, userId: UUID, source: EnrollmentSource,
        orderId: UUID?, invitationId: UUID?,
    ): Enrollment {
        check(!failNextEnrollmentInsert.also { failNextEnrollmentInsert = false }) { "simulated failure" }
        check(findActiveEnrollment(session, courseId, userId) == null) { "unique active enrollment" }
        return Enrollment(UUID.randomUUID(), courseId, userId, source, orderId, invitationId, clock.instant())
            .also { enrollments[it.id] = it }
    }

    val publicCourseTitles = mutableMapOf<UUID, String>()
    val withdrawn = mutableListOf<Enrollment>()

    override fun withdrawEnrollment(session: TransactionalSession, courseId: UUID): UUID? {
        val userId = session.principal?.userId
        val active = enrollments.values.firstOrNull { it.courseId == courseId && it.userId == userId } ?: return null
        enrollments.remove(active.id)
        withdrawn += active
        return active.id
    }
    /** Title of any course, as V32 reveals it to its enrolled learners. */
    val courseTitles = mutableMapOf<UUID, String>()

    override fun listEnrollments(session: TransactionalSession, userId: UUID, page: PageRequest): PagedResult<ListedEnrollment> {
        val mine = enrollments.values.filter { it.userId == userId }
        val items = mine.drop(page.offset).take(page.limit).map { ListedEnrollment(it, publicCourseTitles[it.courseId] ?: courseTitles[it.courseId]) }
        return PagedResult(items, page.limit, page.offset, mine.size > page.offset + page.limit)
    }

    override fun findOrderByIdempotencyKey(session: TransactionalSession, buyerId: UUID, idempotencyKey: String) =
        orders.values.firstOrNull { it.order.buyerId == buyerId && it.key == idempotencyKey }
            ?.let { StoredOrderRequest(it.order, it.hash!!) }

    override fun findPendingOrder(session: TransactionalSession, buyerId: UUID, courseId: UUID) =
        orders.values.map { it.order }
            .firstOrNull { it.buyerId == buyerId && it.courseId == courseId && it.status == OrderStatus.PENDING }

    override fun insertOrder(
        session: TransactionalSession, buyerId: UUID, courseId: UUID, invitationId: UUID?,
        priceMinor: Long, currency: Currency, idempotencyKey: String?, requestHash: String?,
    ): SimulatedOrder {
        val order = SimulatedOrder(
            UUID.randomUUID(), buyerId, courseId, invitationId, priceMinor, currency, OrderStatus.PENDING, clock.instant(),
        )
        orders[order.id] = StoredOrder(order, idempotencyKey, requestHash)
        return order
    }

    override fun findOrder(session: TransactionalSession, orderId: UUID) =
        orders[orderId]?.order?.takeIf { it.buyerId == actor(session) }

    override fun lockOrder(session: TransactionalSession, orderId: UUID) = findOrder(session, orderId)

    override fun resolveOrder(
        session: TransactionalSession, orderId: UUID, status: OrderStatus, resolvedAt: Instant, failureReason: String?,
    ): SimulatedOrder {
        val stored = orders.getValue(orderId)
        check(stored.order.status == OrderStatus.PENDING) { "terminal orders do not change" }
        val resolved = stored.order.copy(status = status, resolvedAt = resolvedAt, failureReason = failureReason)
        orders[orderId] = stored.copy(order = resolved)
        return resolved
    }

    override fun insertInvitation(
        session: TransactionalSession, courseId: UUID, companyId: UUID, mode: InvitationMode,
        recipientUserId: UUID?, maxUses: Int, expiresAt: Instant, codeDigest: String,
    ): CourseInvitation {
        val invitation = CourseInvitation(
            UUID.randomUUID(), courseId, companyId, mode, recipientUserId, maxUses, 0, expiresAt, null,
            actor(session), clock.instant(),
        )
        invitations[invitation.id] = StoredInvitation(invitation, codeDigest, emptySet())
        return invitation
    }

    override fun findInvitationByDigest(session: TransactionalSession, codeDigest: String) =
        invitations.values.firstOrNull { it.digest == codeDigest }?.invitation
            ?.takeIf { it.isAddressedTo(actor(session)) }

    override fun lockInvitationByDigest(session: TransactionalSession, codeDigest: String) =
        findInvitationByDigest(session, codeDigest)

    override fun lockInvitation(session: TransactionalSession, invitationId: UUID): CourseInvitation? {
        val invitation = invitations[invitationId]?.invitation ?: return null
        val visible = (invitation.companyId to actor(session)) in admins ||
            orders.values.any { it.order.buyerId == actor(session) && it.order.invitationId == invitationId }
        return invitation.takeIf { visible }
    }

    override fun consumeInvitation(
        session: TransactionalSession, invitationId: UUID, userId: UUID, codeDigest: String?,
    ): CourseInvitation {
        val stored = invitations.getValue(invitationId)
        check(codeDigest == stored.digest || orders.values.any {
            it.order.buyerId == userId && it.order.invitationId == invitationId && it.order.status == OrderStatus.PENDING
        }) { "caller must prove its right to the invitation" }
        // V33: a learner who withdrew may redeem the same code again; it still uses a slot.
        val updated = stored.invitation.copy(uses = stored.invitation.uses + 1)
        invitations[invitationId] = stored.copy(invitation = updated, redeemedBy = stored.redeemedBy + userId)
        return updated
    }

    override fun revokeInvitation(session: TransactionalSession, invitationId: UUID, revokedAt: Instant): CourseInvitation {
        val stored = invitations.getValue(invitationId)
        val updated = stored.invitation.copy(revokedAt = revokedAt)
        invitations[invitationId] = stored.copy(invitation = updated)
        return updated
    }
}
