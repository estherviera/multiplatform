package com.nexora.backend

import com.fasterxml.jackson.databind.ObjectMapper
import com.nexora.backend.adapter.http.ktor.nexoraSaasModule
import com.nexora.backend.application.auth.AccessTokenVerifier
import com.nexora.backend.application.auth.TokenRejectionReason
import com.nexora.backend.application.auth.TokenVerificationResult
import com.nexora.backend.application.courses.DraftCourseEditAccess
import com.nexora.backend.application.courses.DraftCourseEditor
import com.nexora.backend.application.courses.EditDraftCourse
import com.nexora.backend.bootstrap.AppConfig
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.courses.Course
import com.nexora.backend.domain.multitenant.CompanyRole
import com.nexora.backend.domain.multitenant.CompanyStatus
import com.nexora.backend.domain.multitenant.MembershipStatus
import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.patch
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals

class EditCourseRoutesTest {
    private val draft = Course(UUID.randomUUID(), UUID.randomUUID(), "Original")
    private val assignedTrainer = principal()
    private val otherTrainer = principal()
    private val config = AppConfig.fromEnv(emptyMap())
    private val mapper = ObjectMapper()
    private var saved = draft
    private var editorCalls = 0

    private val verifier = AccessTokenVerifier { token ->
        when (token) {
            "assigned" -> TokenVerificationResult.Valid(assignedTrainer)
            "unassigned" -> TokenVerificationResult.Valid(otherTrainer)
            else -> TokenVerificationResult.Invalid(TokenRejectionReason.INVALID_SIGNATURE)
        }
    }

    private val editCourse = EditDraftCourse(object : DraftCourseEditor {
        override suspend fun editIfAuthorized(
            principal: AuthenticatedPrincipal,
            companyId: UUID,
            courseId: UUID,
            edit: (Course, DraftCourseEditAccess) -> Course?,
        ): Course? {
            editorCalls++
            if (companyId != saved.companyId || courseId != saved.id) return null
            val access = DraftCourseEditAccess(
                CompanyStatus.ACTIVE, CompanyRole.TRAINER, MembershipStatus.ACTIVE,
                assignedToCourse = principal == assignedTrainer,
            )
            val updated = edit(saved, access) ?: return null
            saved = updated
            return updated
        }
    })

    @Test
    fun `assigned trainer receives the updated draft`() = testApplication {
        application { nexoraSaasModule(config, accessTokenVerifier = verifier, editDraftCourse = editCourse) }

        val response = client.editTitle(body = """{"title":"  Kotlin avanzado  "}""")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("no-store", response.headers[HttpHeaders.CacheControl])
        val body = mapper.readTree(response.bodyAsText())
        assertEquals(draft.id.toString(), body["id"].asText())
        assertEquals(draft.companyId.toString(), body["companyId"].asText())
        assertEquals("draft", body["status"].asText())
        assertEquals("Kotlin avanzado", body["title"].asText())
        assertEquals(draft.copy(title = "Kotlin avanzado"), saved)
    }

    @Test
    fun `unassigned trainer from the same company receives 403 without changing the title`() = testApplication {
        application { nexoraSaasModule(config, accessTokenVerifier = verifier, editDraftCourse = editCourse) }

        val response = client.editTitle(token = "unassigned")

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertEquals("course_edit_forbidden", mapper.readTree(response.bodyAsText())["error"]["code"].asText())
        assertEquals(draft, saved)
    }

    @Test
    fun `invalid identifiers and request payloads receive 400 without reaching persistence`() = testApplication {
        application { nexoraSaasModule(config, accessTokenVerifier = verifier, editDraftCourse = editCourse) }

        assertEquals(HttpStatusCode.BadRequest, client.editTitle(companyId = "invalid").status)
        val invalidCourse = client.editTitle(courseId = "invalid")
        assertEquals(HttpStatusCode.BadRequest, invalidCourse.status)
        assertEquals("invalid_course_id", mapper.readTree(invalidCourse.bodyAsText())["error"]["code"].asText())
        for (body in listOf("""{"title":" "}""", """{"title":42}""", """{"title":"Kotlin","status":"published"}""")) {
            assertEquals(HttpStatusCode.BadRequest, client.editTitle(body = body).status)
        }
        assertEquals(0, editorCalls)
    }

    @Test
    fun `missing authentication receives 401 and foreign company receives 403`() = testApplication {
        application { nexoraSaasModule(config, accessTokenVerifier = verifier, editDraftCourse = editCourse) }

        assertEquals(HttpStatusCode.Unauthorized, client.editTitle(token = null).status)
        assertEquals(0, editorCalls)
        assertEquals(HttpStatusCode.Forbidden, client.editTitle(companyId = UUID.randomUUID().toString()).status)
        assertEquals(draft, saved)
    }

    @Test
    fun `missing persistence receives 503`() = testApplication {
        application { nexoraSaasModule(config, accessTokenVerifier = verifier) }

        assertEquals(HttpStatusCode.ServiceUnavailable, client.editTitle().status)
    }

    private suspend fun HttpClient.editTitle(
        companyId: String = draft.companyId.toString(),
        courseId: String = draft.id.toString(),
        body: String = """{"title":"Nuevo título"}""",
        token: String? = "assigned",
    ) = patch("/api/v1/companies/$companyId/courses/$courseId") {
        if (token != null) bearerAuth(token)
        contentType(ContentType.Application.Json)
        setBody(body)
    }

    private fun principal() = AuthenticatedPrincipal(
        userId = UUID.randomUUID(),
        issuer = "https://auth.example.test",
        audience = "authenticated",
        expiresAt = Instant.parse("2030-01-01T00:00:00Z"),
    )
}
