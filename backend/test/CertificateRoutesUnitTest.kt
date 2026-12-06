package com.nexora.backend

import com.fasterxml.jackson.databind.ObjectMapper
import com.nexora.backend.adapter.auth.CachingJwksKeyProvider
import com.nexora.backend.adapter.auth.JwksFetcher
import com.nexora.backend.adapter.auth.JwtAuthConfig
import com.nexora.backend.adapter.auth.NimbusJwtAccessTokenVerifier
import com.nexora.backend.adapter.http.ktor.nexoraSaasModule
import com.nexora.backend.application.certificates.CertificateRepository
import com.nexora.backend.application.certificates.CertificateService
import com.nexora.backend.application.multitenant.CompanyQueryRepository
import com.nexora.backend.application.multitenant.DomainConflictException
import com.nexora.backend.application.persistence.TransactionManager
import com.nexora.backend.application.persistence.TransactionalSession
import com.nexora.backend.bootstrap.AppConfig
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.certificates.CertificateIssuanceResult
import com.nexora.backend.domain.certificates.CourseCertificate
import com.nexora.backend.domain.multitenant.Company
import com.nexora.backend.domain.multitenant.CompanyMembership
import com.nexora.backend.domain.multitenant.CompanyRole
import com.nexora.backend.domain.multitenant.CompanyStatus
import com.nexora.backend.domain.multitenant.MembershipStatus
import com.nexora.backend.domain.multitenant.PageRequest
import com.nexora.backend.domain.multitenant.PagedResult
import com.nexora.backend.domain.multitenant.UserCompanySummary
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
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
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

/**
 * Unit / HTTP contract tests for Phase 8C immutable certificates (T20).
 */
class CertificateRoutesUnitTest {
    private val json = ObjectMapper()
    private val issuer = "http://127.0.0.1:55421"
    private val audience = "authenticated"
    private val fixedNow = Instant.parse("2026-12-06T00:00:00Z")
    private val fixedClock = Clock.fixed(fixedNow, ZoneOffset.UTC)

    private fun testKey(): ECKey = ECKeyGenerator(Curve.P_256)
        .keyID("unit-kid-8c")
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

    private fun testAppConfig(): AppConfig = AppConfig.fromEnv(
        mapOf(
            "NEXORA_ENV" to "test",
            "NEXORA_AUTH_ISSUER" to issuer,
            "NEXORA_AUTH_AUDIENCE" to audience,
            "NEXORA_AUTH_JWKS_URL" to "$issuer/.well-known/jwks.json",
        ),
    )

    @Test
    fun `certificate endpoints require JWT and fail closed with 503 when persistence is disabled`() =
        testApplication {
            val key = testKey()
            val token = signToken(key, UUID.randomUUID())
            val eid = UUID.randomUUID()
            val cid = UUID.randomUUID()
            val certId = UUID.randomUUID()

            application {
                nexoraSaasModule(testAppConfig(), accessTokenVerifier = testVerifier(key))
            }

            assertEquals(HttpStatusCode.Unauthorized, client.post("/api/v1/enrollments/$eid/certificate").status)
            assertEquals(HttpStatusCode.Unauthorized, client.get("/api/v1/me/certificates").status)
            assertEquals(HttpStatusCode.Unauthorized, client.get("/api/v1/me/certificates/$certId").status)
            assertEquals(HttpStatusCode.Unauthorized, client.get("/api/v1/companies/$cid/certificates").status)

            for (resp in listOf(
                client.post("/api/v1/enrollments/$eid/certificate") { header(HttpHeaders.Authorization, "Bearer $token") },
                client.get("/api/v1/me/certificates") { header(HttpHeaders.Authorization, "Bearer $token") },
                client.get("/api/v1/me/certificates/$certId") { header(HttpHeaders.Authorization, "Bearer $token") },
                client.get("/api/v1/companies/$cid/certificates") { header(HttpHeaders.Authorization, "Bearer $token") },
            )) {
                assertEquals(HttpStatusCode.ServiceUnavailable, resp.status)
                assertEquals("persistence_unavailable", json.readTree(resp.bodyAsText())["error"]["code"].asText())
            }
        }

    @Test
    fun `validates UUIDs and pagination before DB access and handles issuance idempotency and role bounds`() =
        testApplication {
            val key = testKey()
            val learnerId = UUID.randomUUID()
            val otherId = UUID.randomUUID()
            val adminId = UUID.randomUUID()
            val memberId = UUID.randomUUID()
            val companyId = UUID.randomUUID()
            val courseId = UUID.randomUUID()
            val completedEnrollmentId = UUID.randomUUID()
            val incompleteEnrollmentId = UUID.randomUUID()
            val revisionId = UUID.randomUUID()
            var dbTouched = false

            val certsByEnrollment = linkedMapOf<UUID, CourseCertificate>()

            val tx = object : TransactionManager {
                override suspend fun <T> inAuthenticatedTransaction(
                    principal: AuthenticatedPrincipal,
                    readOnly: Boolean,
                    block: (TransactionalSession) -> T,
                ): T {
                    dbTouched = true
                    return block(object : TransactionalSession {
                        override val connection: Connection get() = error("unused")
                        override val principal: AuthenticatedPrincipal = principal
                    })
                }

                override suspend fun <T> inInfrastructureTransaction(readOnly: Boolean, block: (TransactionalSession) -> T): T =
                    error("unused")
            }

            val company = Company(companyId, "acme", "Acme", CompanyStatus.ACTIVE, fixedNow, fixedNow)
            val companies = object : CompanyQueryRepository {
                override fun listActiveCompaniesForUser(session: TransactionalSession, userId: UUID, page: PageRequest) = error("unused")
                override fun findActiveCompanyById(session: TransactionalSession, companyId: UUID) =
                    company.takeIf { it.id == companyId }
                override fun findActiveMembership(session: TransactionalSession, companyId: UUID, userId: UUID): CompanyMembership? =
                    when (userId) {
                        adminId -> CompanyMembership(companyId, userId, CompanyRole.COMPANY_ADMIN, MembershipStatus.ACTIVE, fixedNow, fixedNow)
                        memberId -> CompanyMembership(companyId, userId, CompanyRole.MEMBER, MembershipStatus.ACTIVE, fixedNow, fixedNow)
                        else -> null
                    }.takeIf { companyId == company.id }
                override fun listVisibleMemberships(session: TransactionalSession, companyId: UUID, page: PageRequest) = error("unused")
            }

            val repo = object : CertificateRepository {
                override fun issueForEnrollment(
                    session: TransactionalSession,
                    enrollmentId: UUID,
                    correlationId: String?,
                ): CertificateIssuanceResult? {
                    if (session.principal?.userId != learnerId) return null
                    if (enrollmentId == incompleteEnrollmentId) {
                        throw DomainConflictException("course_not_completed", "Complete all lessons and exercises first")
                    }
                    if (enrollmentId != completedEnrollmentId) return null
                    val existing = certsByEnrollment[enrollmentId]
                    if (existing != null) return CertificateIssuanceResult(existing, created = false)
                    val cert = CourseCertificate(
                        id = UUID.randomUUID(),
                        certificateNumber = "NX-2026-1234567890",
                        enrollmentId = enrollmentId,
                        courseId = courseId,
                        companyId = companyId,
                        userId = learnerId,
                        revisionId = revisionId,
                        revisionNumber = 1,
                        courseTitle = "Curso Seguro",
                        companyName = "Acme",
                        learnerName = "Alumno",
                        completedLessons = 2,
                        totalLessons = 2,
                        averageExerciseScorePercent = 95,
                        issuedAt = fixedNow,
                    )
                    certsByEnrollment[enrollmentId] = cert
                    return CertificateIssuanceResult(cert, created = true)
                }

                override fun listMyCertificates(session: TransactionalSession, userId: UUID, page: PageRequest) =
                    PagedResult(certsByEnrollment.values.filter { it.userId == userId }, page.limit, page.offset, false)

                override fun findMyCertificateById(session: TransactionalSession, userId: UUID, certificateId: UUID) =
                    certsByEnrollment.values.firstOrNull { it.userId == userId && it.id == certificateId }

                override fun listCompanyCertificates(session: TransactionalSession, companyId: UUID, courseId: UUID?, page: PageRequest) =
                    PagedResult(
                        certsByEnrollment.values.filter { it.companyId == companyId && (courseId == null || it.courseId == courseId) },
                        page.limit,
                        page.offset,
                        false,
                    )
            }

            application {
                nexoraSaasModule(
                    config = testAppConfig(),
                    accessTokenVerifier = testVerifier(key),
                    certificateService = CertificateService(tx, companies, repo),
                )
            }

            // Pre-DB validations must not touch DB
            assertEquals(
                HttpStatusCode.BadRequest,
                client.post("/api/v1/enrollments/not-a-uuid/certificate") {
                    header(HttpHeaders.Authorization, "Bearer ${signToken(key, learnerId)}")
                }.status,
            )
            assertEquals(
                HttpStatusCode.BadRequest,
                client.get("/api/v1/me/certificates/not-a-uuid") {
                    header(HttpHeaders.Authorization, "Bearer ${signToken(key, learnerId)}")
                }.status,
            )
            assertEquals(
                HttpStatusCode.BadRequest,
                client.get("/api/v1/companies/$companyId/certificates?courseId=bad-uuid") {
                    header(HttpHeaders.Authorization, "Bearer ${signToken(key, adminId)}")
                }.status,
            )
            assertEquals(
                HttpStatusCode.BadRequest,
                client.get("/api/v1/me/certificates?limit=101") {
                    header(HttpHeaders.Authorization, "Bearer ${signToken(key, learnerId)}")
                }.status,
            )
            assertFalse(dbTouched, "Validation failures must never touch DB")

            // Incomplete enrollment -> 409 course_not_completed
            val incompleteResp = client.post("/api/v1/enrollments/$incompleteEnrollmentId/certificate") {
                header(HttpHeaders.Authorization, "Bearer ${signToken(key, learnerId)}")
            }
            assertEquals(HttpStatusCode.Conflict, incompleteResp.status)
            assertEquals("course_not_completed", json.readTree(incompleteResp.bodyAsText())["error"]["code"].asText())

            // Completed enrollment -> 201 Created, then idempotent 200 OK
            val first = client.post("/api/v1/enrollments/$completedEnrollmentId/certificate") {
                header(HttpHeaders.Authorization, "Bearer ${signToken(key, learnerId)}")
            }
            assertEquals(HttpStatusCode.Created, first.status)
            assertEquals("no-store", first.headers[HttpHeaders.CacheControl])
            val certId = json.readTree(first.bodyAsText())["id"].asText()

            val replay = client.post("/api/v1/enrollments/$completedEnrollmentId/certificate") {
                header(HttpHeaders.Authorization, "Bearer ${signToken(key, learnerId)}")
            }
            assertEquals(HttpStatusCode.OK, replay.status)
            assertEquals(certId, json.readTree(replay.bodyAsText())["id"].asText())

            // Other user cannot issue or read foreign certificate -> 404
            assertEquals(
                HttpStatusCode.NotFound,
                client.post("/api/v1/enrollments/$completedEnrollmentId/certificate") {
                    header(HttpHeaders.Authorization, "Bearer ${signToken(key, otherId)}")
                }.status,
            )
            assertEquals(
                HttpStatusCode.NotFound,
                client.get("/api/v1/me/certificates/$certId") {
                    header(HttpHeaders.Authorization, "Bearer ${signToken(key, otherId)}")
                }.status,
            )

            // Company admin reads company certificates -> 200; member -> 403
            val adminList = client.get("/api/v1/companies/$companyId/certificates?courseId=$courseId") {
                header(HttpHeaders.Authorization, "Bearer ${signToken(key, adminId)}")
            }
            assertEquals(HttpStatusCode.OK, adminList.status)
            assertEquals(1, json.readTree(adminList.bodyAsText())["items"].size())

            assertEquals(
                HttpStatusCode.Forbidden,
                client.get("/api/v1/companies/$companyId/certificates") {
                    header(HttpHeaders.Authorization, "Bearer ${signToken(key, memberId)}")
                }.status,
            )
        }
}
