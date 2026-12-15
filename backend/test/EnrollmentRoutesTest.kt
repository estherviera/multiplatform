package com.nexora.backend

import com.fasterxml.jackson.databind.ObjectMapper
import com.nexora.backend.adapter.http.ktor.nexoraSaasModule
import com.nexora.backend.application.auth.AccessTokenVerifier
import com.nexora.backend.application.auth.TokenRejectionReason
import com.nexora.backend.application.auth.TokenVerificationResult
import com.nexora.backend.application.enrollment.EnrollmentService
import com.nexora.backend.bootstrap.AppConfig
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.courses.CourseStatus
import com.nexora.backend.domain.courses.CourseVisibility
import com.nexora.backend.domain.enrollment.CourseOffer
import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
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
import java.time.Clock
import java.time.Instant
import java.util.Currency
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EnrollmentRoutesTest {
    private val company = UUID.randomUUID()
    private val freeCourse = UUID.randomUUID()
    private val paidCourse = UUID.randomUUID()
    private val privateCourse = UUID.randomUUID()
    private val student = principal()
    private val admin = principal()
    private val tokens = mapOf("student-token" to student, "admin-token" to admin)
    private val verifier = AccessTokenVerifier { token ->
        tokens[token]?.let { TokenVerificationResult.Valid(it) }
            ?: TokenVerificationResult.Invalid(TokenRejectionReason.INVALID_SIGNATURE)
    }
    private val config = AppConfig.fromEnv(emptyMap())
    private val mapper = ObjectMapper()
    private val eur = Currency.getInstance("EUR")
    private val store = InMemoryEnrollmentStore(Clock.systemUTC()).apply {
        offers[freeCourse] = CourseOffer(freeCourse, company, CourseStatus.PUBLISHED, CourseVisibility.PUBLIC, 0, eur, true)
        offers[paidCourse] = CourseOffer(paidCourse, company, CourseStatus.PUBLISHED, CourseVisibility.PUBLIC, 4_900, eur, true)
        offers[privateCourse] = CourseOffer(privateCourse, company, CourseStatus.PUBLISHED, CourseVisibility.PRIVATE, 0, eur, true)
        publicCourseTitles[freeCourse] = "Curso gratuito"
        courseTitles[privateCourse] = "Curso privado"
        admins += company to admin.userId
    }
    private val service = EnrollmentService(store.transactions, store)

    private fun ApplicationTestBuilder.app(withService: Boolean = true) =
        application { nexoraSaasModule(config, accessTokenVerifier = verifier, enrollmentService = service.takeIf { withService }) }

    @Test
    fun `free enrollment answers 201 once and 200 on retry`() = testApplication {
        app()
        val first = client.postJson("/api/v1/courses/$freeCourse/enrollments")
        val retry = client.postJson("/api/v1/courses/$freeCourse/enrollments")

        assertEquals(HttpStatusCode.Created, first.status)
        assertEquals("no-store", first.headers[HttpHeaders.CacheControl])
        assertEquals(HttpStatusCode.OK, retry.status)
        assertEquals(json(first)["id"], json(retry)["id"])
        assertEquals("free", json(first)["source"].asText())
        assertFalse(json(first).has("courseTitle"))

        val mine = json(client.get("/api/v1/me/enrollments") { bearerAuth("student-token") })
        assertEquals(1, mine["items"].size())
        assertEquals(json(first)["id"], mine["items"][0]["id"])
        assertEquals("Curso gratuito", mine["items"][0]["courseTitle"].asText())
        val other = json(client.get("/api/v1/me/enrollments") { bearerAuth("admin-token") })
        assertTrue(other["items"].isEmpty)
    }

    @Test
    fun `purchase flow uses the server price, replays by key and grants access on confirmation`() = testApplication {
        app()
        val created = client.postJson("/api/v1/courses/$paidCourse/orders", key = "order-1")
        assertEquals(HttpStatusCode.Created, created.status)
        val order = json(created)
        assertEquals(4_900, order["priceMinor"].asLong())
        assertEquals("pending", order["status"].asText())

        val replay = client.postJson("/api/v1/courses/$paidCourse/orders", key = "order-1")
        assertEquals(HttpStatusCode.OK, replay.status)
        assertEquals("true", replay.headers["X-Idempotency-Replayed"])
        assertEquals(order["id"], json(replay)["id"])

        val confirmed = json(client.postJson("/api/v1/orders/${order["id"].asText()}/confirm"))
        assertEquals("completed", confirmed["order"]["status"].asText())
        assertEquals("purchase", confirmed["enrollment"]["source"].asText())
        assertEquals(1, store.enrollments.size)
    }

    @Test
    fun `invitation is issued once with its code and redeemed through the body`() = testApplication {
        app()
        val issued = client.postJson(
            "/api/v1/courses/$privateCourse/invitations", """{"mode":"complimentary","maxUses":3}""", token = "admin-token",
        )
        assertEquals(HttpStatusCode.Created, issued.status)
        val code = json(issued)["code"].asText()
        assertFalse(store.invitations.values.any { it.digest == code })

        val redeemed = client.postJson("/api/v1/course-invitations/redeem", """{"code":"$code"}""")
        assertEquals(HttpStatusCode.Created, redeemed.status)
        assertEquals("enrolled", json(redeemed)["result"].asText())
        val mine = json(client.get("/api/v1/me/enrollments") { bearerAuth("student-token") })
        // An enrolled learner gets the private course title (V32).
        assertEquals("Curso privado", mine["items"][0]["courseTitle"].asText())

        val forbidden = client.postJson(
            "/api/v1/courses/$privateCourse/invitations", """{"mode":"complimentary"}""", token = "student-token",
        )
        assertEquals(HttpStatusCode.Forbidden, forbidden.status)
    }

    @Test
    fun `invalid input, missing credentials, hidden courses and missing persistence get stable errors`() = testApplication {
        app()
        assertEquals(HttpStatusCode.Unauthorized, client.postJson("/api/v1/courses/$freeCourse/enrollments", token = null).status)
        assertEquals(HttpStatusCode.BadRequest, client.postJson("/api/v1/courses/not-a-uuid/enrollments").status)
        assertEquals(HttpStatusCode.BadRequest, client.postJson("/api/v1/courses/$paidCourse/orders").status)
        assertEquals(HttpStatusCode.BadRequest, client.postJson("/api/v1/course-invitations/redeem", """{"code":42}""").status)
        assertEquals(
            HttpStatusCode.BadRequest,
            client.postJson("/api/v1/course-invitations/redeem", """{"code":"x","buyerId":"spoofed"}""").status,
        )
        assertEquals(HttpStatusCode.NotFound, client.postJson("/api/v1/courses/$privateCourse/enrollments").status)
        val paid = client.postJson("/api/v1/courses/$paidCourse/enrollments")
        assertEquals(HttpStatusCode.Conflict, paid.status)
        assertEquals("payment_required", json(paid)["error"]["code"].asText())
        assertEquals(
            HttpStatusCode.NotFound,
            client.postJson("/api/v1/orders/${UUID.randomUUID()}/confirm").status,
        )
        assertTrue(store.enrollments.isEmpty())
    }

    @Test
    fun `withdrawal ends access and lets the learner enroll again`() = testApplication {
        app()
        val first = json(client.postJson("/api/v1/courses/$freeCourse/enrollments"))
        val withdrawn = client.delete("/api/v1/courses/$freeCourse/enrollments") { bearerAuth("student-token") }
        assertEquals(HttpStatusCode.NoContent, withdrawn.status)
        assertTrue(json(client.get("/api/v1/me/enrollments") { bearerAuth("student-token") })["items"].isEmpty)
        // A second withdrawal, or one by somebody not enrolled, finds nothing.
        assertEquals(HttpStatusCode.NotFound, client.delete("/api/v1/courses/$freeCourse/enrollments") { bearerAuth("student-token") }.status)
        assertEquals(HttpStatusCode.Unauthorized, client.delete("/api/v1/courses/$freeCourse/enrollments").status)

        val again = client.postJson("/api/v1/courses/$freeCourse/enrollments")
        assertEquals(HttpStatusCode.Created, again.status)
        assertTrue(json(again)["id"] != first["id"])
    }

    @Test
    fun `a withdrawn learner can redeem the same code again while it has uses left`() = testApplication {
        app()
        val code = json(client.postJson(
            "/api/v1/courses/$privateCourse/invitations", """{"mode":"complimentary","maxUses":2}""", token = "admin-token",
        ))["code"].asText()
        assertEquals(HttpStatusCode.Created, client.postJson("/api/v1/course-invitations/redeem", """{"code":"$code"}""").status)
        assertEquals(HttpStatusCode.NoContent, client.delete("/api/v1/courses/$privateCourse/enrollments") { bearerAuth("student-token") }.status)
        assertEquals(HttpStatusCode.Created, client.postJson("/api/v1/course-invitations/redeem", """{"code":"$code"}""").status)
        assertEquals(1, store.enrollments.size)
    }

    @Test
    fun `paid enrollments cannot be withdrawn`() = testApplication {
        app()
        val order = json(client.postJson("/api/v1/courses/$paidCourse/orders", key = "order-w"))
        client.postJson("/api/v1/orders/${order["id"].asText()}/confirm")
        val refused = client.delete("/api/v1/courses/$paidCourse/enrollments") { bearerAuth("student-token") }
        assertEquals(HttpStatusCode.Conflict, refused.status)
        assertEquals(1, store.enrollments.size)
    }

    @Test
    fun `routes answer 503 when persistence is not configured`() = testApplication {
        app(withService = false)
        assertEquals(HttpStatusCode.ServiceUnavailable, client.postJson("/api/v1/courses/$freeCourse/enrollments").status)
    }

    private suspend fun HttpClient.postJson(
        path: String,
        body: String? = null,
        token: String? = "student-token",
        key: String? = null,
    ): HttpResponse = post(path) {
        if (token != null) bearerAuth(token)
        if (key != null) header("Idempotency-Key", key)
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
