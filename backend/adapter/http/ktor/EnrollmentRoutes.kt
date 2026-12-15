package com.nexora.backend.adapter.http.ktor

import com.fasterxml.jackson.databind.JsonNode
import com.nexora.backend.application.enrollment.EnrollmentService
import com.nexora.backend.application.enrollment.InvitationRedemptionResult
import com.nexora.backend.application.enrollment.IssueInvitationCommand
import com.nexora.backend.domain.enrollment.CourseInvitation
import com.nexora.backend.domain.enrollment.Enrollment
import com.nexora.backend.domain.enrollment.InvitationMode
import com.nexora.backend.domain.enrollment.SimulatedOrder
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import java.time.Duration
import java.util.Locale
import java.util.UUID

private data class RedeemInvitationRequest(val code: JsonNode? = null)
private data class IssueInvitationRequest(
    val mode: JsonNode? = null,
    val maxUses: JsonNode? = null,
    val validForHours: JsonNode? = null,
    val recipientUserId: JsonNode? = null,
)

/**
 * Phase 4 routes. Buyer, price and status always come from the server; request bodies carry only the
 * fields listed here. Invitation codes travel in the body, never in the URL, so they stay out of logs.
 */
internal fun Route.registerEnrollmentRoutes(service: EnrollmentService?) {
    authenticate(NEXORA_JWT_AUTH) {
        get("/api/v1/me/enrollments") {
            val enrollments = service.required()
            val page = enrollments.listMyEnrollments(call.requireVerifiedPrincipal(), call.parsePageRequest())
            call.noStore()
            val items = page.items.map { item ->
                val body = enrollmentBody(item.enrollment)
                item.courseTitle?.let { body + ("courseTitle" to it) } ?: body
            }
            call.respond(PagedResponse(items, page.limit, page.offset, page.hasMore))
        }

        post("/api/v1/courses/{courseId}/enrollments") {
            val enrollments = service.required()
            val result = enrollments.enrollInFreeCourse(call.requireVerifiedPrincipal(), call.courseId())
            call.noStore()
            call.respond(if (result.created) HttpStatusCode.Created else HttpStatusCode.OK, enrollmentBody(result.enrollment))
        }

        // Withdraws the caller's own enrollment. Paid enrollments answer 409 paid_enrollment.
        delete("/api/v1/courses/{courseId}/enrollments") {
            val enrollments = service.required()
            enrollments.withdrawEnrollment(call.requireVerifiedPrincipal(), call.courseId())
            call.noStore()
            call.respond(HttpStatusCode.NoContent)
        }

        post("/api/v1/courses/{courseId}/orders") {
            val enrollments = service.required()
            val result = enrollments.startPurchase(
                call.requireVerifiedPrincipal(), call.courseId(), call.request.headers["Idempotency-Key"],
            )
            call.noStore()
            if (result.replayed) call.response.header("X-Idempotency-Replayed", "true")
            call.respond(if (result.replayed) HttpStatusCode.OK else HttpStatusCode.Created, orderBody(result.order))
        }

        post("/api/v1/orders/{orderId}/confirm") {
            val enrollments = service.required()
            val result = enrollments.confirmOrder(call.requireVerifiedPrincipal(), call.orderId())
            call.noStore()
            call.respond(HttpStatusCode.OK, mapOf(
                "order" to orderBody(result.order),
                "enrollment" to result.enrollment?.let(::enrollmentBody),
            ))
        }

        post("/api/v1/orders/{orderId}/cancel") {
            val enrollments = service.required()
            val order = enrollments.cancelOrder(call.requireVerifiedPrincipal(), call.orderId())
            call.noStore()
            call.respond(HttpStatusCode.OK, orderBody(order))
        }

        post("/api/v1/course-invitations/redeem") {
            val enrollments = service.required()
            val body = call.receiveBoundedJson(RedeemInvitationRequest::class.java)
            val code = body.code?.takeIf { it.isTextual }?.textValue() ?: throw invalidField("code")
            val result = enrollments.redeemInvitation(call.requireVerifiedPrincipal(), code)
            call.noStore()
            when (result) {
                is InvitationRedemptionResult.Enrolled -> call.respond(
                    if (result.created) HttpStatusCode.Created else HttpStatusCode.OK,
                    mapOf("result" to "enrolled", "enrollment" to enrollmentBody(result.enrollment)),
                )
                is InvitationRedemptionResult.PaymentRequired -> call.respond(
                    HttpStatusCode.OK,
                    mapOf("result" to "payment_required", "order" to orderBody(result.order)),
                )
            }
        }

        post("/api/v1/courses/{courseId}/invitations") {
            val enrollments = service.required()
            val courseId = call.courseId()
            val command = call.receiveBoundedJson(IssueInvitationRequest::class.java).toCommand()
            val issued = enrollments.issueInvitation(call.requireVerifiedPrincipal(), courseId, command)
            call.noStore()
            call.respond(HttpStatusCode.Created, invitationBody(issued.invitation) + ("code" to issued.code))
        }

        post("/api/v1/course-invitations/{invitationId}/revoke") {
            val enrollments = service.required()
            val invitationId = call.parseCanonicalUuidParam("invitationId", "invalid_invitation_id", "Invalid invitation identifier")
            val invitation = enrollments.revokeInvitation(call.requireVerifiedPrincipal(), invitationId)
            call.noStore()
            call.respond(HttpStatusCode.OK, invitationBody(invitation))
        }
    }
}

private fun EnrollmentService?.required(): EnrollmentService = this ?: throw persistenceUnavailable()

private fun ApplicationCall.noStore() = response.header(HttpHeaders.CacheControl, "no-store")

private fun ApplicationCall.courseId(): UUID =
    parseCanonicalUuidParam("courseId", "invalid_course_id", "Invalid course identifier")

private fun ApplicationCall.orderId(): UUID =
    parseCanonicalUuidParam("orderId", "invalid_order_id", "Invalid order identifier")

private fun IssueInvitationRequest.toCommand(): IssueInvitationCommand {
    val mode = mode?.takeIf { it.isTextual }?.textValue()
        ?.let { raw -> InvitationMode.entries.firstOrNull { it.name.lowercase(Locale.ROOT) == raw } }
        ?: throw invalidField("mode")
    val uses = maxUses?.let { node ->
        if (!node.isIntegralNumber || !node.canConvertToInt()) throw invalidField("max_uses")
        node.intValue()
    } ?: 1
    val hours = validForHours?.let { node ->
        if (!node.isIntegralNumber || !node.canConvertToInt()) throw invalidField("valid_for_hours")
        node.intValue()
    }
    val recipient = recipientUserId?.takeUnless { it.isNull }?.let { node ->
        val raw = node.takeIf { it.isTextual }?.textValue()
        runCatching { UUID.fromString(raw) }.getOrNull()?.takeIf { it.toString().equals(raw, ignoreCase = true) }
            ?: throw invalidField("recipient_user_id")
    }
    return IssueInvitationCommand(
        mode = mode,
        maxUses = uses,
        validFor = hours?.let { Duration.ofHours(it.toLong()) } ?: IssueInvitationCommand.DEFAULT_INVITATION_VALIDITY,
        recipientUserId = recipient,
    )
}

private fun invalidField(field: String) = BadRequestApiException("invalid_$field", "Invalid $field")

private fun enrollmentBody(enrollment: Enrollment): Map<String, Any?> = mapOf(
    "id" to enrollment.id,
    "courseId" to enrollment.courseId,
    "source" to enrollment.source.name.lowercase(Locale.ROOT),
    "orderId" to enrollment.orderId,
    "invitationId" to enrollment.invitationId,
    "createdAt" to enrollment.createdAt,
)

private fun orderBody(order: SimulatedOrder): Map<String, Any?> = mapOf(
    "id" to order.id,
    "courseId" to order.courseId,
    "invitationId" to order.invitationId,
    "priceMinor" to order.priceMinor,
    "currency" to order.currency.currencyCode,
    "status" to order.status.name.lowercase(Locale.ROOT),
    "failureReason" to order.failureReason,
    "createdAt" to order.createdAt,
    "resolvedAt" to order.resolvedAt,
)

private fun invitationBody(invitation: CourseInvitation): Map<String, Any?> = mapOf(
    "id" to invitation.id,
    "courseId" to invitation.courseId,
    "companyId" to invitation.companyId,
    "mode" to invitation.mode.name.lowercase(Locale.ROOT),
    "recipientUserId" to invitation.recipientUserId,
    "maxUses" to invitation.maxUses,
    "uses" to invitation.uses,
    "expiresAt" to invitation.expiresAt,
    "revokedAt" to invitation.revokedAt,
)
