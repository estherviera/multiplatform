package com.nexora.backend.adapter.http.ktor

import com.fasterxml.jackson.databind.JsonNode
import com.nexora.backend.application.courses.CreateDraftCourse
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import java.util.Locale
import java.util.UUID

private data class CreateDraftCourseRequest(val title: JsonNode? = null)

private data class DraftCourseResponse(
    val id: UUID,
    val companyId: UUID,
    val title: String,
    val status: String,
)

internal fun Route.registerCourseRoutes(createDraftCourse: CreateDraftCourse?) {
    authenticate(NEXORA_JWT_AUTH) {
        post("/api/v1/companies/{companyId}/courses") {
            val principal = call.requireVerifiedPrincipal()
            val service = createDraftCourse ?: throw persistenceUnavailable()
            val companyId = call.parseCanonicalUuidParam("companyId")
            val body = call.receiveBoundedJson(CreateDraftCourseRequest::class.java)
            val title = body.title?.takeIf { it.isTextual }?.textValue()
                ?: throw BadRequestApiException("invalid_course_title", "Course title must be a string")
            val draft = service.execute(principal, companyId, title)

            call.response.header(HttpHeaders.CacheControl, "no-store")
            call.respond(
                HttpStatusCode.Created,
                DraftCourseResponse(draft.id, draft.companyId, draft.title, draft.status.name.lowercase(Locale.ROOT)),
            )
        }
    }
}
