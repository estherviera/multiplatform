package com.nexora.backend

import com.fasterxml.jackson.databind.ObjectMapper
import com.nexora.backend.adapter.auth.CachingJwksKeyProvider
import com.nexora.backend.adapter.auth.JwksFetcher
import com.nexora.backend.adapter.auth.JwtAuthConfig
import com.nexora.backend.adapter.auth.NimbusJwtAccessTokenVerifier
import com.nexora.backend.adapter.http.ktor.nexoraSaasModule
import com.nexora.backend.application.multitenant.CompanyQueryRepository
import com.nexora.backend.application.persistence.TransactionManager
import com.nexora.backend.application.persistence.TransactionalSession
import com.nexora.backend.application.reporting.CompanyReportingService
import com.nexora.backend.application.reporting.ReportingRepository
import com.nexora.backend.bootstrap.AppConfig
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.multitenant.Company
import com.nexora.backend.domain.multitenant.CompanyMembership
import com.nexora.backend.domain.multitenant.CompanyRole
import com.nexora.backend.domain.multitenant.CompanyStatus
import com.nexora.backend.domain.multitenant.MembershipStatus
import com.nexora.backend.domain.multitenant.PageRequest
import com.nexora.backend.domain.multitenant.PagedResult
import com.nexora.backend.domain.multitenant.UserCompanySummary
import com.nexora.backend.domain.reporting.AuditEventEntry
import com.nexora.backend.domain.reporting.AuditEventFilter
import com.nexora.backend.domain.reporting.CourseReportSummary
import com.nexora.backend.domain.reporting.LearnerProgressReportEntry
import com.nexora.backend.domain.reporting.ReportDateRange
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
import kotlin.test.assertTrue

/**
 * Unit / HTTP contract tests for Phase 8B reporting and audit query endpoints (T19).
 */
class CompanyReportingRoutesUnitTest {
    private val json = ObjectMapper()
    private val issuer = "http://127.0.0.1:55421"
    private val audience = "authenticated"
    private val fixedNow = Instant.parse("2026-12-05T23:50:00Z")
    private val fixedClock = Clock.fixed(fixedNow, ZoneOffset.UTC)

    private fun testKey(): ECKey = ECKeyGenerator(Curve.P_256)
        .keyID("unit-kid-8b")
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
    fun `reporting and audit endpoints require JWT and fail closed with 503 when persistence is disabled`() =
        testApplication {
            val key = testKey()
            val token = signToken(key, UUID.randomUUID())
            val cid = UUID.randomUUID()
            val courseId = UUID.randomUUID()

            application {
                nexoraSaasModule(testAppConfig(), accessTokenVerifier = testVerifier(key))
            }

            val paths = listOf(
                "/api/v1/companies/$cid/reports/overview",
                "/api/v1/companies/$cid/courses/$courseId/reports/progress",
                "/api/v1/companies/$cid/audit-events",
            )
            for (path in paths) {
                assertEquals(HttpStatusCode.Unauthorized, client.get(path).status)
                val resp = client.get(path) { header(HttpHeaders.Authorization, "Bearer $token") }
                assertEquals(HttpStatusCode.ServiceUnavailable, resp.status)
                assertEquals("persistence_unavailable", json.readTree(resp.bodyAsText())["error"]["code"].asText())
            }
        }

    @Test
    fun `validates UUIDs, ISO-8601 date ranges, audit filters, and pagination before DB access`() =
        testApplication {
            val key = testKey()
            val token = signToken(key, UUID.randomUUID())
            val cid = UUID.randomUUID()
            val courseId = UUID.randomUUID()
            var dbTouched = false

            val neverTouchTx = object : TransactionManager {
                override suspend fun <T> inAuthenticatedTransaction(
                    principal: AuthenticatedPrincipal,
                    readOnly: Boolean,
                    block: (TransactionalSession) -> T,
                ): T {
                    dbTouched = true
                    error("DB must not be touched on validation failure")
                }

                override suspend fun <T> inInfrastructureTransaction(
                    readOnly: Boolean,
                    block: (TransactionalSession) -> T,
                ): T {
                    dbTouched = true
                    error("DB must not be touched")
                }
            }
            val unusedCompanies = object : CompanyQueryRepository {
                override fun listActiveCompaniesForUser(session: TransactionalSession, userId: UUID, page: PageRequest): PagedResult<UserCompanySummary> = error("unused")
                override fun findActiveCompanyById(session: TransactionalSession, companyId: UUID): Company? = error("unused")
                override fun findActiveMembership(session: TransactionalSession, companyId: UUID, userId: UUID): CompanyMembership? = error("unused")
                override fun listVisibleMemberships(session: TransactionalSession, companyId: UUID, page: PageRequest): PagedResult<CompanyMembership> = error("unused")
            }
            val unusedReporting = object : ReportingRepository {
                override fun loadCompanyOverviewCourses(session: TransactionalSession, companyId: UUID, range: ReportDateRange, correlationId: String?) = error("unused")
                override fun countCompanyActiveLearners(session: TransactionalSession, companyId: UUID, range: ReportDateRange) = error("unused")
                override fun courseExistsInCompany(session: TransactionalSession, companyId: UUID, courseId: UUID) = error("unused")
                override fun canReadCourseReport(session: TransactionalSession, companyId: UUID, courseId: UUID) = error("unused")
                override fun listCourseLearnerProgress(session: TransactionalSession, companyId: UUID, courseId: UUID, range: ReportDateRange, page: PageRequest, correlationId: String?) = error("unused")
                override fun listCompanyAuditEvents(session: TransactionalSession, companyId: UUID, filter: AuditEventFilter, page: PageRequest) = error("unused")
            }

            application {
                nexoraSaasModule(
                    config = testAppConfig(),
                    accessTokenVerifier = testVerifier(key),
                    companyReportingService = CompanyReportingService(neverTouchTx, unusedCompanies, unusedReporting),
                )
            }

            // Malformed UUIDs -> 400
            assertEquals(
                HttpStatusCode.BadRequest,
                client.get("/api/v1/companies/not-a-uuid/reports/overview") {
                    header(HttpHeaders.Authorization, "Bearer $token")
                }.status,
            )
            assertEquals(
                HttpStatusCode.BadRequest,
                client.get("/api/v1/companies/$cid/courses/not-a-uuid/reports/progress") {
                    header(HttpHeaders.Authorization, "Bearer $token")
                }.status,
            )

            // Invalid date or from > to -> 400
            val badDates = listOf(
                "/api/v1/companies/$cid/reports/overview?from=not-a-date",
                "/api/v1/companies/$cid/reports/overview?from=2026-12-06T00:00:00Z&to=2026-12-05T00:00:00Z",
                "/api/v1/companies/$cid/courses/$courseId/reports/progress?to=",
                "/api/v1/companies/$cid/audit-events?from=2026-12-06T00:00:00Z&to=2026-12-05T00:00:00Z",
                "/api/v1/companies/$cid/audit-events?action=INVALID%20SQL",
                "/api/v1/companies/$cid/audit-events?outcome=unknown",
                "/api/v1/companies/$cid/audit-events?limit=0",
                "/api/v1/companies/$cid/courses/$courseId/reports/progress?offset=10001",
            )
            for (url in badDates) {
                val resp = client.get(url) { header(HttpHeaders.Authorization, "Bearer $token") }
                assertEquals(HttpStatusCode.BadRequest, resp.status, "Expected 400 for $url")
            }

            assertFalse(dbTouched, "Validation errors must never acquire a DB transaction")
        }

    @Test
    fun `enforces role boundaries, transaction readOnly flags, and clean JSON response envelopes`() =
        testApplication {
            val key = testKey()
            val adminId = UUID.randomUUID()
            val assignedTrainerId = UUID.randomUUID()
            val unassignedTrainerId = UUID.randomUUID()
            val memberId = UUID.randomUUID()
            val outsiderId = UUID.randomUUID()
            val companyId = UUID.randomUUID()
            val courseId = UUID.randomUUID()
            val readOnlyFlags = mutableListOf<Boolean>()

            val fakeTx = object : TransactionManager {
                override suspend fun <T> inAuthenticatedTransaction(
                    principal: AuthenticatedPrincipal,
                    readOnly: Boolean,
                    block: (TransactionalSession) -> T,
                ): T {
                    readOnlyFlags.add(readOnly)
                    return block(object : TransactionalSession {
                        override val connection: Connection get() = error("unused in unit fake")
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
                        assignedTrainerId, unassignedTrainerId ->
                            CompanyMembership(companyId, userId, CompanyRole.TRAINER, MembershipStatus.ACTIVE, fixedNow, fixedNow)
                        memberId -> CompanyMembership(companyId, userId, CompanyRole.MEMBER, MembershipStatus.ACTIVE, fixedNow, fixedNow)
                        else -> null
                    }.takeIf { companyId == company.id }
                override fun listVisibleMemberships(session: TransactionalSession, companyId: UUID, page: PageRequest) = error("unused")
            }

            val reportingRepo = object : ReportingRepository {
                override fun loadCompanyOverviewCourses(
                    session: TransactionalSession,
                    companyId: UUID,
                    range: ReportDateRange,
                    correlationId: String?,
                ) = listOf(
                    CourseReportSummary(courseId, "Curso 1", "published", "public", 4, 2, 75, 85),
                )

                override fun countCompanyActiveLearners(session: TransactionalSession, companyId: UUID, range: ReportDateRange) = 3L

                override fun courseExistsInCompany(session: TransactionalSession, companyId: UUID, courseId: UUID) =
                    companyId == company.id && courseId == courseId

                override fun canReadCourseReport(session: TransactionalSession, companyId: UUID, courseId: UUID) =
                    session.principal?.userId in setOf(adminId, assignedTrainerId)

                override fun listCourseLearnerProgress(
                    session: TransactionalSession,
                    companyId: UUID,
                    courseId: UUID,
                    range: ReportDateRange,
                    page: PageRequest,
                    correlationId: String?,
                ) = PagedResult(
                    items = listOf(
                        LearnerProgressReportEntry(
                            enrollmentId = UUID.randomUUID(),
                            userId = UUID.randomUUID(),
                            displayName = "Alumno Uno",
                            enrollmentSource = "free",
                            enrolledAt = fixedNow,
                            revisionNumber = 1,
                            completedLessons = 2,
                            totalLessons = 2,
                            progressPercent = 100,
                            exerciseAttemptsCount = 1,
                            passedExercisesCount = 1,
                            bestAverageScorePercent = 100,
                        ),
                    ),
                    limit = page.limit,
                    offset = page.offset,
                    hasMore = false,
                )

                override fun listCompanyAuditEvents(
                    session: TransactionalSession,
                    companyId: UUID,
                    filter: AuditEventFilter,
                    page: PageRequest,
                ) = PagedResult(
                    items = listOf(
                        AuditEventEntry(
                            id = UUID.randomUUID(),
                            occurredAt = fixedNow,
                            actorUserId = adminId,
                            companyId = companyId,
                            action = "report.company_overview_viewed",
                            targetType = "company_report",
                            targetId = companyId.toString(),
                            outcome = "succeeded",
                            correlationId = "req-8b",
                            metadataJson = """{"courseCount":1}""",
                        ),
                    ),
                    limit = page.limit,
                    offset = page.offset,
                    hasMore = false,
                )
            }

            application {
                nexoraSaasModule(
                    config = testAppConfig(),
                    accessTokenVerifier = testVerifier(key),
                    companyReportingService = CompanyReportingService(fakeTx, companies, reportingRepo),
                )
            }

            // Admin reads overview -> 200 OK (write-enabled tx because SQL writes audit row)
            val overview = client.get("/api/v1/companies/$companyId/reports/overview") {
                header(HttpHeaders.Authorization, "Bearer ${signToken(key, adminId)}")
            }
            assertEquals(HttpStatusCode.OK, overview.status)
            assertEquals("no-store", overview.headers[HttpHeaders.CacheControl])
            val overviewJson = json.readTree(overview.bodyAsText())
            assertEquals(1, overviewJson["totalCourses"].asInt())
            assertEquals(4, overviewJson["totalEnrollments"].asInt())
            assertEquals(3, overviewJson["activeLearners"].asInt())
            assertFalse(readOnlyFlags.last())

            // Assigned trainer reads course progress -> 200 OK; cannot read overview or audit -> 403
            val trainerProgress = client.get("/api/v1/companies/$companyId/courses/$courseId/reports/progress") {
                header(HttpHeaders.Authorization, "Bearer ${signToken(key, assignedTrainerId)}")
            }
            assertEquals(HttpStatusCode.OK, trainerProgress.status)
            assertEquals("Alumno Uno", json.readTree(trainerProgress.bodyAsText())["items"][0]["displayName"].asText())
            assertFalse(readOnlyFlags.last())

            assertEquals(
                HttpStatusCode.Forbidden,
                client.get("/api/v1/companies/$companyId/reports/overview") {
                    header(HttpHeaders.Authorization, "Bearer ${signToken(key, assignedTrainerId)}")
                }.status,
            )
            assertEquals(
                HttpStatusCode.Forbidden,
                client.get("/api/v1/companies/$companyId/audit-events") {
                    header(HttpHeaders.Authorization, "Bearer ${signToken(key, assignedTrainerId)}")
                }.status,
            )

            // Unassigned trainer & member cannot read course progress -> 403
            for (denied in listOf(unassignedTrainerId, memberId)) {
                assertEquals(
                    HttpStatusCode.Forbidden,
                    client.get("/api/v1/companies/$companyId/courses/$courseId/reports/progress") {
                        header(HttpHeaders.Authorization, "Bearer ${signToken(key, denied)}")
                    }.status,
                )
            }

            // Outsider -> 404 everywhere
            assertEquals(
                HttpStatusCode.NotFound,
                client.get("/api/v1/companies/$companyId/reports/overview") {
                    header(HttpHeaders.Authorization, "Bearer ${signToken(key, outsiderId)}")
                }.status,
            )

            // Admin reads audit events (readOnly = true) and metadata deserializes as JSON object
            val auditResp = client.get("/api/v1/companies/$companyId/audit-events?action=report.company_overview_viewed&outcome=succeeded") {
                header(HttpHeaders.Authorization, "Bearer ${signToken(key, adminId)}")
            }
            assertEquals(HttpStatusCode.OK, auditResp.status)
            assertEquals("no-store", auditResp.headers[HttpHeaders.CacheControl])
            assertTrue(readOnlyFlags.last())
            val auditItem = json.readTree(auditResp.bodyAsText())["items"][0]
            assertEquals("report.company_overview_viewed", auditItem["action"].asText())
            assertEquals(1, auditItem["metadata"]["courseCount"].asInt())
        }
}
