package com.nexora.backend.domain.enrollment

import com.nexora.backend.domain.courses.CourseStatus
import com.nexora.backend.domain.courses.CourseVisibility
import java.time.Instant
import java.util.Currency
import java.util.UUID

/** How an enrollment was granted. Each source has its own server-side proof (none, order, invitation). */
enum class EnrollmentSource {
    FREE,
    PURCHASE,
    INVITATION,
}

/** Access right of a student to a course. At most one active enrollment exists per course and user. */
data class Enrollment(
    val id: UUID,
    val courseId: UUID,
    val userId: UUID,
    val source: EnrollmentSource,
    val orderId: UUID? = null,
    val invitationId: UUID? = null,
    val createdAt: Instant,
) {
    init {
        require((source == EnrollmentSource.PURCHASE) == (orderId != null)) {
            "Only purchase enrollments reference an order"
        }
        require(source != EnrollmentSource.INVITATION || invitationId != null) {
            "Invitation enrollments must reference their invitation"
        }
    }
}

enum class OrderStatus {
    PENDING,
    COMPLETED,
    FAILED,
    CANCELLED,
    ;

    val isTerminal: Boolean get() = this != PENDING
}

/**
 * Simulated purchase. Price and currency are a server-side snapshot of the catalog at creation time
 * and never change afterwards. A PENDING order grants nothing.
 */
data class SimulatedOrder(
    val id: UUID,
    val buyerId: UUID,
    val courseId: UUID,
    val invitationId: UUID?,
    val priceMinor: Long,
    val currency: Currency,
    val status: OrderStatus,
    val createdAt: Instant,
    val resolvedAt: Instant? = null,
    val failureReason: String? = null,
) {
    init {
        require(priceMinor > 0) { "Simulated orders are only created for priced courses" }
        require(status.isTerminal == (resolvedAt != null)) { "Only terminal orders carry a resolution time" }
        require(failureReason == null || status != OrderStatus.COMPLETED) { "Completed orders have no failure reason" }
    }
}

enum class InvitationMode {
    /** Gift or promotion: redeeming grants an enrollment without an order. */
    COMPLIMENTARY,

    /** Redeeming opens a simulated purchase at the course price; only its completion grants access. */
    SIMULATED_PURCHASE,
}

enum class InvitationUnavailability {
    REVOKED,
    EXPIRED,
    EXHAUSTED,
}

/** Invitation to one course. Only a digest of its code is stored; the code itself is shown once. */
data class CourseInvitation(
    val id: UUID,
    val courseId: UUID,
    val companyId: UUID,
    val mode: InvitationMode,
    val recipientUserId: UUID?,
    val maxUses: Int,
    val uses: Int,
    val expiresAt: Instant,
    val revokedAt: Instant?,
    val createdBy: UUID,
    val createdAt: Instant,
) {
    init {
        require(maxUses >= 1) { "An invitation allows at least one use" }
        require(uses in 0..maxUses) { "Invitation uses must stay within the limit" }
    }

    fun unavailability(now: Instant): InvitationUnavailability? = when {
        revokedAt != null -> InvitationUnavailability.REVOKED
        !expiresAt.isAfter(now) -> InvitationUnavailability.EXPIRED
        uses >= maxUses -> InvitationUnavailability.EXHAUSTED
        else -> null
    }

    fun isAddressedTo(userId: UUID): Boolean = recipientUserId == null || recipientUserId == userId
}

/** Server-side view of a course as something that can be offered to students. */
data class CourseOffer(
    val courseId: UUID,
    val companyId: UUID,
    val status: CourseStatus,
    val visibility: CourseVisibility,
    val priceMinor: Long,
    val currency: Currency,
    val companyActive: Boolean,
) {
    val isOpenForEnrollment: Boolean get() = status == CourseStatus.PUBLISHED && companyActive
    val isPubliclyOffered: Boolean get() = isOpenForEnrollment && visibility == CourseVisibility.PUBLIC
}
