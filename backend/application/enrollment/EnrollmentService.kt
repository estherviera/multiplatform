package com.nexora.backend.application.enrollment

import com.nexora.backend.application.multitenant.DomainConflictException
import com.nexora.backend.application.multitenant.DomainValidationException
import com.nexora.backend.application.multitenant.ForbiddenOperationException
import com.nexora.backend.application.multitenant.ResourceNotFoundException
import com.nexora.backend.application.multitenant.ValidationViolation
import com.nexora.backend.application.persistence.TransactionManager
import com.nexora.backend.application.persistence.TransactionalSession
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.courses.CourseStatus
import com.nexora.backend.domain.enrollment.CourseInvitation
import com.nexora.backend.domain.enrollment.CourseOffer
import com.nexora.backend.domain.enrollment.Enrollment
import com.nexora.backend.domain.enrollment.EnrollmentSource
import com.nexora.backend.domain.enrollment.InvitationMode
import com.nexora.backend.domain.enrollment.InvitationUnavailability
import com.nexora.backend.domain.enrollment.OrderStatus
import com.nexora.backend.domain.enrollment.SimulatedOrder
import com.nexora.backend.domain.multitenant.PageRequest
import com.nexora.backend.domain.multitenant.PagedResult
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.util.Base64
import java.util.UUID

data class FreeEnrollmentResult(val enrollment: Enrollment, val created: Boolean)

data class PurchaseStartResult(val order: SimulatedOrder, val replayed: Boolean)

sealed interface InvitationRedemptionResult {
    data class Enrolled(val enrollment: Enrollment, val created: Boolean) : InvitationRedemptionResult
    data class PaymentRequired(val order: SimulatedOrder) : InvitationRedemptionResult
}

/** Outcome of confirming an order. [enrollment] is set only when the order is COMPLETED. */
data class OrderConfirmationResult(val order: SimulatedOrder, val enrollment: Enrollment?)

data class IssueInvitationCommand(
    val mode: InvitationMode,
    val maxUses: Int = 1,
    val validFor: Duration = DEFAULT_INVITATION_VALIDITY,
    val recipientUserId: UUID? = null,
) {
    companion object {
        val DEFAULT_INVITATION_VALIDITY: Duration = Duration.ofDays(14)
    }
}

/** The raw [code] is returned only here; the database keeps its digest. */
data class IssuedInvitation(val invitation: CourseInvitation, val code: String)

fun interface InvitationCodeGenerator {
    fun newCode(): String
}

object SecureInvitationCodeGenerator : InvitationCodeGenerator {
    private val random = SecureRandom()

    override fun newCode(): String {
        val bytes = ByteArray(32)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }
}

/**
 * Phase 4: enrollment in free courses, simulated purchases and course invitations.
 *
 * Every flow runs in one authenticated transaction. The buyer and course pair is locked first, so
 * competing requests are serialized, and the active-enrollment check plus the insert happen under
 * that lock. Prices always come from the server, and a PENDING order never grants access.
 */
class EnrollmentService(
    private val transactionManager: TransactionManager,
    private val repository: EnrollmentRepository,
    private val paymentSimulator: PaymentSimulator = ApprovingPaymentSimulator,
    private val codeGenerator: InvitationCodeGenerator = SecureInvitationCodeGenerator,
    private val clock: Clock = Clock.systemUTC(),
) {
    suspend fun enrollInFreeCourse(principal: AuthenticatedPrincipal, courseId: UUID): FreeEnrollmentResult =
        transactionManager.inAuthenticatedTransaction(principal) { session ->
            repository.lockBuyerCourse(session, principal.userId, courseId)
            val offer = publicOffer(session, courseId)
            if (offer.priceMinor > 0) {
                throw DomainConflictException("payment_required", "This course requires a simulated purchase")
            }
            repository.findActiveEnrollment(session, courseId, principal.userId)
                ?.let { return@inAuthenticatedTransaction FreeEnrollmentResult(it, created = false) }
            val enrollment = repository.insertEnrollment(
                session, courseId, principal.userId, EnrollmentSource.FREE, orderId = null, invitationId = null,
            )
            FreeEnrollmentResult(enrollment, created = true)
        }

    suspend fun startPurchase(
        principal: AuthenticatedPrincipal,
        courseId: UUID,
        idempotencyKey: String?,
    ): PurchaseStartResult {
        val key = validIdempotencyKey(idempotencyKey)
        val requestHash = sha256Hex("purchase\n$courseId")
        return transactionManager.inAuthenticatedTransaction(principal) { session ->
            repository.findOrderByIdempotencyKey(session, principal.userId, key)?.let { stored ->
                if (stored.requestHash != requestHash) {
                    throw DomainConflictException(
                        "idempotency_key_reused",
                        "This Idempotency-Key was already used for a different request",
                    )
                }
                return@inAuthenticatedTransaction PurchaseStartResult(stored.order, replayed = true)
            }

            repository.lockBuyerCourse(session, principal.userId, courseId)
            val offer = publicOffer(session, courseId)
            if (offer.priceMinor == 0L) {
                throw DomainConflictException("course_is_free", "Free courses are enrolled without an order")
            }
            if (repository.findActiveEnrollment(session, courseId, principal.userId) != null) {
                throw DomainConflictException("already_enrolled", "You are already enrolled in this course")
            }
            // A second key for the same course must not open a second charge.
            repository.findPendingOrder(session, principal.userId, courseId)
                ?.let { return@inAuthenticatedTransaction PurchaseStartResult(it, replayed = true) }

            val order = repository.insertOrder(
                session, principal.userId, courseId, invitationId = null,
                priceMinor = offer.priceMinor, currency = offer.currency,
                idempotencyKey = key, requestHash = requestHash,
            )
            PurchaseStartResult(order, replayed = false)
        }
    }

    suspend fun confirmOrder(principal: AuthenticatedPrincipal, orderId: UUID): OrderConfirmationResult =
        transactionManager.inAuthenticatedTransaction(principal) { session ->
            val initial = repository.findOrder(session, orderId)?.takeIf { it.buyerId == principal.userId }
                ?: throw orderNotFound()
            repository.lockBuyerCourse(session, principal.userId, initial.courseId)
            val order = ownOrder(session, principal, orderId)

            when (order.status) {
                OrderStatus.COMPLETED -> return@inAuthenticatedTransaction OrderConfirmationResult(
                    order, repository.findActiveEnrollment(session, order.courseId, principal.userId),
                )
                OrderStatus.FAILED, OrderStatus.CANCELLED -> throw DomainConflictException(
                    "order_already_finalized", "This order was already finalized and cannot be confirmed",
                )
                OrderStatus.PENDING -> Unit
            }

            val now = clock.instant()
            fun finish(status: OrderStatus, reason: String) =
                OrderConfirmationResult(repository.resolveOrder(session, order.id, status, now, reason), null)

            val offer = repository.lockCourseOffer(session, order.courseId)
            if (offer == null || !offer.isOpenForEnrollment) {
                return@inAuthenticatedTransaction finish(OrderStatus.FAILED, "course_unavailable")
            }
            if (repository.findActiveEnrollment(session, order.courseId, principal.userId) != null) {
                return@inAuthenticatedTransaction finish(OrderStatus.CANCELLED, "already_enrolled")
            }

            val invitation = order.invitationId?.let { invitationId ->
                val locked = repository.lockInvitation(session, invitationId)
                    ?: return@inAuthenticatedTransaction finish(OrderStatus.FAILED, "invitation_unavailable")
                locked.unavailability(now)?.let {
                    return@inAuthenticatedTransaction finish(OrderStatus.FAILED, invitationReason(it))
                }
                if (!locked.isAddressedTo(principal.userId) || locked.courseId != order.courseId) {
                    return@inAuthenticatedTransaction finish(OrderStatus.FAILED, "invitation_unavailable")
                }
                locked
            }

            if (paymentSimulator.decide(order) == SimulatedPaymentOutcome.DECLINED) {
                return@inAuthenticatedTransaction finish(OrderStatus.FAILED, "payment_declined")
            }

            // The quota of a paid invitation is consumed only here, under lock, together with the grant.
            invitation?.let { repository.consumeInvitation(session, it.id, principal.userId, codeDigest = null) }
            val completed = repository.resolveOrder(session, order.id, OrderStatus.COMPLETED, now, null)
            val enrollment = repository.insertEnrollment(
                session, order.courseId, principal.userId, EnrollmentSource.PURCHASE,
                orderId = order.id, invitationId = order.invitationId,
            )
            OrderConfirmationResult(completed, enrollment)
        }

    suspend fun cancelOrder(principal: AuthenticatedPrincipal, orderId: UUID): SimulatedOrder =
        transactionManager.inAuthenticatedTransaction(principal) { session ->
            val initial = repository.findOrder(session, orderId)?.takeIf { it.buyerId == principal.userId }
                ?: throw orderNotFound()
            repository.lockBuyerCourse(session, principal.userId, initial.courseId)
            val order = ownOrder(session, principal, orderId)
            when (order.status) {
                OrderStatus.PENDING -> repository.resolveOrder(session, order.id, OrderStatus.CANCELLED, clock.instant(), "cancelled_by_buyer")
                OrderStatus.CANCELLED -> order
                OrderStatus.COMPLETED, OrderStatus.FAILED -> throw DomainConflictException(
                    "order_already_finalized", "This order was already finalized and cannot be cancelled",
                )
            }
        }

    suspend fun redeemInvitation(principal: AuthenticatedPrincipal, code: String?): InvitationRedemptionResult {
        val digest = invitationCodeDigest(validInvitationCode(code))
        return transactionManager.inAuthenticatedTransaction(principal) { session ->
            val found = repository.findInvitationByDigest(session, digest)
                ?.takeIf { it.isAddressedTo(principal.userId) }
                ?: throw invitationNotFound()
            repository.lockBuyerCourse(session, principal.userId, found.courseId)
            // Confirmation already takes the course lock before the invitation lock.
            val offer = repository.lockCourseOffer(session, found.courseId)
            val invitation = repository.lockInvitationByDigest(session, digest)
                ?.takeIf { it.id == found.id && it.isAddressedTo(principal.userId) }
                ?: throw invitationNotFound()
            if (offer == null || !offer.isOpenForEnrollment || offer.companyId != invitation.companyId) {
                throw DomainConflictException("course_unavailable", "The invited course is not available")
            }
            // Retrying a successful redemption returns the existing access without using another slot.
            repository.findActiveEnrollment(session, invitation.courseId, principal.userId)?.let {
                return@inAuthenticatedTransaction InvitationRedemptionResult.Enrolled(it, created = false)
            }
            invitation.unavailability(clock.instant())?.let { reason ->
                throw DomainConflictException(invitationReason(reason), "This invitation can no longer be used")
            }

            when (invitation.mode) {
                InvitationMode.COMPLIMENTARY -> {
                    repository.consumeInvitation(session, invitation.id, principal.userId, digest)
                    val enrollment = repository.insertEnrollment(
                        session, invitation.courseId, principal.userId, EnrollmentSource.INVITATION,
                        orderId = null, invitationId = invitation.id,
                    )
                    InvitationRedemptionResult.Enrolled(enrollment, created = true)
                }
                InvitationMode.SIMULATED_PURCHASE -> {
                    val pending = repository.findPendingOrder(session, principal.userId, invitation.courseId)
                    if (pending != null) {
                        if (pending.invitationId == invitation.id) {
                            return@inAuthenticatedTransaction InvitationRedemptionResult.PaymentRequired(pending)
                        }
                        throw DomainConflictException(
                            "pending_order_exists", "Another order for this course is still pending",
                        )
                    }
                    if (offer.priceMinor == 0L) {
                        throw DomainConflictException("course_is_free", "The invited course has no price to pay")
                    }
                    val order = repository.insertOrder(
                        session, principal.userId, invitation.courseId, invitation.id,
                        priceMinor = offer.priceMinor, currency = offer.currency,
                        idempotencyKey = null, requestHash = null,
                    )
                    InvitationRedemptionResult.PaymentRequired(order)
                }
            }
        }
    }

    suspend fun issueInvitation(
        principal: AuthenticatedPrincipal,
        courseId: UUID,
        command: IssueInvitationCommand,
    ): IssuedInvitation {
        validateInvitationCommand(command)
        return transactionManager.inAuthenticatedTransaction(principal) { session ->
            val offer = repository.lockCourseOffer(session, courseId) ?: throw courseNotFound()
            if (!repository.isActiveCompanyAdmin(session, offer.companyId)) {
                throw ForbiddenOperationException(
                    "invitation_management_forbidden", "Only an active admin of the course company can manage invitations",
                )
            }
            if (offer.status != CourseStatus.PUBLISHED || !offer.companyActive) {
                throw DomainConflictException("course_not_published", "Invitations require a published course")
            }
            if (command.mode == InvitationMode.SIMULATED_PURCHASE && offer.priceMinor == 0L) {
                throw DomainConflictException("course_is_free", "Paid invitations require a priced course")
            }
            val code = codeGenerator.newCode()
            val invitation = repository.insertInvitation(
                session, courseId, offer.companyId, command.mode, command.recipientUserId,
                command.maxUses, clock.instant().plus(command.validFor), invitationCodeDigest(code),
            )
            IssuedInvitation(invitation, code)
        }
    }

    suspend fun revokeInvitation(principal: AuthenticatedPrincipal, invitationId: UUID): CourseInvitation =
        transactionManager.inAuthenticatedTransaction(principal) { session ->
            val invitation = repository.lockInvitation(session, invitationId) ?: throw invitationNotFound()
            if (!repository.isActiveCompanyAdmin(session, invitation.companyId)) throw invitationNotFound()
            if (invitation.revokedAt != null) invitation
            else repository.revokeInvitation(session, invitation.id, clock.instant())
        }

    /**
     * Voluntary withdrawal. Progress and certificates stay as history; access ends and the learner may
     * enroll again later with fresh progress. Paid enrollments are kept: buying again is not defined.
     */
    suspend fun withdrawEnrollment(principal: AuthenticatedPrincipal, courseId: UUID) {
        transactionManager.inAuthenticatedTransaction(principal) { session ->
            repository.lockBuyerCourse(session, principal.userId, courseId)
            val active = repository.findActiveEnrollment(session, courseId, principal.userId) ?: throw enrollmentNotFound()
            if (active.source == EnrollmentSource.PURCHASE) {
                throw DomainConflictException("paid_enrollment", "Paid enrollments cannot be withdrawn")
            }
            repository.withdrawEnrollment(session, courseId) ?: throw enrollmentNotFound()
        }
    }

    suspend fun listMyEnrollments(principal: AuthenticatedPrincipal, page: PageRequest): PagedResult<ListedEnrollment> =
        transactionManager.inAuthenticatedTransaction(principal, readOnly = true) { session ->
            repository.listEnrollments(session, principal.userId, page)
        }

    /** Courses offered to anyone must be published, public and from an active company. */
    private fun publicOffer(session: TransactionalSession, courseId: UUID): CourseOffer =
        repository.lockCourseOffer(session, courseId)?.takeIf { it.isPubliclyOffered } ?: throw courseNotFound()

    private fun ownOrder(session: TransactionalSession, principal: AuthenticatedPrincipal, orderId: UUID): SimulatedOrder =
        repository.lockOrder(session, orderId)?.takeIf { it.buyerId == principal.userId } ?: throw orderNotFound()

    private fun orderNotFound() = ResourceNotFoundException("order_not_found", "Order not found")

    private fun enrollmentNotFound() = ResourceNotFoundException("enrollment_not_found", "Enrollment not found")

    private fun courseNotFound() = ResourceNotFoundException("course_not_found", "Course not found")

    private fun invitationNotFound() = ResourceNotFoundException("invitation_not_found", "Invitation not found")

    private fun invitationReason(reason: InvitationUnavailability) = when (reason) {
        InvitationUnavailability.REVOKED -> "invitation_revoked"
        InvitationUnavailability.EXPIRED -> "invitation_expired"
        InvitationUnavailability.EXHAUSTED -> "invitation_exhausted"
    }

    private fun validIdempotencyKey(raw: String?): String {
        val key = raw?.trim().orEmpty()
        if (!IDEMPOTENCY_KEY_REGEX.matches(key)) {
            throw DomainValidationException(listOf(ValidationViolation(
                "Idempotency-Key", "must be 1..128 characters using letters, digits, '.', '_', ':', or '-'",
            )))
        }
        return key
    }

    private fun validInvitationCode(raw: String?): String {
        if (raw == null || !INVITATION_CODE_REGEX.matches(raw)) {
            throw DomainValidationException(listOf(ValidationViolation("code", "invalid_format")))
        }
        return raw
    }

    private fun validateInvitationCommand(command: IssueInvitationCommand) {
        val violations = buildList {
            if (command.maxUses !in 1..MAX_INVITATION_USES) add(ValidationViolation("maxUses", "must be between 1 and $MAX_INVITATION_USES"))
            if (command.validFor < MIN_INVITATION_VALIDITY || command.validFor > MAX_INVITATION_VALIDITY) {
                add(ValidationViolation("validForHours", "must be between 1 hour and 365 days"))
            }
            if (command.recipientUserId != null && command.maxUses != 1) {
                add(ValidationViolation("maxUses", "must be 1 for an invitation addressed to one user"))
            }
        }
        if (violations.isNotEmpty()) throw DomainValidationException(violations)
    }

    companion object {
        const val MAX_INVITATION_USES = 10_000
        val MIN_INVITATION_VALIDITY: Duration = Duration.ofHours(1)
        val MAX_INVITATION_VALIDITY: Duration = Duration.ofDays(365)
        val IDEMPOTENCY_KEY_REGEX = Regex("^[A-Za-z0-9._:-]{1,128}$")
        private val INVITATION_CODE_REGEX = Regex("^[A-Za-z0-9_-]{20,128}$")

        fun invitationCodeDigest(code: String): String = sha256Hex("course-invitation\n$code")

        private fun sha256Hex(value: String): String =
            MessageDigest.getInstance("SHA-256").digest(value.toByteArray(StandardCharsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
    }
}
