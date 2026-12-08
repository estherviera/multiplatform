package com.nexora.backend.adapter.http.ktor

import com.fasterxml.jackson.databind.JsonNode
import com.nexora.backend.application.courses.CreateDraftCourse
import com.nexora.backend.application.courses.EditDraftCourse
import com.nexora.backend.domain.courses.Course
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import java.util.Locale
import java.util.UUID

private data class DraftCourseTitleRequest(val title: JsonNode? = null)

private data class DraftCourseResponse(
    val id: UUID,
    val companyId: UUID,
    val title: String,
    val status: String,
)

internal fun Route.registerCourseRoutes(
    createDraftCourse: CreateDraftCourse?,
    editDraftCourse: EditDraftCourse?,
) {
    authenticate(NEXORA_JWT_AUTH) {
        post("/api/v1/companies/{companyId}/courses") {
            val principal = call.requireVerifiedPrincipal()
            val service = createDraftCourse ?: throw persistenceUnavailable()
            val companyId = call.parseCanonicalUuidParam("companyId")
            val draft = service.execute(principal, companyId, call.receiveDraftTitle())
            call.respondWithDraft(HttpStatusCode.Created, draft)
        }

        patch("/api/v1/companies/{companyId}/courses/{courseId}") {
            val principal = call.requireVerifiedPrincipal()
            val service = editDraftCourse ?: throw persistenceUnavailable()
            val companyId = call.parseCanonicalUuidParam("companyId")
            val courseId = call.parseCanonicalUuidParam(
                "courseId", errorCode = "invalid_course_id", errorMessage = "Invalid course identifier",
            )
            val draft = service.execute(principal, companyId, courseId, call.receiveDraftTitle())
            call.respondWithDraft(HttpStatusCode.OK, draft)
        }
    }
}

internal suspend fun ApplicationCall.receiveDraftTitle(): String =
    receiveBoundedJson(DraftCourseTitleRequest::class.java).title
        ?.takeIf { it.isTextual }?.textValue()
        ?: throw BadRequestApiException("invalid_course_title", "Course title must be a string")

private suspend fun ApplicationCall.respondWithDraft(status: HttpStatusCode, draft: Course) {
    response.header(HttpHeaders.CacheControl, "no-store")
    respond(status, DraftCourseResponse(draft.id, draft.companyId, draft.title, draft.status.name.lowercase(Locale.ROOT)))
}
