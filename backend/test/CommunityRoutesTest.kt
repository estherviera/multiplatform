package com.nexora.backend

import com.fasterxml.jackson.databind.ObjectMapper
import com.nexora.backend.adapter.http.ktor.nexoraSaasModule
import com.nexora.backend.application.auth.AccessTokenVerifier
import com.nexora.backend.application.auth.TokenRejectionReason
import com.nexora.backend.application.auth.TokenVerificationResult
import com.nexora.backend.application.chat.TutorChatService
import com.nexora.backend.application.community.CommunityService
import com.nexora.backend.bootstrap.AppConfig
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.courses.CourseStatus
import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.ktor.utils.io.readLine
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CommunityRoutesTest {
    private val course = UUID.randomUUID()
    private val trainer = principal()
    private val student = principal()
    private val classmate = principal()
    private val outsider = principal()
    private val tokens = mapOf("trainer" to trainer, "student" to student, "classmate" to classmate, "outsider" to outsider)
    private val verifier = AccessTokenVerifier { token ->
        tokens[token]?.let { TokenVerificationResult.Valid(it) }
            ?: TokenVerificationResult.Invalid(TokenRejectionReason.INVALID_SIGNATURE)
    }
    private val config = AppConfig.fromEnv(emptyMap())
    private val mapper = ObjectMapper()

    private val communityStore = InMemoryCommunityStore().apply {
        courses[course] = InMemoryCommunityStore.CourseState(CourseStatus.PUBLISHED)
        moderators += course to trainer.userId
        students += course to student.userId
        students += course to classmate.userId
    }
    private val chatStore = InMemoryChatStore().apply {
        courses[course] = InMemoryChatStore.CourseState(CourseStatus.PUBLISHED, trainer.userId)
        tutors += course to trainer.userId
        enrollments += InMemoryChatStore.EnrollmentState(UUID.randomUUID(), course, student.userId)
    }
    private val community = CommunityService(communityStore.transactions, communityStore)
    private val chat = TutorChatService(chatStore.transactions, chatStore)

    private fun ApplicationTestBuilder.app(configured: Boolean = true) = application {
        nexoraSaasModule(
            config, accessTokenVerifier = verifier,
            communityService = community.takeIf { configured }, tutorChatService = chat.takeIf { configured },
        )
    }

    @Test
    fun `students post, comment and react, and the thread hides nothing visible`() = testApplication {
        app()
        val created = client.send("/api/v1/courses/$course/community/posts", """{"title":"Duda","body":"¿Cómo empiezo?","links":["https://example.org/a"]}""", "student")
        assertEquals(HttpStatusCode.Created, created.status)
        val postId = json(created)["id"].asText()

        assertEquals(HttpStatusCode.Created, client.send("/api/v1/community/posts/$postId/comments", """{"body":"Empieza por la 1"}""", "trainer").status)
        val reacted = client.put("/api/v1/community/items/$postId/reactions/useful") { bearerAuth("classmate") }
        assertEquals(1, json(reacted)["counts"]["useful"].asInt())
        assertEquals("useful", json(reacted)["mine"][0].asText())

        val thread = client.get("/api/v1/community/posts/$postId") { bearerAuth("classmate") }
        assertEquals("no-store", thread.headers[HttpHeaders.CacheControl])
        val view = json(thread)
        assertEquals("Duda", view["post"]["title"].asText())
        assertEquals(1, view["post"]["commentCount"].asInt())
        assertEquals(1, view["comments"].size())
        assertTrue(view["canWrite"].asBoolean())
        assertFalse(view["isModerator"].asBoolean())

        val feed = json(client.get("/api/v1/courses/$course/community/posts?limit=10") { bearerAuth("student") })
        assertEquals(1, feed["posts"].size())
        assertNull(feed["nextBefore"])
    }

    @Test
    fun `the feed rejects invalid and ambiguous cursors`() = testApplication {
        app()
        val path = "/api/v1/courses/$course/community/posts"
        val invalid = client.get("$path?cursor=unknown") { bearerAuth("student") }
        val ambiguous = client.get("$path?cursor=unknown&before=2026-01-01T00:00:00Z") { bearerAuth("student") }
        assertEquals(HttpStatusCode.BadRequest, invalid.status)
        assertEquals(HttpStatusCode.BadRequest, ambiguous.status)
        assertEquals("invalid_cursor", json(invalid)["error"]["code"].asText())
        assertEquals("invalid_cursor", json(ambiguous)["error"]["code"].asText())
    }

    @Test
    fun `removed content loses its text and author, and moderation goes through reports`() = testApplication {
        app()
        val postId = json(client.send("/api/v1/courses/$course/community/posts", """{"title":"Oferta","body":"Compra ya"}""", "student"))["id"].asText()
        val report = client.send("/api/v1/community/items/$postId/reports", """{"reason":"spam","details":"publicidad"}""", "classmate")
        assertEquals(HttpStatusCode.Created, report.status)
        assertEquals(HttpStatusCode.Conflict, client.send("/api/v1/community/items/$postId/reports", """{"reason":"abuse"}""", "classmate").status)
        assertEquals(HttpStatusCode.Forbidden, client.get("/api/v1/courses/$course/community/reports") { bearerAuth("classmate") }.status)

        val reports = json(client.get("/api/v1/courses/$course/community/reports") { bearerAuth("trainer") })["reports"]
        assertEquals(1, reports.size())
        val resolved = client.send("/api/v1/community/reports/${reports[0]["id"].asText()}/resolve", """{"resolution":"remove_content"}""", "trainer")
        assertEquals("actioned", json(resolved)["status"].asText())

        val removed = json(client.get("/api/v1/community/posts/$postId") { bearerAuth("student") })["post"]
        assertEquals("removed", removed["status"].asText())
        assertNull(removed["body"])
        assertNull(removed["title"])
        assertNull(removed["authorId"])
    }

    @Test
    fun `invalid input, foreign roles and unknown fields get stable errors`() = testApplication {
        app()
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/v1/courses/$course/community/posts").status)
        assertEquals(HttpStatusCode.NotFound, client.get("/api/v1/courses/$course/community/posts") { bearerAuth("outsider") }.status)
        assertEquals(HttpStatusCode.BadRequest, client.send("/api/v1/courses/$course/community/posts", """{"body":"sin título"}""", "student").status)
        assertEquals(HttpStatusCode.BadRequest, client.send("/api/v1/courses/$course/community/posts", """{"title":"t","body":"b","authorId":"${trainer.userId}"}""", "student").status)
        assertEquals(HttpStatusCode.BadRequest, client.send("/api/v1/courses/$course/community/posts", """{"title":"t","body":"b","links":["javascript:alert(1)"]}""", "student").status)
        assertEquals(HttpStatusCode.BadRequest, client.get("/api/v1/courses/$course/community/posts?before=ayer") { bearerAuth("student") }.status)
        assertEquals(HttpStatusCode.BadRequest, client.get("/api/v1/courses/not-a-uuid/community/posts") { bearerAuth("student") }.status)

        val postId = json(client.send("/api/v1/courses/$course/community/posts", """{"title":"t","body":"b"}""", "student"))["id"].asText()
        assertEquals(HttpStatusCode.BadRequest, client.put("/api/v1/community/items/$postId/reactions/love") { bearerAuth("student") }.status)
        assertEquals(HttpStatusCode.Forbidden, client.delete("/api/v1/community/items/$postId") { bearerAuth("classmate") }.status)
        assertEquals(HttpStatusCode.NoContent, client.delete("/api/v1/community/items/$postId") { bearerAuth("student") }.status)
        assertEquals(1, communityStore.items.size)
    }

    @Test
    fun `tutor conversations open, exchange messages and report unread counters`() = testApplication {
        app()
        val opened = client.send("/api/v1/courses/$course/tutor-conversations", "{}", "student")
        assertEquals(HttpStatusCode.Created, opened.status)
        val conversationId = json(opened)["id"].asText()
        assertEquals(HttpStatusCode.OK, client.send("/api/v1/courses/$course/tutor-conversations", "{}", "student").status)

        assertEquals(HttpStatusCode.Created, client.send("/api/v1/tutor-conversations/$conversationId/messages", """{"body":"Hola"}""", "student").status)
        val tutorList = json(client.get("/api/v1/me/tutor-conversations") { bearerAuth("trainer") })["conversations"]
        assertEquals(1, tutorList[0]["unread"].asInt())
        assertEquals("tutor", tutorList[0]["role"].asText())

        val page = json(client.get("/api/v1/tutor-conversations/$conversationId/messages?after=0&limit=10") { bearerAuth("trainer") })
        assertEquals(1, page["messages"][0]["seq"].asInt())
        assertTrue(page["canWrite"].asBoolean())
        assertEquals(HttpStatusCode.NoContent, client.send("/api/v1/tutor-conversations/$conversationId/read", """{"upTo":1}""", "trainer").status)
        assertEquals(0, json(client.get("/api/v1/me/tutor-conversations") { bearerAuth("trainer") })["conversations"][0]["unread"].asInt())

        assertEquals(HttpStatusCode.NotFound, client.get("/api/v1/tutor-conversations/$conversationId/messages") { bearerAuth("classmate") }.status)
        assertEquals(HttpStatusCode.BadRequest, client.send("/api/v1/tutor-conversations/$conversationId/messages", """{"body":""}""", "student").status)
        assertEquals(HttpStatusCode.NotFound, client.send("/api/v1/courses/$course/tutor-conversations", "{}", "outsider").status)
    }

    @Test
    fun `routes answer 503 when persistence is not configured`() = testApplication {
        app(configured = false)
        assertEquals(HttpStatusCode.ServiceUnavailable, client.get("/api/v1/courses/$course/community/posts") { bearerAuth("student") }.status)
        assertEquals(HttpStatusCode.ServiceUnavailable, client.get("/api/v1/me/tutor-conversations") { bearerAuth("student") }.status)
    }

    @Test
    fun `chat events resume from the cursor and unread notifications stay private`() = testApplication {
        app()
        val id = json(client.send("/api/v1/courses/$course/tutor-conversations", "{}", "student"))["id"].asText()
        val root = "/api/v1/tutor-conversations/$id"
        assertEquals(HttpStatusCode.Created, client.send("$root/messages", """{"body":"First"}""", "student").status)
        assertEquals(HttpStatusCode.Created, client.send("$root/messages", """{"body":"Second"}""", "student").status)

        assertEquals(HttpStatusCode.NotFound, client.get("$root/events") { bearerAuth("classmate") }.status)
        val unread = json(client.get("/api/v1/me/tutor-notifications") { bearerAuth("trainer") })["items"]
        assertEquals(id, unread[0]["conversationId"].asText())
        assertEquals(2, unread[0]["unread"].asInt())
        assertTrue(json(client.get("/api/v1/me/tutor-notifications") { bearerAuth("classmate") })["items"].isEmpty)

        client.prepareGet("$root/events") {
            bearerAuth("trainer")
            header("Last-Event-ID", "1")
        }.execute { response ->
            assertEquals(HttpStatusCode.OK, response.status)
            assertEquals("no-store", response.headers[HttpHeaders.CacheControl])
            val stream = response.bodyAsChannel()
            assertEquals("retry: 3000", stream.readLine())
            assertEquals("", stream.readLine())
            assertEquals("id: 2", stream.readLine())
            assertEquals("event: message", stream.readLine())
            assertTrue(stream.readLine().orEmpty().contains("Second"))
        }

        assertEquals(HttpStatusCode.NoContent, client.send("$root/read", """{"upTo":2}""", "trainer").status)
        assertTrue(json(client.get("/api/v1/me/tutor-notifications") { bearerAuth("trainer") })["items"].isEmpty)
        chatStore.tutors.remove(course to trainer.userId)
        assertEquals(HttpStatusCode.NotFound, client.get("$root/events") { bearerAuth("trainer") }.status)
    }

    @Test
    fun `community write limit is per actor and rejects excess requests`() = testApplication {
        app()
        val path = "/api/v1/courses/$course/community/posts"
        val body = """{"title":"Post","body":"Text"}"""
        repeat(30) {
            assertEquals(HttpStatusCode.Created, client.send(path, body, "student").status)
        }
        val overflow = client.send(path, body, "student")
        assertEquals(HttpStatusCode.TooManyRequests, overflow.status)
        assertTrue(overflow.headers[HttpHeaders.RetryAfter] != null)
        assertEquals(HttpStatusCode.Created, client.send(path, body, "classmate").status)
    }

    private suspend fun HttpClient.send(path: String, body: String, token: String): HttpResponse =
        post(path) {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody(body)
        }

    private suspend fun json(response: HttpResponse) = mapper.readTree(response.bodyAsText())

    private fun principal() = AuthenticatedPrincipal(
        userId = UUID.randomUUID(),
        issuer = "https://auth.example.test",
        audience = "authenticated",
        expiresAt = Instant.parse("2030-01-01T00:00:00Z"),
    )
}
