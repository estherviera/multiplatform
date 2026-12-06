package com.nexora.backend

import com.fasterxml.jackson.databind.ObjectMapper
import com.nexora.backend.adapter.auth.CachingJwksKeyProvider
import com.nexora.backend.adapter.auth.JwksFetcher
import com.nexora.backend.adapter.auth.JwtAuthConfig
import com.nexora.backend.adapter.auth.NimbusJwtAccessTokenVerifier
import com.nexora.backend.adapter.http.ktor.nexoraSaasModule
import com.nexora.backend.application.notifications.NotificationRepository
import com.nexora.backend.application.notifications.NotificationService
import com.nexora.backend.application.persistence.TransactionManager
import com.nexora.backend.application.persistence.TransactionalSession
import com.nexora.backend.bootstrap.AppConfig
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.multitenant.PageRequest
import com.nexora.backend.domain.notifications.InAppNotification
import com.nexora.backend.domain.notifications.MarkAllNotificationsReadResult
import com.nexora.backend.domain.notifications.NotificationInboxPage
import com.nexora.backend.domain.notifications.NotificationKind
import com.nexora.backend.domain.notifications.NotificationPreferences
import com.nexora.backend.domain.notifications.NotificationTargetType
import com.nimbusds.jose.JOSEObjectType
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.ECDSASigner
import com.nimbusds.jose.jwk.Curve
import com.nimbusds.jose.jwk.ECKey
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.KeyOperation
import com.nimbusds.jose.jwk.KeyUse
import com.nimbusds.jose.jwk.gen.ECKeyGenerator
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import java.net.URI
import java.sql.Connection
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Date
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Unit / HTTP contract tests for Phase 8D durable notifications and preferences (T20).
 */
class NotificationRoutesUnitTest {
    private val json = ObjectMapper()
    private val issuer = "http://127.0.0.1:55421"
    private val audience = "authenticated"
    private val fixedNow = Instant.parse("2026-12-06T00:00:00Z")
    private val fixedClock = Clock.fixed(fixedNow, ZoneOffset.UTC)

    private fun testKey(): ECKey = ECKeyGenerator(Curve.P_256)
        .keyID("unit-kid-8d")
        .keyUse(KeyUse.SIGNATURE)
        .keyOperations(setOf(KeyOperation.VERIFY))
        .algorithm(JWSAlgorithm.ES256)
        .generate()

    private fun testVerifier(key: ECKey): NimbusJwtAccessTokenVerifier {
        val cfg = JwtAuthConfig(issuer = issuer, audience = audience, jwksUri = URI("$issuer/.well-known/jwks.json"))
        val provider = CachingJwksKeyProvider(JwksFetcher { JWKSet(key.toPublicJWK()).toString() }, clock = fixedClock)
        return NimbusJwtAccessTokenVerifier(cfg, provider, fixedClock)
    }

    private fun signToken(key: ECKey, userId: UUID): String {
        val claims = JWTClaimsSet.Builder()
            .issuer(issuer)
            .audience(audience)
            .subject(userId.toString())
            .issueTime(Date.from(fixedNow))
            .expirationTime(Date.from(fixedNow.plusSeconds(3600)))
            .claim("role", "authenticated")
            .claim("session_id", UUID.randomUUID().toString())
            .claim("aal", "aal1")
            .claim("is_anonymous", false)
            .build()
        val jwt = SignedJWT(
            JWSHeader.Builder(JWSAlgorithm.ES256).keyID(key.keyID).type(JOSEObjectType.JWT).build(),
            claims,
        )
        jwt.sign(ECDSASigner(key))
        return jwt.serialize()
    }

    private val passThroughTx = object : TransactionManager {
        override suspend fun <T> inInfrastructureTransaction(readOnly: Boolean, block: (TransactionalSession) -> T): T =
            throw UnsupportedOperationException()

        override suspend fun <T> inAuthenticatedTransaction(
            principal: AuthenticatedPrincipal,
            readOnly: Boolean,
            block: (TransactionalSession) -> T,
        ): T {
            val session = object : TransactionalSession {
                override val connection: Connection get() = throw UnsupportedOperationException()
                override val principal: AuthenticatedPrincipal = principal
            }
            return block(session)
        }
    }

    private fun fakeRepo(
        userId: UUID,
        notificationId: UUID,
    ): NotificationRepository {
        val sampleNotification = InAppNotification(
            id = notificationId,
            recipientUserId = userId,
            companyId = UUID.randomUUID(),
            courseId = null,
            kind = NotificationKind.COMPANY_INVITATION,
            title = "Invitación a Academia",
            body = "Has recibido una invitación para unirte con rol member.",
            targetType = NotificationTargetType.COMPANY_INVITATION,
            targetId = UUID.randomUUID().toString(),
            readAt = null,
            createdAt = fixedNow,
        )
        var savedPrefs: NotificationPreferences? = null
        return object : NotificationRepository {
            override fun listInbox(
                session: TransactionalSession,
                userId: UUID,
                unreadOnly: Boolean,
                page: PageRequest,
            ): NotificationInboxPage = NotificationInboxPage(
                items = listOf(sampleNotification),
                unreadCount = 1L,
                limit = page.limit,
                offset = page.offset,
                hasMore = false,
            )

            override fun markRead(session: TransactionalSession, notificationId: UUID): InAppNotification? =
                if (notificationId == sampleNotification.id) sampleNotification.copy(readAt = fixedNow) else null

            override fun markAllRead(session: TransactionalSession, userId: UUID): MarkAllNotificationsReadResult =
                MarkAllNotificationsReadResult(markedCount = 1, unreadCount = 0L)

            override fun findPreferences(session: TransactionalSession, userId: UUID): NotificationPreferences? = savedPrefs

            override fun upsertPreferences(
                session: TransactionalSession,
                preferences: NotificationPreferences,
            ): NotificationPreferences = preferences.copy(updatedAt = fixedNow).also { savedPrefs = it }
        }
    }

    @Test
    fun `unauthenticated requests and missing persistence fail closed across notification routes`() = testApplication {
        val key = testKey()
        val token = signToken(key, UUID.randomUUID())
        val notifId = UUID.randomUUID()
        application {
            nexoraSaasModule(
                config = AppConfig.fromEnv(emptyMap()),
                accessTokenVerifier = testVerifier(key),
                notificationService = null,
            )
        }

        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/v1/me/notifications").status)
        assertEquals(HttpStatusCode.Unauthorized, client.post("/api/v1/me/notifications/$notifId/read").status)
        assertEquals(HttpStatusCode.Unauthorized, client.post("/api/v1/me/notifications/read-all").status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/v1/me/notification-preferences").status)
        assertEquals(
            HttpStatusCode.Unauthorized,
            client.put("/api/v1/me/notification-preferences") {
                contentType(ContentType.Application.Json)
                setBody("""{"inAppEnabled":true,"invitationEventsEnabled":true,"certificateEventsEnabled":true,"communityEventsEnabled":true}""")
            }.status,
        )

        assertEquals(
            HttpStatusCode.ServiceUnavailable,
            client.get("/api/v1/me/notifications") { header(HttpHeaders.Authorization, "Bearer $token") }.status,
        )
        assertEquals(
            HttpStatusCode.ServiceUnavailable,
            client.get("/api/v1/me/notification-preferences") { header(HttpHeaders.Authorization, "Bearer $token") }.status,
        )
    }

    @Test
    fun `notification inbox, read actions, and preference validation follow HTTP contract`() = testApplication {
        val key = testKey()
        val userId = UUID.randomUUID()
        val notifId = UUID.randomUUID()
        val token = signToken(key, userId)
        val service = NotificationService(passThroughTx, fakeRepo(userId, notifId))

        application {
            nexoraSaasModule(
                config = AppConfig.fromEnv(emptyMap()),
                accessTokenVerifier = testVerifier(key),
                notificationService = service,
            )
        }

        // Invalid unreadOnly & limit bounds
        val badUnread = client.get("/api/v1/me/notifications?unreadOnly=yes") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.BadRequest, badUnread.status)
        assertEquals("invalid_unread_only", json.readTree(badUnread.bodyAsText())["error"]["code"].asText())

        val badLimit = client.get("/api/v1/me/notifications?limit=200") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.BadRequest, badLimit.status)

        // Invalid UUID param
        val badUuid = client.post("/api/v1/me/notifications/not-a-uuid/read") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.BadRequest, badUuid.status)
        assertEquals("invalid_notification_id", json.readTree(badUuid.bodyAsText())["error"]["code"].asText())

        // Valid inbox
        val inbox = client.get("/api/v1/me/notifications?unreadOnly=true&limit=10&offset=0") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.OK, inbox.status)
        assertEquals("no-store", inbox.headers[HttpHeaders.CacheControl])
        val inboxJson = json.readTree(inbox.bodyAsText())
        assertEquals(1L, inboxJson["unreadCount"].asLong())
        assertFalse(inboxJson["hasMore"].asBoolean())
        assertEquals("company_invitation", inboxJson["items"][0]["kind"].asText())

        // Mark unknown notification -> 404
        val unknownRead = client.post("/api/v1/me/notifications/${UUID.randomUUID()}/read") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.NotFound, unknownRead.status)
        assertEquals("notification_not_found", json.readTree(unknownRead.bodyAsText())["error"]["code"].asText())

        // Mark own notification -> 200
        val markOne = client.post("/api/v1/me/notifications/$notifId/read") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.OK, markOne.status)
        assertEquals("no-store", markOne.headers[HttpHeaders.CacheControl])
        assertTrue(json.readTree(markOne.bodyAsText()).hasNonNull("readAt"))

        // Mark all -> 200
        val markAll = client.post("/api/v1/me/notifications/read-all") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.OK, markAll.status)
        val markAllJson = json.readTree(markAll.bodyAsText())
        assertEquals(1, markAllJson["markedCount"].asInt())
        assertEquals(0L, markAllJson["unreadCount"].asLong())

        // Default preferences -> all true
        val defaultPrefs = client.get("/api/v1/me/notification-preferences") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.OK, defaultPrefs.status)
        val defaultPrefsJson = json.readTree(defaultPrefs.bodyAsText())
        assertTrue(defaultPrefsJson["inAppEnabled"].asBoolean())
        assertTrue(defaultPrefsJson["invitationEventsEnabled"].asBoolean())

        // Wrong content type -> 415
        val wrongMime = client.put("/api/v1/me/notification-preferences") {
            header(HttpHeaders.Authorization, "Bearer $token")
            contentType(ContentType.Text.Plain)
            setBody("{}")
        }
        assertEquals(HttpStatusCode.UnsupportedMediaType, wrongMime.status)

        // Missing required boolean fields -> 400
        val incompletePrefs = client.put("/api/v1/me/notification-preferences") {
            header(HttpHeaders.Authorization, "Bearer $token")
            contentType(ContentType.Application.Json)
            setBody("""{"inAppEnabled":false}""")
        }
        assertEquals(HttpStatusCode.BadRequest, incompletePrefs.status)

        // Valid PUT -> 200
        val updatedPrefs = client.put("/api/v1/me/notification-preferences") {
            header(HttpHeaders.Authorization, "Bearer $token")
            contentType(ContentType.Application.Json)
            setBody("""{"inAppEnabled":true,"invitationEventsEnabled":false,"certificateEventsEnabled":true,"communityEventsEnabled":false}""")
        }
        assertEquals(HttpStatusCode.OK, updatedPrefs.status)
        assertEquals("no-store", updatedPrefs.headers[HttpHeaders.CacheControl])
        val updatedJson = json.readTree(updatedPrefs.bodyAsText())
        assertFalse(updatedJson["invitationEventsEnabled"].asBoolean())
        assertFalse(updatedJson["communityEventsEnabled"].asBoolean())
        assertTrue(updatedJson["certificateEventsEnabled"].asBoolean())
    }
}
