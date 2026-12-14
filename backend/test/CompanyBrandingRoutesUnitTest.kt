package com.nexora.backend

import com.fasterxml.jackson.databind.ObjectMapper
import com.nexora.backend.adapter.auth.CachingJwksKeyProvider
import com.nexora.backend.adapter.auth.JwksFetcher
import com.nexora.backend.adapter.auth.JwtAuthConfig
import com.nexora.backend.adapter.auth.NimbusJwtAccessTokenVerifier
import com.nexora.backend.adapter.http.ktor.nexoraSaasModule
import com.nexora.backend.application.courses.CatalogCourseCandidate
import com.nexora.backend.application.courses.ListPublicCourses
import com.nexora.backend.application.courses.PublicCatalogCourse
import com.nexora.backend.application.multitenant.CompanyBrandingRepository
import com.nexora.backend.application.multitenant.CompanyBrandingService
import com.nexora.backend.application.multitenant.CompanyQueryRepository
import com.nexora.backend.application.persistence.TransactionManager
import com.nexora.backend.application.persistence.TransactionalSession
import com.nexora.backend.bootstrap.AppConfig
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.courses.CourseStatus
import com.nexora.backend.domain.courses.CourseVisibility
import com.nexora.backend.domain.multitenant.Company
import com.nexora.backend.domain.multitenant.CompanyBranding
import com.nexora.backend.domain.multitenant.CompanyMembership
import com.nexora.backend.domain.multitenant.CompanyRole
import com.nexora.backend.domain.multitenant.CompanyStatus
import com.nexora.backend.domain.multitenant.MembershipStatus
import com.nexora.backend.domain.multitenant.PageRequest
import com.nexora.backend.domain.multitenant.PagedResult
import com.nexora.backend.domain.multitenant.PublicCompanyBranding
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
import java.util.Currency
import java.util.Date
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Unit / HTTP contract tests for Phase 8A structured company branding:
 * - Auth enforcement and fail-closed 503 when persistence is disabled.
 * - Strict validation before touching DB (HTML/tags, control chars, invalid hex, traversal/schemes).
 * - Hex color normalization, role enforcement, cross-company 404, and catalog projection.
 */
class CompanyBrandingRoutesUnitTest {
    private val json = ObjectMapper()
    private val issuer = "http://127.0.0.1:55421"
    private val audience = "authenticated"
    private val fixedNow = Instant.parse("2026-12-05T23:40:00Z")
    private val fixedClock = Clock.fixed(fixedNow, ZoneOffset.UTC)

    private fun testKey(): ECKey = ECKeyGenerator(Curve.P_256)
        .keyID("unit-kid-8a")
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
    fun `branding endpoints require JWT on company routes and fail closed with 503 when persistence is disabled`() =
        testApplication {
            val key = testKey()
            val token = signToken(key, UUID.randomUUID())
            val companyId = UUID.randomUUID()

            application {
                nexoraSaasModule(testAppConfig(), accessTokenVerifier = testVerifier(key))
            }

            assertEquals(HttpStatusCode.Unauthorized, client.get("/api/v1/companies/$companyId/branding").status)
            assertEquals(
                HttpStatusCode.Unauthorized,
                client.put("/api/v1/companies/$companyId/branding") {
                    contentType(ContentType.Application.Json)
                    setBody("""{"displayName":"Acme"}""")
                }.status,
            )

            // Valid JWT / public endpoint with persistence disabled -> 503 persistence_unavailable
            for (resp in listOf(
                client.get("/api/v1/companies/$companyId/branding") { header(HttpHeaders.Authorization, "Bearer $token") },
                client.put("/api/v1/companies/$companyId/branding") {
                    header(HttpHeaders.Authorization, "Bearer $token")
                    contentType(ContentType.Application.Json)
                    setBody("""{"displayName":"Acme"}""")
                },
                client.get("/api/v1/catalog/companies/$companyId/branding"),
            )) {
                assertEquals(HttpStatusCode.ServiceUnavailable, resp.status)
                assertEquals("persistence_unavailable", json.readTree(resp.bodyAsText())["error"]["code"].asText())
            }
        }

    @Test
    fun `validates structured branding fields before DB access and enforces body size and content type`() =
        testApplication {
            val key = testKey()
            val adminId = UUID.randomUUID()
            val token = signToken(key, adminId)
            val companyId = UUID.randomUUID()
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
                    error("DB must not be touched on validation failure")
                }
            }
            val unusedCompanies = object : CompanyQueryRepository {
                override fun listActiveCompaniesForUser(session: TransactionalSession, userId: UUID, page: PageRequest): PagedResult<UserCompanySummary> = error("unused")
                override fun findActiveCompanyById(session: TransactionalSession, companyId: UUID): Company? = error("unused")
                override fun findActiveMembership(session: TransactionalSession, companyId: UUID, userId: UUID): CompanyMembership? = error("unused")
                override fun listVisibleMemberships(session: TransactionalSession, companyId: UUID, page: PageRequest): PagedResult<CompanyMembership> = error("unused")
            }
            val unusedBrandingRepo = object : CompanyBrandingRepository {
                override fun findByCompanyId(session: TransactionalSession, companyId: UUID): CompanyBranding? = error("unused")
                override fun upsert(session: TransactionalSession, branding: CompanyBranding): CompanyBranding = error("unused")
                override fun setTransactionCorrelationId(session: TransactionalSession, correlationId: String?) = error("unused")
                override fun findPublicBrandingByCompanyId(session: TransactionalSession, companyId: UUID): PublicCompanyBranding? = error("unused")
                override fun listPublicDirectory(session: TransactionalSession, page: PageRequest) = error("unused")
            }

            application {
                nexoraSaasModule(
                    config = testAppConfig(),
                    accessTokenVerifier = testVerifier(key),
                    companyBrandingService = CompanyBrandingService(neverTouchTx, unusedCompanies, unusedBrandingRepo),
                )
            }

            val invalidPayloads = listOf(
                """{"displayName":"<script>alert(1)</script>"}""",
                """{"tagline":"Hola\n<img src=x onerror=alert(1)>"}""",
                """{"displayName":"   "}""",
                """{"primaryColor":"red"}""",
                """{"secondaryColor":"#FFF"}""",
                """{"accentColor":"#12345G"}""",
                """{"logoPath":"../secret/logo.png"}""",
                """{"logoPath":"https://evil.example/logo.png"}""",
                """{"bannerPath":"javascript:alert(1)"}""",
                """{"bannerPath":"data:image/svg+xml,<svg/>"}""",
                """{"icon":"abc"}""",
                """{"icon":"🎨 x"}""",
                """{"icon":"<b>"}""",
                """{"category":"<script>"}""",
                """{"displayName":"Acme","companyId":"$companyId"}""",
            )
            for (payload in invalidPayloads) {
                val resp = client.put("/api/v1/companies/$companyId/branding") {
                    header(HttpHeaders.Authorization, "Bearer $token")
                    contentType(ContentType.Application.Json)
                    setBody(payload)
                }
                assertEquals(HttpStatusCode.BadRequest, resp.status, "Must reject payload: $payload")
            }

            // Malformed UUID -> 400 invalid_company_id
            assertEquals(
                HttpStatusCode.BadRequest,
                client.get("/api/v1/catalog/companies/not-a-uuid/branding").status,
            )

            // Oversized payload (> 16 KiB) -> 413 payload_too_large
            val tooLarge = client.put("/api/v1/companies/$companyId/branding") {
                header(HttpHeaders.Authorization, "Bearer $token")
                contentType(ContentType.Application.Json)
                setBody("""{"displayName":"${"A".repeat(20_000)}"}""")
            }
            assertEquals(HttpStatusCode.PayloadTooLarge, tooLarge.status)

            // Wrong Content-Type -> 415 unsupported_media_type
            val wrongType = client.put("/api/v1/companies/$companyId/branding") {
                header(HttpHeaders.Authorization, "Bearer $token")
                contentType(ContentType.Text.Plain)
                setBody("""{"displayName":"Acme"}""")
            }
            assertEquals(HttpStatusCode.UnsupportedMediaType, wrongType.status)

            assertFalse(dbTouched, "Invalid branding requests must never touch DB")
        }

    @Test
    fun `normalizes hex colors, enforces admin-only writes, hides foreign companies, and projects safe branding to catalog`() =
        testApplication {
            val key = testKey()
            val adminId = UUID.randomUUID()
            val memberId = UUID.randomUUID()
            val outsiderId = UUID.randomUUID()
            val companyId = UUID.randomUUID()
            val stored = linkedMapOf<UUID, CompanyBranding>()
            var hasPublicCourse = true

            val fakeTx = object : TransactionManager {
                override suspend fun <T> inAuthenticatedTransaction(
                    principal: AuthenticatedPrincipal,
                    readOnly: Boolean,
                    block: (TransactionalSession) -> T,
                ): T = block(object : TransactionalSession {
                    override val connection: Connection get() = error("unused in unit fake")
                    override val principal: AuthenticatedPrincipal = principal
                })

                override suspend fun <T> inInfrastructureTransaction(
                    readOnly: Boolean,
                    block: (TransactionalSession) -> T,
                ): T = block(object : TransactionalSession {
                    override val connection: Connection get() = error("unused in unit fake")
                    override val principal: AuthenticatedPrincipal? = null
                })
            }

            val company = Company(companyId, "acme", "Acme Academy", CompanyStatus.ACTIVE, fixedNow, fixedNow)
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

            val brandingRepo = object : CompanyBrandingRepository {
                override fun findByCompanyId(session: TransactionalSession, companyId: UUID) = stored[companyId]
                override fun upsert(session: TransactionalSession, branding: CompanyBranding): CompanyBranding {
                    val saved = branding.copy(updatedAt = fixedNow)
                    stored[branding.companyId] = saved
                    return saved
                }
                override fun setTransactionCorrelationId(session: TransactionalSession, correlationId: String?) {}
                override fun findPublicBrandingByCompanyId(session: TransactionalSession, companyId: UUID): PublicCompanyBranding? {
                    if (companyId != company.id || !hasPublicCourse) return null
                    val b = stored[companyId]
                    return PublicCompanyBranding(
                        companyId = company.id,
                        companyName = company.name,
                        displayName = b?.displayName,
                        tagline = b?.tagline,
                        primaryColor = b?.primaryColor,
                        secondaryColor = b?.secondaryColor,
                        accentColor = b?.accentColor,
                        logoPath = b?.logoPath,
                        bannerPath = b?.bannerPath,
                        category = b?.category,
                        icon = b?.icon,
                    )
                }
                override fun listPublicDirectory(session: TransactionalSession, page: PageRequest) =
                    PagedResult(
                        listOfNotNull(findPublicBrandingByCompanyId(session, company.id)?.let {
                            com.nexora.backend.domain.multitenant.PublicCompanyDirectoryEntry(it, 2, 1)
                        }),
                        page.limit, page.offset, false,
                    )
            }

            val courseId = UUID.randomUUID()
            val catalog = ListPublicCourses {
                val b = stored[company.id]?.let {
                    PublicCompanyBranding(
                        company.id, company.name, it.displayName, it.tagline,
                        it.primaryColor, it.secondaryColor, it.accentColor, it.logoPath, it.bannerPath,
                    ).takeIf { p -> p.hasConfiguredAttributes() }
                }
                listOf(
                    CatalogCourseCandidate(
                        PublicCatalogCourse(
                            id = courseId,
                            companyId = company.id,
                            title = "Curso Público",
                            categoryId = null,
                            topicIds = emptySet(),
                            priceMinor = 0,
                            currency = Currency.getInstance("EUR"),
                            companyName = company.name,
                            companyBranding = b,
                        ),
                        status = if (hasPublicCourse) CourseStatus.PUBLISHED else CourseStatus.ARCHIVED,
                        visibility = CourseVisibility.PUBLIC,
                        companyStatus = CompanyStatus.ACTIVE,
                    ),
                )
            }

            application {
                nexoraSaasModule(
                    config = testAppConfig(),
                    accessTokenVerifier = testVerifier(key),
                    companyBrandingService = CompanyBrandingService(fakeTx, companies, brandingRepo),
                    listPublicCourses = catalog,
                )
            }

            // Admin updates branding with lowercase hex -> normalized to uppercase & persisted
            val putResp = client.put("/api/v1/companies/$companyId/branding") {
                header(HttpHeaders.Authorization, "Bearer ${signToken(key, adminId)}")
                contentType(ContentType.Application.Json)
                setBody("""{"displayName":"Acme Brand","tagline":"Learn safely","primaryColor":"#1a2b3c","accentColor":"#ff5500","logoPath":"companies/acme/logo.png","category":"Diseño","icon":"🎨"}""")
            }
            assertEquals(HttpStatusCode.OK, putResp.status)
            assertEquals("no-store", putResp.headers[HttpHeaders.CacheControl])
            val putTree = json.readTree(putResp.bodyAsText())
            assertEquals("#1A2B3C", putTree["primaryColor"].asText())
            assertEquals("#FF5500", putTree["accentColor"].asText())
            assertEquals("companies/acme/logo.png", putTree["logoPath"].asText())
            assertEquals("Diseño", putTree["category"].asText())
            assertEquals("🎨", putTree["icon"].asText())

            // Active member can read internal branding, cannot write (403)
            val memberGet = client.get("/api/v1/companies/$companyId/branding") {
                header(HttpHeaders.Authorization, "Bearer ${signToken(key, memberId)}")
            }
            assertEquals(HttpStatusCode.OK, memberGet.status)
            assertEquals("Acme Brand", json.readTree(memberGet.bodyAsText())["displayName"].asText())

            val memberPut = client.put("/api/v1/companies/$companyId/branding") {
                header(HttpHeaders.Authorization, "Bearer ${signToken(key, memberId)}")
                contentType(ContentType.Application.Json)
                setBody("""{"displayName":"Hijacked"}""")
            }
            assertEquals(HttpStatusCode.Forbidden, memberPut.status)

            // Outsider gets uniform 404 on both GET and PUT
            assertEquals(
                HttpStatusCode.NotFound,
                client.get("/api/v1/companies/$companyId/branding") {
                    header(HttpHeaders.Authorization, "Bearer ${signToken(key, outsiderId)}")
                }.status,
            )
            assertEquals(
                HttpStatusCode.NotFound,
                client.put("/api/v1/companies/$companyId/branding") {
                    header(HttpHeaders.Authorization, "Bearer ${signToken(key, outsiderId)}")
                    contentType(ContentType.Application.Json)
                    setBody("""{"displayName":"Hijacked"}""")
                }.status,
            )

            // Public catalog & public company branding expose safe structured projection
            val publicCatalog = json.readTree(client.get("/api/v1/catalog/courses").bodyAsText())["items"].single()
            assertEquals("#1A2B3C", publicCatalog["companyBranding"]["primaryColor"].asText())
            assertEquals("Acme Brand", publicCatalog["companyBranding"]["displayName"].asText())
            assertFalse(publicCatalog["companyBranding"].has("updatedAt"))

            val publicBrand = client.get("/api/v1/catalog/companies/$companyId/branding")
            assertEquals(HttpStatusCode.OK, publicBrand.status)
            assertEquals("#1A2B3C", json.readTree(publicBrand.bodyAsText())["primaryColor"].asText())
            assertEquals("🎨", json.readTree(publicBrand.bodyAsText())["icon"].asText())

            val directory = client.get("/api/v1/catalog/companies?limit=10")
            assertEquals(HttpStatusCode.OK, directory.status)
            val entry = json.readTree(directory.bodyAsText())["items"].single()
            assertEquals(companyId.toString(), entry["companyId"].asText())
            assertEquals("Diseño", entry["branding"]["category"].asText())
            assertEquals(2, entry["activeMemberCount"].asInt())
            assertEquals(1, entry["publishedCourseCount"].asInt())
            assertEquals(HttpStatusCode.BadRequest, client.get("/api/v1/catalog/companies?limit=0").status)

            // When no public course exists, public company branding hides company (404)
            hasPublicCourse = false
            assertEquals(HttpStatusCode.NotFound, client.get("/api/v1/catalog/companies/$companyId/branding").status)
            assertEquals(0, json.readTree(client.get("/api/v1/catalog/courses").bodyAsText())["items"].size())
        }
}
