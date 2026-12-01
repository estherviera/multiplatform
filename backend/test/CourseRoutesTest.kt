package com.nexora.backend

import com.fasterxml.jackson.databind.ObjectMapper
import com.nexora.backend.adapter.http.ktor.nexoraSaasModule
import com.nexora.backend.application.auth.AccessTokenVerifier
import com.nexora.backend.application.auth.TokenRejectionReason
import com.nexora.backend.application.auth.TokenVerificationResult
import com.nexora.backend.application.courses.CreateDraftCourse
import com.nexora.backend.application.courses.DraftCourseRepository
import com.nexora.backend.bootstrap.AppConfig
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.courses.Course
import com.nexora.backend.domain.multitenant.CompanyRole
import com.nexora.backend.domain.multitenant.CompanyStatus
import com.nexora.backend.domain.multitenant.MembershipStatus
import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.post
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
import kotlin.test.assertTrue

class CourseRoutesTest {
    private val companyId = UUID.randomUUID()
    private val actor = AuthenticatedPrincipal(
        userId = UUID.randomUUID(),
        issuer = "https://auth.example.test",
        audience = "authenticated",
        expiresAt = Instant.parse("2030-01-01T00:00:00Z"),
    )
    private val verifier = AccessTokenVerifier { token ->
        if (token == "trainer-token") TokenVerificationResult.Valid(actor)
        else TokenVerificationResult.Invalid(TokenRejectionReason.INVALID_SIGNATURE)
    }
    private val config = AppConfig.fromEnv(emptyMap())
    private val mapper = ObjectMapper()
    private val saved = mutableListOf<Course>()

    private val useCase = CreateDraftCourse(object : DraftCourseRepository {
        override suspend fun saveIfAuthorized(
            draft: Course,
            principal: AuthenticatedPrincipal,
            authorize: (CompanyStatus, CompanyRole, MembershipStatus) -> Boolean,
        ): Boolean {
            assertEquals(actor, principal)
            if (draft.companyId != companyId ||
                !authorize(CompanyStatus.ACTIVE, CompanyRole.TRAINER, MembershipStatus.ACTIVE)
            ) return false
            saved.add(draft)
            return true
        }
    })

    @Test
    fun `authorized trainer receives 201 with the new draft`() = testApplication {
        application { nexoraSaasModule(config, accessTokenVerifier = verifier, createDraftCourse = useCase) }

        val response = client.createDraft(companyId.toString(), """{"title":"  Kotlin básico  "}""")

        assertEquals(HttpStatusCode.Created, response.status)
        assertEquals("no-store", response.headers[HttpHeaders.CacheControl])
        val draft = saved.single()
        val body = mapper.readTree(response.bodyAsText())
        assertEquals(draft.id.toString(), body["id"].asText())
        assertEquals(companyId.toString(), body["companyId"].asText())
        assertEquals("Kotlin básico", body["title"].asText())
        assertEquals("draft", body["status"].asText())
    }

    @Test
    fun `invalid company identifiers and request payloads receive 400`() = testApplication {
        application { nexoraSaasModule(config, accessTokenVerifier = verifier, createDraftCourse = useCase) }

        assertEquals(HttpStatusCode.BadRequest, client.createDraft("invalid").status)
        for (body in listOf("""{"title":" "}""", """{"title":42}""", "{}", """{"title":"Kotlin","actor":"spoofed"}""")) {
            assertEquals(HttpStatusCode.BadRequest, client.createDraft(companyId.toString(), body).status)
        }
        assertTrue(saved.isEmpty())
    }

    @Test
    fun `missing credentials receive 401 and foreign companies receive 403`() = testApplication {
        application { nexoraSaasModule(config, accessTokenVerifier = verifier, createDraftCourse = useCase) }

        assertEquals(HttpStatusCode.Unauthorized, client.createDraft(companyId.toString(), token = null).status)
        val denied = client.createDraft(UUID.randomUUID().toString())
        assertEquals(HttpStatusCode.Forbidden, denied.status)
        assertEquals("course_creation_forbidden", mapper.readTree(denied.bodyAsText())["error"]["code"].asText())
        assertTrue(saved.isEmpty())
    }

    @Test
    fun `configured authentication with unavailable persistence receives 503`() = testApplication {
        application { nexoraSaasModule(config, accessTokenVerifier = verifier) }

        assertEquals(HttpStatusCode.ServiceUnavailable, client.createDraft(companyId.toString()).status)
    }

    private suspend fun HttpClient.createDraft(
        company: String,
        body: String = """{"title":"Kotlin"}""",
        token: String? = "trainer-token",
    ) = post("/api/v1/companies/$company/courses") {
        if (token != null) bearerAuth(token)
        contentType(ContentType.Application.Json)
        setBody(body)
    }
}
