package com.nexora.backend.adapter.http.ktor

import com.nexora.backend.application.certificates.CertificateService
import com.nexora.backend.domain.certificates.CourseCertificate
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.plugins.callid.callId
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import java.time.Instant
import java.util.UUID

data class CourseCertificateResponse(
    val id: UUID,
    val certificateNumber: String,
    val enrollmentId: UUID,
    val courseId: UUID,
    val companyId: UUID,
    val userId: UUID,
    val revisionId: UUID,
    val revisionNumber: Int,
    val courseTitle: String,
    val companyName: String,
    val learnerName: String,
    val completedLessons: Int,
    val totalLessons: Int,
    val averageExerciseScorePercent: Int? = null,
    val issuedAt: Instant,
)

internal fun Route.registerCertificateRoutes(
    certificateService: CertificateService?,
) {
    authenticate(NEXORA_JWT_AUTH) {
        post("/api/v1/enrollments/{enrollmentId}/certificate") {
            val principal = call.requireVerifiedPrincipal()
            val enrollmentId = call.parseCanonicalUuidParam(
                "enrollmentId",
                "invalid_enrollment_id",
                "Invalid enrollment identifier",
            )
            val service = certificateService ?: throw persistenceUnavailable()
            val result = service.issueCertificate(principal, enrollmentId, call.callId)
            call.response.header(HttpHeaders.CacheControl, "no-store")
            val status = if (result.created) HttpStatusCode.Created else HttpStatusCode.OK
            call.respond(status, result.certificate.toResponse())
        }

        get("/api/v1/me/certificates") {
            val principal = call.requireVerifiedPrincipal()
            val page = call.parsePageRequest()
            val service = certificateService ?: throw persistenceUnavailable()
            val result = service.listMyCertificates(principal, page)
            call.response.header(HttpHeaders.CacheControl, "no-store")
            call.respond(
                HttpStatusCode.OK,
                PagedResponse(
                    items = result.items.map { it.toResponse() },
                    limit = result.limit,
                    offset = result.offset,
                    hasMore = result.hasMore,
                ),
            )
        }

        get("/api/v1/me/certificates/{certificateId}") {
            val principal = call.requireVerifiedPrincipal()
            val certificateId = call.parseCanonicalUuidParam(
                "certificateId",
                "invalid_certificate_id",
                "Invalid certificate identifier",
            )
            val service = certificateService ?: throw persistenceUnavailable()
            val certificate = service.getMyCertificate(principal, certificateId)
            call.response.header(HttpHeaders.CacheControl, "no-store")
            call.respond(HttpStatusCode.OK, certificate.toResponse())
        }

        get("/api/v1/companies/{companyId}/certificates") {
            val principal = call.requireVerifiedPrincipal()
            val companyId = call.parseCanonicalUuidParam("companyId")
            val rawCourseId = call.request.queryParameters["courseId"]
            val courseId = if (rawCourseId == null) {
                null
            } else {
                val trimmed = rawCourseId.trim()
                val parsed = if (trimmed.isEmpty()) {
                    null
                } else {
                    runCatching { UUID.fromString(trimmed) }.getOrNull()
                        ?.takeIf { it.toString().equals(trimmed, ignoreCase = true) }
                }
                parsed ?: throw BadRequestApiException(
                    code = "invalid_course_id",
                    message = "Invalid course identifier",
                )
            }
            val page = call.parsePageRequest()
            val service = certificateService ?: throw persistenceUnavailable()
            val result = service.listCompanyCertificates(principal, companyId, courseId, page)
            call.response.header(HttpHeaders.CacheControl, "no-store")
            call.respond(
                HttpStatusCode.OK,
                PagedResponse(
                    items = result.items.map { it.toResponse() },
                    limit = result.limit,
                    offset = result.offset,
                    hasMore = result.hasMore,
                ),
            )
        }
    }
}

private fun CourseCertificate.toResponse() = CourseCertificateResponse(
    id = id,
    certificateNumber = certificateNumber,
    enrollmentId = enrollmentId,
    courseId = courseId,
    companyId = companyId,
    userId = userId,
    revisionId = revisionId,
    revisionNumber = revisionNumber,
    courseTitle = courseTitle,
    companyName = companyName,
    learnerName = learnerName,
    completedLessons = completedLessons,
    totalLessons = totalLessons,
    averageExerciseScorePercent = averageExerciseScorePercent,
    issuedAt = issuedAt,
)
