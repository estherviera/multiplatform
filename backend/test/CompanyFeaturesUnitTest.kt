package com.nexora.backend

import com.fasterxml.jackson.databind.ObjectMapper
import com.nexora.backend.adapter.http.ktor.nexoraSaasModule
import com.nexora.backend.application.auth.AccessTokenVerifier
import com.nexora.backend.application.auth.TokenRejectionReason
import com.nexora.backend.application.auth.TokenVerificationResult
import com.nexora.backend.application.companymedia.CompanyMediaRepository
import com.nexora.backend.application.companymedia.CompanyObjectStore
import com.nexora.backend.application.companymedia.CompanyVideoConfig
import com.nexora.backend.application.companymedia.CompanyVideoService
import com.nexora.backend.application.health.HealthService
import com.nexora.backend.application.health.authProjectReference
import com.nexora.backend.application.persistence.TransactionManager
import com.nexora.backend.application.persistence.TransactionalSession
import com.nexora.backend.bootstrap.AppConfig
import com.nexora.backend.bootstrap.companyVideoConfig
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import java.lang.reflect.Proxy
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking

class CompanyFeaturesUnitTest {
    @Test
    fun `auth project reference comes from the issuer without secrets`() {
        assertEquals("ujiypafbrieenwdvonsn", authProjectReference("https://ujiypafbrieenwdvonsn.supabase.co/auth/v1"))
        assertNull(authProjectReference("http://127.0.0.1:54321/auth/v1"))
        assertNull(authProjectReference("https://auth.example.test/auth/v1"))
        assertNull(authProjectReference("https://short.supabase.co/auth/v1"))
        assertNull(authProjectReference(null))
        val report = runBlocking {
            HealthService("svc", "test", info = mapOf("authProject" to "abc")).readiness()
        }
        assertEquals(true, report.ready)
        assertEquals("abc", report.report.checks["authProject"])
    }

    @Test
    fun `readiness publishes the configured auth project`() = testApplication {
        val config = AppConfig.fromEnv(mapOf(
            "NEXORA_ENV" to "local",
            "NEXORA_AUTH_ISSUER" to "https://abcdefghijklmnopqrst.supabase.co/auth/v1",
            "NEXORA_AUTH_AUDIENCE" to "authenticated",
            "NEXORA_AUTH_JWKS_URL" to "https://abcdefghijklmnopqrst.supabase.co/auth/v1/.well-known/jwks.json",
        ))
        application { nexoraSaasModule(config = config) }
        val body = ObjectMapper().readTree(client.get("/health/ready").bodyAsText())
        assertEquals("abcdefghijklmnopqrst", body["checks"]["authProject"].asText())
    }

    @Test
    fun `video limits come from the environment and stay within the hard cap`() {
        assertEquals(20_000_000L, companyVideoConfig(emptyMap()).maxBytes)
        assertEquals(1_000_000_000L, companyVideoConfig(emptyMap()).quotaBytes)
        assertEquals(5_000_000L, companyVideoConfig(mapOf("NEXORA_MEDIA_VIDEO_MAX_BYTES" to "5000000")).maxBytes)
        assertFailsWith<IllegalArgumentException> { companyVideoConfig(mapOf("NEXORA_MEDIA_VIDEO_MAX_BYTES" to "200000000")) }
        assertFailsWith<IllegalArgumentException> { companyVideoConfig(mapOf("NEXORA_MEDIA_VIDEO_MAX_BYTES" to "20MB")) }
    }

    @Test
    fun `video uploads are rejected before touching the database when type, length or key are wrong`() = testApplication {
        val untouched = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(CompanyMediaRepository::class.java)) { _, _, _ ->
            error("repository must not be used")
        } as CompanyMediaRepository
        val noTx = object : TransactionManager {
            override suspend fun <T> inAuthenticatedTransaction(principal: AuthenticatedPrincipal, readOnly: Boolean, block: (TransactionalSession) -> T): T =
                error("no transaction expected")
            override suspend fun <T> inInfrastructureTransaction(readOnly: Boolean, block: (TransactionalSession) -> T): T =
                error("no transaction expected")
        }
        val store = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(CompanyObjectStore::class.java)) { _, _, _ ->
            error("storage must not be used")
        } as CompanyObjectStore
        val service = CompanyVideoService(noTx, untouched, store, { error("scanner must not be used") }, CompanyVideoConfig(maxBytes = 1_000))
        val verifier = AccessTokenVerifier { token ->
            if (token == "admin") TokenVerificationResult.Valid(AuthenticatedPrincipal(
                userId = UUID.randomUUID(), issuer = "https://issuer.test", audience = "authenticated", expiresAt = Instant.now().plusSeconds(600),
            )) else TokenVerificationResult.Invalid(TokenRejectionReason.INVALID_SIGNATURE)
        }
        application {
            nexoraSaasModule(config = AppConfig.fromEnv(mapOf("NEXORA_ENV" to "local")), accessTokenVerifier = verifier, companyVideoService = service)
        }
        val company = UUID.randomUUID()
        val key = UUID.randomUUID()
        val mp4 = ByteArray(32).also { "ftyp".toByteArray().copyInto(it, 4) }
        assertEquals(HttpStatusCode.Unauthorized, client.post("/api/v1/companies/$company/videos?uploadKey=$key&title=x") {
            contentType(ContentType("video", "mp4")); setBody(mp4)
        }.status)
        assertEquals(HttpStatusCode.UnsupportedMediaType, client.post("/api/v1/companies/$company/videos?uploadKey=$key&title=x") {
            bearerAuth("admin"); contentType(ContentType.Image.PNG); setBody(mp4)
        }.status)
        assertEquals(HttpStatusCode.PayloadTooLarge, client.post("/api/v1/companies/$company/videos?uploadKey=$key&title=x") {
            bearerAuth("admin"); contentType(ContentType("video", "mp4")); setBody(ByteArray(1_001))
        }.status)
        assertEquals(HttpStatusCode.BadRequest, client.post("/api/v1/companies/$company/videos?uploadKey=not-a-uuid&title=x") {
            bearerAuth("admin"); contentType(ContentType("video", "mp4")); setBody(mp4)
        }.status)
        assertEquals(HttpStatusCode.BadRequest, client.post("/api/v1/companies/$company/videos?uploadKey=$key") {
            bearerAuth("admin"); contentType(ContentType("video", "mp4")); setBody(mp4)
        }.status)
        assertEquals(HttpStatusCode.BadRequest, client.post("/api/v1/companies/$company/videos?uploadKey=$key&title=%3Cb%3E") {
            bearerAuth("admin"); contentType(ContentType("video", "mp4")); setBody(mp4)
        }.status)
    }
}
