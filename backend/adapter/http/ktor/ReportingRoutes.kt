package com.nexora.backend.adapter.http.ktor

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.nexora.backend.application.multitenant.DomainValidationException
import com.nexora.backend.application.multitenant.ValidationViolation
import com.nexora.backend.application.reporting.CompanyReportingService
import com.nexora.backend.domain.reporting.AuditEventEntry
import com.nexora.backend.domain.reporting.AuditEventFilter
import com.nexora.backend.domain.reporting.CompanyOverviewReport
import com.nexora.backend.domain.reporting.CourseReportSummary
import com.nexora.backend.domain.reporting.LearnerProgressReportEntry
import com.nexora.backend.domain.reporting.ReportDateRange
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.plugins.callid.callId
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.UUID

private val reportingMetadataMapper = ObjectMapper()

data class CourseReportSummaryResponse(
    val courseId: UUID,
    val title: String,
    val status: String,
    val visibility: String,
    val enrollmentCount: Long,
    val completedCount: Long,
    val averageProgressPercent: Int,
    val averageExerciseScorePercent: Int? = null,
)

data class CompanyOverviewReportResponse(
    val companyId: UUID,
    val from: Instant? = null,
    val to: Instant? = null,
    val totalCourses: Int,
    val draftCourses: Int,
    val publishedCourses: Int,
    val archivedCourses: Int,
    val totalEnrollments: Long,
    val activeLearners: Long,
    val completedEnrollments: Long,
    val averageProgressPercent: Int,
    val courses: List<CourseReportSummaryResponse>,
)

data class LearnerProgressReportItemResponse(
    val enrollmentId: UUID,
    val userId: UUID,
    val displayName: String,
    val enrollmentSource: String,
    val enrolledAt: Instant,
    val revisionNumber: Int? = null,
    val completedLessons: Int,
    val totalLessons: Int,
    val progressPercent: Int,
    val exerciseAttemptsCount: Int,
    val passedExercisesCount: Int,
    val bestAverageScorePercent: Int? = null,
)

data class AuditEventResponse(
    val id: UUID,
    val occurredAt: Instant,
    val actorUserId: UUID? = null,
    val companyId: UUID? = null,
    val action: String,
    val targetType: String,
    val targetId: String,
    val outcome: String,
    val correlationId: String? = null,
    val metadata: JsonNode,
)

internal fun Route.registerReportingRoutes(
    reportingService: CompanyReportingService?,
) {
    authenticate(NEXORA_JWT_AUTH) {
        get("/api/v1/companies/{companyId}/reports/overview") {
            val principal = call.requireVerifiedPrincipal()
            val companyId = call.parseCanonicalUuidParam("companyId")
            val range = call.parseReportDateRange()
            val service = reportingService ?: throw persistenceUnavailable()
            val overview = service.getCompanyOverview(principal, companyId, range, call.callId)
            call.response.header(HttpHeaders.CacheControl, "no-store")
            call.respond(HttpStatusCode.OK, overview.toResponse())
        }

        get("/api/v1/companies/{companyId}/courses/{courseId}/reports/progress") {
            val principal = call.requireVerifiedPrincipal()
            val companyId = call.parseCanonicalUuidParam("companyId")
            val courseId = call.parseCanonicalUuidParam("courseId", "invalid_course_id", "Invalid course identifier")
            val range = call.parseReportDateRange()
            val page = call.parsePageRequest()
            val service = reportingService ?: throw persistenceUnavailable()
            val result = service.getCourseProgressReport(principal, companyId, courseId, range, page, call.callId)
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

        get("/api/v1/companies/{companyId}/audit-events") {
            val principal = call.requireVerifiedPrincipal()
            val companyId = call.parseCanonicalUuidParam("companyId")
            val range = call.parseReportDateRange()
            val page = call.parsePageRequest()
            val filter = AuditEventFilter(
                action = call.request.queryParameters["action"],
                outcome = call.request.queryParameters["outcome"],
                from = range.from,
                to = range.to,
            )
            val service = reportingService ?: throw persistenceUnavailable()
            val result = service.listCompanyAuditEvents(principal, companyId, filter, page)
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

private fun ApplicationCall.parseReportDateRange(): ReportDateRange {
    val violations = mutableListOf<ValidationViolation>()
    val from = parseOptionalInstant(request.queryParameters["from"], "from", violations)
    val to = parseOptionalInstant(request.queryParameters["to"], "to", violations)
    if (from != null && to != null && from.isAfter(to)) {
        violations.add(ValidationViolation("from", "must not be after 'to'"))
    }
    if (violations.isNotEmpty()) {
        throw DomainValidationException(violations)
    }
    return ReportDateRange(from = from, to = to)
}

private fun parseOptionalInstant(
    raw: String?,
    field: String,
    violations: MutableList<ValidationViolation>,
): Instant? {
    if (raw == null) return null
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) {
        violations.add(ValidationViolation(field, "must be a valid ISO-8601 timestamp"))
        return null
    }
    return try {
        Instant.parse(trimmed)
    } catch (_: DateTimeParseException) {
        violations.add(ValidationViolation(field, "must be a valid ISO-8601 timestamp"))
        null
    }
}

private fun CourseReportSummary.toResponse() = CourseReportSummaryResponse(
    courseId = courseId,
    title = title,
    status = status,
    visibility = visibility,
    enrollmentCount = enrollmentCount,
    completedCount = completedCount,
    averageProgressPercent = averageProgressPercent,
    averageExerciseScorePercent = averageExerciseScorePercent,
)

private fun CompanyOverviewReport.toResponse() = CompanyOverviewReportResponse(
    companyId = companyId,
    from = from,
    to = to,
    totalCourses = totalCourses,
    draftCourses = draftCourses,
    publishedCourses = publishedCourses,
    archivedCourses = archivedCourses,
    totalEnrollments = totalEnrollments,
    activeLearners = activeLearners,
    completedEnrollments = completedEnrollments,
    averageProgressPercent = averageProgressPercent,
    courses = courses.map { it.toResponse() },
)

private fun LearnerProgressReportEntry.toResponse() = LearnerProgressReportItemResponse(
    enrollmentId = enrollmentId,
    userId = userId,
    displayName = displayName,
    enrollmentSource = enrollmentSource,
    enrolledAt = enrolledAt,
    revisionNumber = revisionNumber,
    completedLessons = completedLessons,
    totalLessons = totalLessons,
    progressPercent = progressPercent,
    exerciseAttemptsCount = exerciseAttemptsCount,
    passedExercisesCount = passedExercisesCount,
    bestAverageScorePercent = bestAverageScorePercent,
)

private fun AuditEventEntry.toResponse() = AuditEventResponse(
    id = id,
    occurredAt = occurredAt,
    actorUserId = actorUserId,
    companyId = companyId,
    action = action,
    targetType = targetType,
    targetId = targetId,
    outcome = outcome,
    correlationId = correlationId,
    metadata = runCatching { reportingMetadataMapper.readTree(metadataJson) }
        .getOrElse { reportingMetadataMapper.createObjectNode() },
)
