package com.nexora.backend

import com.fasterxml.jackson.databind.ObjectMapper
import com.nexora.backend.adapter.http.ktor.nexoraSaasModule
import com.nexora.backend.application.auth.AccessTokenVerifier
import com.nexora.backend.application.auth.TokenRejectionReason
import com.nexora.backend.application.auth.TokenVerificationResult
import com.nexora.backend.application.learning.LearningService
import com.nexora.backend.bootstrap.AppConfig
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.courses.CourseStatus
import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LearningRoutesTest {
    private val company = UUID.randomUUID()
    private val course = UUID.randomUUID()
    private val trainer = principal()
    private val student = principal()
    private val tokens = mapOf("trainer-token" to trainer, "student-token" to student)
    private val verifier = AccessTokenVerifier { token ->
        tokens[token]?.let { TokenVerificationResult.Valid(it) }
            ?: TokenVerificationResult.Invalid(TokenRejectionReason.INVALID_SIGNATURE)
    }
    private val config = AppConfig.fromEnv(emptyMap())
    private val mapper = ObjectMapper()
    private val store = InMemoryLearningStore().apply {
        courses[course] = InMemoryLearningStore.CourseState(company, CourseStatus.PUBLISHED)
        trainers += course to trainer.userId
        enrollments += InMemoryLearningStore.EnrollmentState(UUID.randomUUID(), course, student.userId)
    }
    private val service = LearningService(store.transactions, store)

    private val syllabus = """
        {"modules":[{"title":"Fundamentos","lessons":[
          {"activityKey":"intro","title":"Introducción","kind":"text","body":"Hola"},
          {"activityKey":"quiz","title":"Test","kind":"exercise","prerequisiteKey":"intro",
           "exercise":{"maxAttempts":2,"passingScorePercent":100,
             "questions":[{"prompt":"2+2","options":["3","4"],"correctOption":1}]}}
        ]}]}
    """.trimIndent()

    private fun ApplicationTestBuilder.app(withService: Boolean = true) =
        application { nexoraSaasModule(config, accessTokenVerifier = verifier, learningService = service.takeIf { withService }) }

    @Test
    fun `trainer publishes a revision and students see it without the correct answers`() = testApplication {
        app()
        val published = client.postJson("/api/v1/companies/$company/courses/$course/revisions", syllabus, "trainer-token")
        assertEquals(HttpStatusCode.Created, published.status)
        val revision = json(published)
        assertEquals(1, revision["number"].asInt())
        assertEquals(1, revision["modules"][0]["lessons"][1]["exercise"]["questions"][0]["correctOption"].asInt())

        val opened = client.get("/api/v1/courses/$course/learning") { bearerAuth("student-token") }
        assertEquals(HttpStatusCode.OK, opened.status)
        assertEquals("no-store", opened.headers[HttpHeaders.CacheControl])
        val view = json(opened)
        assertNull(view["revision"]["modules"][0]["lessons"][1]["exercise"]["questions"][0]["correctOption"])
        assertEquals(0, view["progress"]["percent"].asInt())
        assertTrue(view["canProgress"].asBoolean())
    }

    @Test
    fun `only the assigned trainer can select latest revision lessons for attachments`() = testApplication {
        app()
        val revisionPath = "/api/v1/companies/$company/courses/$course/revisions"
        val latestPath = "$revisionPath/latest"
        assertEquals(HttpStatusCode.Unauthorized, client.get(latestPath).status)
        val missing = client.get(latestPath) { bearerAuth("trainer-token") }
        assertEquals(HttpStatusCode.NotFound, missing.status)
        assertEquals("syllabus_not_found", json(missing)["error"]["code"].asText())
        val first = json(client.postJson(revisionPath, syllabus, "trainer-token"))
        val second = json(client.postJson(revisionPath, syllabus, "trainer-token"))
        val latest = client.get(latestPath) { bearerAuth("trainer-token") }
        assertEquals(HttpStatusCode.OK, latest.status)
        assertEquals("no-store", latest.headers[HttpHeaders.CacheControl])
        val target = json(latest)
        assertEquals(second["id"], target["id"])
        assertEquals(2, target["number"].asInt())
        val lessons = target["modules"][0]["lessons"]
        assertEquals(second["modules"][0]["lessons"][0]["id"], lessons[0]["id"])
        assertFalse(first["modules"][0]["lessons"][0]["id"] == lessons[0]["id"])
        assertEquals(setOf("id", "title"), lessons[1].properties().map { it.key }.toSet())
        assertEquals(HttpStatusCode.NotFound, client.get(latestPath) { bearerAuth("student-token") }.status)
        assertEquals(
            HttpStatusCode.NotFound,
            client.get("/api/v1/companies/${UUID.randomUUID()}/courses/$course/revisions/latest") { bearerAuth("trainer-token") }.status,
        )
    }

    @Test
    fun `editor loads a historical syllabus with its answers only for its assigned trainer`() = testApplication {
        app()
        val path = "/api/v1/companies/$company/courses/$course/revisions"
        val first = json(client.postJson(path, syllabus, "trainer-token"))
        client.postJson(path, syllabus.replace("Hola", "Cambio"), "trainer-token")
        val older = client.get("$path/editor?number=1") { bearerAuth("trainer-token") }
        assertEquals(HttpStatusCode.OK, older.status)
        assertEquals("no-store", older.headers[HttpHeaders.CacheControl])
        assertEquals(first, json(older))
        val latest = client.get("$path/editor") { bearerAuth("trainer-token") }
        assertEquals("Cambio", json(latest)["modules"][0]["lessons"][0]["body"].asText())
        assertEquals(HttpStatusCode.NotFound, client.get("$path/editor") { bearerAuth("student-token") }.status)
        assertEquals(HttpStatusCode.BadRequest, client.get("$path/editor?number=0") { bearerAuth("trainer-token") }.status)
    }

    @Test
    fun `student completes, attempts and receives server computed progress`() = testApplication {
        app()
        val revision = json(client.postJson("/api/v1/companies/$company/courses/$course/revisions", syllabus, "trainer-token"))
        val lessons = revision["modules"][0]["lessons"]
        val intro = lessons[0]["id"].asText()
        val quiz = lessons[1]["id"].asText()

        val completed = json(client.postJson("/api/v1/courses/$course/lessons/$intro/complete"))
        assertEquals(50, completed["percent"].asInt())

        val failed = client.postJson("/api/v1/courses/$course/lessons/$quiz/attempts", """{"answers":[0]}""")
        assertEquals(HttpStatusCode.Created, failed.status)
        assertFalse(json(failed)["attempt"]["passed"].asBoolean())

        val passed = json(client.postJson("/api/v1/courses/$course/lessons/$quiz/attempts", """{"answers":[1]}"""))
        assertTrue(passed["attempt"]["passed"].asBoolean())
        assertEquals(100, passed["progress"]["percent"].asInt())
    }

    @Test
    fun `invalid input, foreign roles and spoofed fields get stable errors`() = testApplication {
        app()
        assertEquals(HttpStatusCode.Unauthorized, client.postJson("/api/v1/courses/$course/lessons/${UUID.randomUUID()}/complete", token = null).status)
        assertEquals(
            HttpStatusCode.Forbidden,
            client.postJson("/api/v1/companies/$company/courses/$course/revisions", syllabus, "student-token").status,
        )
        assertEquals(
            HttpStatusCode.BadRequest,
            client.postJson("/api/v1/companies/$company/courses/$course/revisions", """{"modules":[{"title":"M","lessons":[{"activityKey":"a","title":"A","kind":"video"}]}]}""", "trainer-token").status,
        )
        assertEquals(HttpStatusCode.Conflict, client.get("/api/v1/courses/$course/learning") { bearerAuth("student-token") }.status)

        val revision = json(client.postJson("/api/v1/companies/$company/courses/$course/revisions", syllabus, "trainer-token"))
        val intro = revision["modules"][0]["lessons"][0]["id"].asText()
        assertEquals(
            HttpStatusCode.BadRequest,
            client.postJson("/api/v1/courses/$course/lessons/$intro/attempts", """{"answers":[1],"score":100}""").status,
        )
        assertEquals(HttpStatusCode.NotFound, client.postJson("/api/v1/courses/$course/lessons/${UUID.randomUUID()}/complete").status)
        assertEquals(HttpStatusCode.NotFound, client.get("/api/v1/courses/$course/learning") { bearerAuth("trainer-token") }.status)
        assertTrue(store.completions.isEmpty())
    }

    @Test
    fun `routes answer 503 when persistence is not configured`() = testApplication {
        app(withService = false)
        assertEquals(HttpStatusCode.ServiceUnavailable, client.get("/api/v1/courses/$course/learning") { bearerAuth("student-token") }.status)
    }

    private suspend fun HttpClient.postJson(path: String, body: String? = null, token: String? = "student-token"): HttpResponse =
        post(path) {
            if (token != null) bearerAuth(token)
            if (body != null) {
                contentType(ContentType.Application.Json)
                setBody(body)
            }
        }

    private suspend fun json(response: HttpResponse) = mapper.readTree(response.bodyAsText())

    private fun principal() = AuthenticatedPrincipal(
        userId = UUID.randomUUID(),
        issuer = "https://auth.example.test",
        audience = "authenticated",
        expiresAt = Instant.parse("2030-01-01T00:00:00Z"),
    )
}
