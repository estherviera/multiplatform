package com.nexora.backend

import com.nexora.backend.application.enrollment.EnrollmentRepository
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

class EnrollmentServiceTest {
    private val company = UUID.randomUUID()
    private val admin = UUID.randomUUID()
    private val student = UUID.randomUUID()
    private val other = UUID.randomUUID()
    private val freeCourse = UUID.randomUUID()
    private val paidCourse = UUID.randomUUID()
    private val privateCourse = UUID.randomUUID()
    private val draftCourse = UUID.randomUUID()
    private val eur = Currency.getInstance("EUR")
    private val clock = MutableClock(Instant.parse("2026-12-01T10:00:00Z"))

    private val store = InMemoryEnrollmentStore().apply {
        offers[freeCourse] = offer(freeCourse, CourseStatus.PUBLISHED, CourseVisibility.PUBLIC, 0)
        offers[paidCourse] = offer(paidCourse, CourseStatus.PUBLISHED, CourseVisibility.PUBLIC, 4_900)
        offers[privateCourse] = offer(privateCourse, CourseStatus.PUBLISHED, CourseVisibility.PRIVATE, 2_500)
        offers[draftCourse] = offer(draftCourse, CourseStatus.DRAFT, CourseVisibility.PRIVATE, 0)
        admins += company to admin
    }
    private var simulatorOutcome = SimulatedPaymentOutcome.APPROVED
    private var nextCode = 0
    private val service = EnrollmentService(
        transactionManager = store.transactions,
        repository = store,
        paymentSimulator = PaymentSimulator { simulatorOutcome },
        codeGenerator = { "invitation-code-${nextCode++}-abcdefghijklmnop" },
        clock = clock,
    )

    // T11: free public course

    @Test
    fun `free public course enrolls once without an order and retries return the same enrollment`(): Unit = runBlocking {
        val first = service.enrollInFreeCourse(principal(student), freeCourse)
        val retry = service.enrollInFreeCourse(principal(student), freeCourse)

        assertTrue(first.created)
        assertEquals(EnrollmentSource.FREE, first.enrollment.source)
        assertEquals(first.enrollment, retry.enrollment)
        assertEquals(false, retry.created)
        assertEquals(1, store.enrollments.size)
        assertTrue(store.orders.isEmpty())
    }

    @Test
    fun `free enrollment rejects paid, private, draft, unknown and inactive company courses`(): Unit = runBlocking {
        assertEquals("payment_required", assertFailsWith<DomainConflictException> {
            service.enrollInFreeCourse(principal(student), paidCourse)
        }.code)
        for (hidden in listOf(privateCourse, draftCourse, UUID.randomUUID())) {
            assertFailsWith<ResourceNotFoundException> { service.enrollInFreeCourse(principal(student), hidden) }
        }
        store.offers[freeCourse] = store.offers.getValue(freeCourse).copy(companyActive = false)
        assertFailsWith<ResourceNotFoundException> { service.enrollInFreeCourse(principal(student), freeCourse) }
        assertTrue(store.enrollments.isEmpty())
    }

    // T12: simulated purchase

    @Test
    fun `purchase snapshots the server price and only completion grants access`(): Unit = runBlocking {
        val started = service.startPurchase(principal(student), paidCourse, "key-1")
        assertEquals(OrderStatus.PENDING, started.order.status)
        assertEquals(4_900, started.order.priceMinor)
        assertEquals(eur, started.order.currency)
        assertTrue(store.enrollments.isEmpty(), "A pending order grants nothing")

        // A later catalog change does not alter the historical price of the order.
        store.offers[paidCourse] = store.offers.getValue(paidCourse).copy(priceMinor = 9_900)
        val confirmed = service.confirmOrder(principal(student), started.order.id)

        assertEquals(OrderStatus.COMPLETED, confirmed.order.status)
        assertEquals(4_900, confirmed.order.priceMinor)
        val enrollment = assertNotNull(confirmed.enrollment)
        assertEquals(EnrollmentSource.PURCHASE, enrollment.source)
        assertEquals(started.order.id, enrollment.orderId)

        // Confirming again (for example after a lost response) returns the durable result.
        val replay = service.confirmOrder(principal(student), started.order.id)
        assertEquals(confirmed.order, replay.order)
        assertEquals(enrollment, replay.enrollment)
        assertEquals(1, store.enrollments.size)
    }

    @Test
    fun `idempotency key replays the same order and rejects a different body`(): Unit = runBlocking {
        val first = service.startPurchase(principal(student), paidCourse, "key-1")
        val replay = service.startPurchase(principal(student), paidCourse, "key-1")
        assertEquals(first.order, replay.order)
        assertTrue(replay.replayed)

        store.offers[freeCourse] = store.offers.getValue(freeCourse).copy(priceMinor = 100)
        assertEquals("idempotency_key_reused", assertFailsWith<DomainConflictException> {
            service.startPurchase(principal(student), freeCourse, "key-1")
        }.code)
        assertFailsWith<DomainValidationException> { service.startPurchase(principal(student), paidCourse, " ") }
        assertFailsWith<DomainValidationException> { service.startPurchase(principal(student), paidCourse, null) }
    }

    @Test
    fun `different keys for the same course reuse the pending order and never charge twice`(): Unit = runBlocking {
        val first = service.startPurchase(principal(student), paidCourse, "key-1")
        val second = service.startPurchase(principal(student), paidCourse, "key-2")
        assertEquals(first.order.id, second.order.id)
        assertEquals(1, store.orders.size)

        service.confirmOrder(principal(student), first.order.id)
        assertEquals("already_enrolled", assertFailsWith<DomainConflictException> {
            service.startPurchase(principal(student), paidCourse, "key-3")
        }.code)
        assertEquals(1, store.orders.values.count { it.order.status == OrderStatus.COMPLETED })
    }

    @Test
    fun `declined, cancelled and other buyers orders grant nothing and terminal states do not reopen`(): Unit = runBlocking {
        simulatorOutcome = SimulatedPaymentOutcome.DECLINED
        val declined = service.startPurchase(principal(student), paidCourse, "key-1").order
        val failed = service.confirmOrder(principal(student), declined.id)
        assertEquals(OrderStatus.FAILED, failed.order.status)
        assertEquals("payment_declined", failed.order.failureReason)
        assertNull(failed.enrollment)

        simulatorOutcome = SimulatedPaymentOutcome.APPROVED
        assertEquals("order_already_finalized", assertFailsWith<DomainConflictException> {
            service.confirmOrder(principal(student), declined.id)
        }.code)

        val pending = service.startPurchase(principal(student), paidCourse, "key-2").order
        assertFailsWith<ResourceNotFoundException> { service.confirmOrder(principal(other), pending.id) }
        assertFailsWith<ResourceNotFoundException> { service.cancelOrder(principal(other), pending.id) }

        val cancelled = service.cancelOrder(principal(student), pending.id)
        assertEquals(OrderStatus.CANCELLED, cancelled.status)
        assertEquals(cancelled, service.cancelOrder(principal(student), pending.id))
        assertFailsWith<DomainConflictException> { service.confirmOrder(principal(student), pending.id) }
        assertTrue(store.enrollments.isEmpty())
    }

    @Test
    fun `confirmation fails without access when the course is archived before payment`(): Unit = runBlocking {
        val order = service.startPurchase(principal(student), paidCourse, "key-1").order
        store.offers[paidCourse] = store.offers.getValue(paidCourse).copy(status = CourseStatus.ARCHIVED)

        val result = service.confirmOrder(principal(student), order.id)
        assertEquals(OrderStatus.FAILED, result.order.status)
        assertEquals("course_unavailable", result.order.failureReason)
        assertTrue(store.enrollments.isEmpty())
    }

    @Test
    fun `a failure while granting rolls back the order completion`(): Unit = runBlocking {
        val order = service.startPurchase(principal(student), paidCourse, "key-1").order
        store.failNextEnrollmentInsert = true

        assertFailsWith<IllegalStateException> { service.confirmOrder(principal(student), order.id) }
        assertEquals(OrderStatus.PENDING, store.orders.getValue(order.id).order.status)
        assertTrue(store.enrollments.isEmpty())

        assertEquals(OrderStatus.COMPLETED, service.confirmOrder(principal(student), order.id).order.status)
        assertEquals(1, store.enrollments.size)
    }

    @Test
    fun `free courses cannot be bought`(): Unit = runBlocking {
        assertEquals("course_is_free", assertFailsWith<DomainConflictException> {
            service.startPurchase(principal(student), freeCourse, "key-1")
        }.code)
        assertFailsWith<ResourceNotFoundException> { service.startPurchase(principal(student), privateCourse, "key-2") }
    }

    // T13: invitations

    @Test
    fun `only an active company admin issues invitations and only the digest is stored`(): Unit = runBlocking {
        val issued = service.issueInvitation(principal(admin), privateCourse, IssueInvitationCommand(InvitationMode.COMPLIMENTARY))
        assertEquals(privateCourse, issued.invitation.courseId)
        assertEquals(clock.instant().plus(Duration.ofDays(14)), issued.invitation.expiresAt)
        assertTrue(store.invitations.values.none { it.digest == issued.code })
        assertEquals(EnrollmentService.invitationCodeDigest(issued.code), store.invitations.getValue(issued.invitation.id).digest)

        assertFailsWith<ForbiddenOperationException> {
            service.issueInvitation(principal(student), privateCourse, IssueInvitationCommand(InvitationMode.COMPLIMENTARY))
        }
        assertEquals("course_not_published", assertFailsWith<DomainConflictException> {
            service.issueInvitation(principal(admin), draftCourse, IssueInvitationCommand(InvitationMode.COMPLIMENTARY))
        }.code)
        assertEquals("course_is_free", assertFailsWith<DomainConflictException> {
            service.issueInvitation(principal(admin), freeCourse, IssueInvitationCommand(InvitationMode.SIMULATED_PURCHASE))
        }.code)
        assertFailsWith<DomainValidationException> {
            service.issueInvitation(principal(admin), privateCourse, IssueInvitationCommand(InvitationMode.COMPLIMENTARY, maxUses = 0))
        }
        assertFailsWith<DomainValidationException> {
            service.issueInvitation(
                principal(admin), privateCourse,
                IssueInvitationCommand(InvitationMode.COMPLIMENTARY, maxUses = 2, recipientUserId = student),
            )
        }
    }

    @Test
    fun `complimentary invitation enrolls once and a retry does not use another slot`(): Unit = runBlocking {
        val code = issue(InvitationMode.COMPLIMENTARY, maxUses = 2).code

        val first = assertIs<InvitationRedemptionResult.Enrolled>(service.redeemInvitation(principal(student), code))
        val retry = assertIs<InvitationRedemptionResult.Enrolled>(service.redeemInvitation(principal(student), code))

        assertTrue(first.created)
        assertEquals(EnrollmentSource.INVITATION, first.enrollment.source)
        assertEquals(first.enrollment, retry.enrollment)
        assertEquals(1, store.invitations.values.single().invitation.uses)
        assertTrue(store.orders.isEmpty())
    }

    @Test
    fun `the last slot has one winner and rejected redemptions consume nothing`(): Unit = runBlocking {
        val code = issue(InvitationMode.COMPLIMENTARY, maxUses = 1).code
        service.redeemInvitation(principal(student), code)

        assertEquals("invitation_exhausted", assertFailsWith<DomainConflictException> {
            service.redeemInvitation(principal(other), code)
        }.code)
        assertEquals(1, store.enrollments.size)
        assertEquals(1, store.invitations.values.single().invitation.uses)
    }

    @Test
    fun `invalid, foreign, revoked and expired codes grant nothing`(): Unit = runBlocking {
        assertFailsWith<DomainValidationException> { service.redeemInvitation(principal(student), "short") }
        assertFailsWith<ResourceNotFoundException> {
            service.redeemInvitation(principal(student), "unknown-code-abcdefghijklmnopqrstuvwxyz")
        }

        val addressed = service.issueInvitation(
            principal(admin), privateCourse,
            IssueInvitationCommand(InvitationMode.COMPLIMENTARY, recipientUserId = other),
        )
        assertFailsWith<ResourceNotFoundException> { service.redeemInvitation(principal(student), addressed.code) }

        val revoked = issue(InvitationMode.COMPLIMENTARY)
        assertFailsWith<ResourceNotFoundException> { service.revokeInvitation(principal(student), revoked.invitation.id) }
        service.revokeInvitation(principal(admin), revoked.invitation.id)
        assertEquals("invitation_revoked", assertFailsWith<DomainConflictException> {
            service.redeemInvitation(principal(student), revoked.code)
        }.code)

        val expiring = issue(InvitationMode.COMPLIMENTARY)
        clock.advance(Duration.ofDays(15))
        assertEquals("invitation_expired", assertFailsWith<DomainConflictException> {
            service.redeemInvitation(principal(student), expiring.code)
        }.code)
        assertTrue(store.enrollments.isEmpty())
    }

    @Test
    fun `paid invitation needs a completed purchase and consumes its slot only on confirmation`(): Unit = runBlocking {
        val code = issue(InvitationMode.SIMULATED_PURCHASE, maxUses = 1).code

        val redeemed = assertIs<InvitationRedemptionResult.PaymentRequired>(service.redeemInvitation(principal(student), code))
        assertEquals(2_500, redeemed.order.priceMinor)
        assertEquals(0, store.invitations.values.single().invitation.uses)
        assertTrue(store.enrollments.isEmpty(), "Redeeming a paid invitation never opens the content")

        val again = assertIs<InvitationRedemptionResult.PaymentRequired>(service.redeemInvitation(principal(student), code))
        assertEquals(redeemed.order.id, again.order.id)

        val confirmed = service.confirmOrder(principal(student), redeemed.order.id)
        assertEquals(OrderStatus.COMPLETED, confirmed.order.status)
        assertEquals(redeemed.order.invitationId, confirmed.enrollment?.invitationId)
        assertEquals(1, store.invitations.values.single().invitation.uses)
    }

    @Test
    fun `paid invitation that expires or is exhausted before confirmation fails without access`(): Unit = runBlocking {
        val code = issue(InvitationMode.SIMULATED_PURCHASE, maxUses = 1).code
        val studentOrder = assertIs<InvitationRedemptionResult.PaymentRequired>(service.redeemInvitation(principal(student), code)).order
        val otherOrder = assertIs<InvitationRedemptionResult.PaymentRequired>(service.redeemInvitation(principal(other), code)).order

        assertEquals(OrderStatus.COMPLETED, service.confirmOrder(principal(other), otherOrder.id).order.status)
        val lost = service.confirmOrder(principal(student), studentOrder.id)
        assertEquals(OrderStatus.FAILED, lost.order.status)
        assertEquals("invitation_exhausted", lost.order.failureReason)

        val expiring = issue(InvitationMode.SIMULATED_PURCHASE, maxUses = 5).code
        val third = UUID.randomUUID()
        val order = assertIs<InvitationRedemptionResult.PaymentRequired>(service.redeemInvitation(principal(third), expiring)).order
        clock.advance(Duration.ofDays(15))
        assertEquals("invitation_expired", service.confirmOrder(principal(third), order.id).order.failureReason)

        assertEquals(setOf(other), store.enrollments.values.map { it.userId }.toSet())
    }

    @Test
    fun `my enrollments lists only the caller's courses`(): Unit = runBlocking {
        service.enrollInFreeCourse(principal(student), freeCourse)
        service.enrollInFreeCourse(principal(other), freeCourse)

        val page = service.listMyEnrollments(principal(student), PageRequest())
        assertEquals(listOf(student), page.items.map { it.userId })
        assertNotEquals(page.items.single().id, store.enrollments.values.first { it.userId == other }.id)
    }

    private suspend fun issue(mode: InvitationMode, maxUses: Int = 1) =
        service.issueInvitation(principal(admin), privateCourse, IssueInvitationCommand(mode, maxUses = maxUses))

    private fun offer(id: UUID, status: CourseStatus, visibility: CourseVisibility, price: Long) =
        CourseOffer(id, company, status, visibility, price, eur, companyActive = true)

    private fun principal(userId: UUID) = AuthenticatedPrincipal(
        userId = userId,
        issuer = "https://auth.example.test",
        audience = "authenticated",
        expiresAt = Instant.parse("2030-01-01T00:00:00Z"),
    )

    private class MutableClock(private var now: Instant) : Clock() {
        fun advance(duration: Duration) { now = now.plus(duration) }
        override fun instant(): Instant = now
        override fun getZone() = ZoneOffset.UTC
        override fun withZone(zone: java.time.ZoneId?) = this
    }

    private data class StoredOrder(val order: SimulatedOrder, val key: String?, val hash: String?)
    private data class StoredInvitation(val invitation: CourseInvitation, val digest: String, val redeemedBy: Set<UUID>)

    /** Single-threaded store whose transactions restore the previous state when the block throws. */
    private inner class InMemoryEnrollmentStore : EnrollmentRepository {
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

        override fun listEnrollments(session: TransactionalSession, userId: UUID, page: PageRequest): PagedResult<Enrollment> {
            val mine = enrollments.values.filter { it.userId == userId }
            return PagedResult(mine.drop(page.offset).take(page.limit), page.limit, page.offset, mine.size > page.offset + page.limit)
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
            check(userId !in stored.redeemedBy) { "one redemption per user" }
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
}
