package com.nexora.backend.adapter.http.ktor

import com.nexora.backend.application.auth.GlobalAdminAuthorizer
import com.nexora.backend.application.courses.CourseAdminFilter
import com.nexora.backend.application.courses.PlatformCourseAdministration
import com.nexora.backend.application.courses.PlatformCourseChange
import com.nexora.backend.application.courses.StaffCourseAdministration
import com.nexora.backend.application.learning.buildModules
import com.nexora.backend.application.platform.PlatformRateLimiter
import com.nexora.backend.domain.auth.GlobalAdminAuthorizationResult
import com.nexora.backend.domain.auth.GlobalAdminPrincipal
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.plugins.callid.callId
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import java.time.Duration
import java.util.UUID

internal fun Route.registerCourseAdministrationRoutes(
    staff: StaffCourseAdministration?,
    platform: PlatformCourseAdministration?,
    authorizer: GlobalAdminAuthorizer,
    globalAdminId: UUID?,
    clientIpResolver: ClientIpResolver,
) {
    authenticate(NEXORA_JWT_AUTH) {
        get("/api/v1/me/course-administration") {
            call.response.header(HttpHeaders.CacheControl, "no-store")
            val actor = call.requireVerifiedPrincipal()
            val service = staff ?: throw persistenceUnavailable()
            val page = service.list(actor, call.courseAdminFilter(), call.parsePageRequest())
            call.respond(mapOf(
                "items" to page.items,
                "limit" to page.limit,
                "offset" to page.offset,
                "hasMore" to page.hasMore,
                "staffAccess" to (page.items.isNotEmpty() || service.hasStaffAccess(actor)),
                "platformAvailable" to (platform != null && actor.userId == globalAdminId),
            ))
        }
        get("/api/v1/companies/{companyId}/course-trainers") {
            call.response.header(HttpHeaders.CacheControl, "no-store")
            val service = staff ?: throw persistenceUnavailable()
            val page = service.listTrainers(call.requireVerifiedPrincipal(), call.parseCanonicalUuidParam("companyId"), call.parsePageRequest())
            call.respond(PagedResponse(page.items, page.limit, page.offset, page.hasMore))
        }
    }

    val limiter = PlatformRateLimiter(maxRequestsPerCaller = 60, maxGlobalRequests = 240, window = Duration.ofMinutes(1))
    get("/api/v1/platform/courses") {
        val actor = call.authorizeCoursePlatform(authorizer, clientIpResolver, limiter, "list") ?: return@get
        val service = platform ?: throw persistenceUnavailable()
        val page = service.listGlobal(actor, call.courseAdminFilter(), call.parsePageRequest())
        call.respond(PagedResponse(page.items, page.limit, page.offset, page.hasMore))
    }
    route("/api/v1/platform/companies/{companyId}/courses/{courseId}") {
        get("/revisions/editor") {
            val actor = call.authorizeCoursePlatform(authorizer, clientIpResolver, limiter, "read_revision") ?: return@get
            val service = platform ?: throw persistenceUnavailable()
            val revision = service.readRevision(
                actor, call.parseCanonicalUuidParam("companyId"), call.parseCanonicalUuidParam("courseId"),
                call.requestedRevisionNumber(),
            )
            call.respond(revisionBody(revision, includeAnswers = true))
        }
        patch {
            val actor = call.authorizeCoursePlatform(authorizer, clientIpResolver, limiter, "rename") ?: return@patch
            val title = call.receiveDraftTitle().trim()
            if (title.length !in 1..160) throw BadRequestApiException("invalid_course_title", "Course title must have 1–160 characters")
            call.changePlatformCourse(platform, actor, PlatformCourseChange.Rename(title))
        }
        put("/classification") {
            val actor = call.authorizeCoursePlatform(authorizer, clientIpResolver, limiter, "classify") ?: return@put
            call.changePlatformCourse(platform, actor, PlatformCourseChange.Classify(call.receiveCourseClassification()))
        }
        post("/revisions") {
            val actor = call.authorizeCoursePlatform(authorizer, clientIpResolver, limiter, "revise") ?: return@post
            val modules = buildModules(call.receiveSyllabusDraft())
            call.changePlatformCourse(platform, actor, PlatformCourseChange.Revise(modules))
        }
        post("/publish") {
            val actor = call.authorizeCoursePlatform(authorizer, clientIpResolver, limiter, "publish") ?: return@post
            call.changePlatformCourse(platform, actor, PlatformCourseChange.Publish(call.receiveCoursePublication()))
        }
        post("/archive") {
            val actor = call.authorizeCoursePlatform(authorizer, clientIpResolver, limiter, "archive") ?: return@post
            call.changePlatformCourse(platform, actor, PlatformCourseChange.Archive)
        }
    }
}

private suspend fun ApplicationCall.changePlatformCourse(
    platform: PlatformCourseAdministration?, actor: GlobalAdminPrincipal, change: PlatformCourseChange,
) {
    val service = platform ?: throw persistenceUnavailable()
    val company = parseCanonicalUuidParam("companyId")
    val course = parseCanonicalUuidParam("courseId", "invalid_course_id", "Invalid course identifier")
    service.changeGlobal(actor, company, course, change, callId)
    respond(HttpStatusCode.NoContent)
}

private suspend fun ApplicationCall.authorizeCoursePlatform(
    authorizer: GlobalAdminAuthorizer, clientIpResolver: ClientIpResolver, limiter: PlatformRateLimiter, operation: String,
): GlobalAdminPrincipal? {
    response.header(HttpHeaders.CacheControl, "no-store")
    val caller = clientIpResolver.resolve(
        peerAddress = request.local.remoteAddress,
        xForwardedForHeaders = request.headers.getAll(HttpHeaders.XForwardedFor).orEmpty(),
        forwardedHeaders = request.headers.getAll(HttpHeaders.Forwarded).orEmpty(),
    )
    val rate = limiter.tryAcquire(caller)
    if (!rate.allowed) {
        response.header(HttpHeaders.RetryAfter, rate.retryAfterSeconds.toString())
        respond(HttpStatusCode.TooManyRequests, ApiErrorResponse(ErrorDetail("rate_limit_exceeded", "Try again later", callId)))
        return null
    }
    val headers = request.headers.getAll(HttpHeaders.Authorization).orEmpty()
    return when (val result = authorizer.authorize(extractPlatformBearerToken(headers.singleOrNull()), callId, "platform.course.$operation")) {
        is GlobalAdminAuthorizationResult.Authorized -> result.principal
        is GlobalAdminAuthorizationResult.Denied -> {
            respondGlobalAdminDenial(this, result.reason, "present".takeIf { headers.isNotEmpty() })
            null
        }
        is GlobalAdminAuthorizationResult.Unavailable ->
            throw ServiceUnavailableApiException("auth_verifier_unavailable", "Authentication verification temporarily unavailable")
    }
}

private fun ApplicationCall.courseAdminFilter(): CourseAdminFilter {
    val query = request.queryParameters
    val companyId = query["companyId"]?.let { raw ->
        runCatching { UUID.fromString(raw) }.getOrNull()?.takeIf { it.toString().equals(raw, ignoreCase = true) }
            ?: throw BadRequestApiException("invalid_company_id", "Invalid company identifier")
    }
    val search = query["q"]?.trim()?.takeIf { it.isNotEmpty() }
    if (search != null && search.length > 100) throw BadRequestApiException("invalid_search", "Search is limited to 100 characters")
    return CourseAdminFilter(companyId, search)
}
