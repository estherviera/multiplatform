package com.nexora.backend

import com.fasterxml.jackson.databind.ObjectMapper
import com.nexora.backend.adapter.http.ktor.nexoraSaasModule
import com.nexora.backend.adapter.persistence.postgres.DatabaseConfig
import com.nexora.backend.adapter.persistence.postgres.FlywayConfig
import com.nexora.backend.adapter.persistence.postgres.FlywayMigrator
import com.nexora.backend.adapter.persistence.postgres.JdbcTransactionManager
import com.nexora.backend.adapter.persistence.postgres.PostgresCompanyBrandingRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresCompanyQueryRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresCourseManagementRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresDraftCourseRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresLearningRepository
import com.nexora.backend.application.learning.LearningService
import com.nexora.backend.application.learning.LessonDraft
import com.nexora.backend.application.learning.ModuleDraft
import com.nexora.backend.application.learning.SyllabusDraft
import com.nexora.backend.domain.learning.LessonKind
import com.nexora.backend.adapter.persistence.postgres.PostgresPublicCourseCatalog
import com.nexora.backend.adapter.persistence.postgres.PostgresRuntimePool
import com.nexora.backend.application.courses.ChangeCoursePublication
import com.nexora.backend.application.courses.CoursePublicationChange
import com.nexora.backend.application.courses.ListPublicCourses
import com.nexora.backend.application.courses.ManageDraftCourse
import com.nexora.backend.application.courses.DraftCourseChange
import com.nexora.backend.application.multitenant.CompanyBrandingService
import com.nexora.backend.bootstrap.AppConfig
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.courses.Course
import com.nexora.backend.domain.courses.CourseVisibility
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
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.SecureRandom
import java.sql.Connection
import java.sql.DriverManager
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.Currency
import java.util.Properties
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Assume
import org.postgresql.util.PSQLException

/**
 * Phase 8A end-to-end integration tests against real PostgreSQL 17, Flyway V1-V18, RLS,
 * durable audit_events, and local Supabase Auth ES256 JWTs.
 */
class CompanyBrandingIntegrationTest {
    private val jdbcUrl = System.getProperty(
        "nexora.test.localPostgresUrl",
        System.getenv("NEXORA_RUNTIME_JDBC_URL") ?: "jdbc:postgresql://127.0.0.1:55422/postgres",
    )
    private val authBaseUrl = System.getProperty("nexora.test.localAuthUrl", "http://127.0.0.1:55421").trimEnd('/')
    private val mapper = ObjectMapper()
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()

    private data class AuthActor(
        val userId: UUID,
        val accessToken: String,
    )

    private fun requireEnabled() {
        val enabled = System.getProperty("nexora.test.localPostgres", "false").equals("true", ignoreCase = true)
        Assume.assumeTrue("Set -Dnexora.test.localPostgres=true to run Phase 8A integration tests", enabled)
        require(jdbcUrl.startsWith("jdbc:postgresql://127.0.0.1:") || jdbcUrl.startsWith("jdbc:postgresql://localhost:")) {
            "Integration tests must run exclusively against local loopback PostgreSQL, got '$jdbcUrl'"
        }
        val authHealthy = runCatching {
            http.send(
                HttpRequest.newBuilder(URI("$authBaseUrl/health")).GET().timeout(Duration.ofSeconds(2)).build(),
                HttpResponse.BodyHandlers.discarding(),
            ).statusCode() == 200
        }.getOrDefault(false)
        Assume.assumeTrue("Local Supabase Auth must be healthy at $authBaseUrl", authHealthy)
    }

    private fun runtimePassword(): String =
        System.getenv("NEXORA_RUNTIME_PASSWORD")?.takeIf { it.isNotEmpty() }
            ?: error("NEXORA_RUNTIME_PASSWORD environment variable is required")

    private fun migratorPassword(): String =
        (System.getenv("FLYWAY_PASSWORD") ?: System.getenv("NEXORA_MIGRATION_PASSWORD"))?.takeIf { it.isNotEmpty() }
            ?: error("FLYWAY_PASSWORD or NEXORA_MIGRATION_PASSWORD environment variable is required")

    private fun openMigratorConnection(): Connection = DriverManager.getConnection(
        jdbcUrl,
        Properties().apply {
            setProperty("user", "app_migrator")
            setProperty("password", migratorPassword())
            setProperty("sslmode", "prefer")
        },
    )

    private fun createLocalAuthActor(): AuthActor {
        val email = "nexora-8a-${UUID.randomUUID()}@example.test"
        val randomBytes = ByteArray(24).also { SecureRandom().nextBytes(it) }
        val password = "Nx!" + Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes)
        val body = mapper.writeValueAsString(mapOf("email" to email, "password" to password))
        val resp = http.send(
            HttpRequest.newBuilder(URI("$authBaseUrl/signup"))
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .header("Content-Type", "application/json")
                .timeout(Duration.ofSeconds(5))
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )
        assertEquals(200, resp.statusCode(), "Local GoTrue signup should succeed")
        val parsed = mapper.readTree(resp.body())
        return AuthActor(
            userId = UUID.fromString(parsed["user"]["id"].asText()),
            accessToken = parsed["access_token"].asText(),
        )
    }

    private fun localAppConfig(): AppConfig = AppConfig.fromEnv(
        mapOf(
            "NEXORA_ENV" to "local",
            "NEXORA_AUTH_ISSUER" to authBaseUrl,
            "NEXORA_AUTH_AUDIENCE" to "authenticated",
            "NEXORA_AUTH_JWKS_URL" to "$authBaseUrl/.well-known/jwks.json",
            "NEXORA_AUTH_ALLOWED_ALGS" to "ES256",
        ),
    )

    private fun runtimePool(maxPoolSize: Int = 2): PostgresRuntimePool = PostgresRuntimePool.create(
        DatabaseConfig(
            jdbcUrl = jdbcUrl,
            username = "app_runtime",
            password = runtimePassword(),
            schema = "nexora",
            sslMode = "prefer",
            maxPoolSize = maxPoolSize,
            minIdle = 1,
        ),
        failFast = true,
    )

    @Test
    fun `company branding enforces RLS, admin-only mutations, audit trail, and safe public catalog projection`() {
        requireEnabled()

        val migrator = FlywayMigrator(
            FlywayConfig(jdbcUrl = jdbcUrl, username = "app_migrator", password = migratorPassword(), schema = "nexora", sslMode = "prefer"),
        )
        migrator.migrate()
        assertTrue(migrator.validate().validationSuccessful)

        val companyA = UUID.randomUUID()
        val companyB = UUID.randomUUID()
        val courseAId = UUID.randomUUID()
        val adminA = createLocalAuthActor()
        val trainerA = createLocalAuthActor()
        val memberA = createLocalAuthActor()
        val adminB = createLocalAuthActor()
        val allUsers = listOf(adminA, trainerA, memberA, adminB)

        openMigratorConnection().use { conn ->
            conn.autoCommit = false
            try {
                conn.prepareStatement("INSERT INTO nexora.profiles (id, display_name) VALUES (?::uuid, ?)").use { ps ->
                    allUsers.forEachIndexed { idx, actor ->
                        ps.setString(1, actor.userId.toString())
                        ps.setString(2, "Brand User $idx")
                        ps.executeUpdate()
                    }
                }
                conn.prepareStatement("INSERT INTO nexora.companies (id, slug, name, status) VALUES (?::uuid, ?, ?, 'active')").use { ps ->
                    ps.setString(1, companyA.toString())
                    ps.setString(2, "brand-a-${companyA.toString().take(8)}")
                    ps.setString(3, "Brand Alpha")
                    ps.executeUpdate()

                    ps.setString(1, companyB.toString())
                    ps.setString(2, "brand-b-${companyB.toString().take(8)}")
                    ps.setString(3, "Brand Beta")
                    ps.executeUpdate()
                }
                conn.prepareStatement(
                    "INSERT INTO nexora.company_memberships (company_id, user_id, role, status) VALUES (?::uuid, ?::uuid, ?, 'active')",
                ).use { ps ->
                    fun addM(co: UUID, actor: AuthActor, role: String) {
                        ps.setString(1, co.toString())
                        ps.setString(2, actor.userId.toString())
                        ps.setString(3, role)
                        ps.executeUpdate()
                    }
                    addM(companyA, adminA, "company_admin")
                    addM(companyA, trainerA, "trainer")
                    addM(companyA, memberA, "member")
                    addM(companyB, adminB, "company_admin")
                }
                conn.commit()
            } catch (ex: Throwable) {
                conn.rollback()
                throw ex
            }
        }

        try {
            runtimePool(maxPoolSize = 2).use { pool ->
                val tx = JdbcTransactionManager(pool)
                val companyRepo = PostgresCompanyQueryRepository()
                val brandingService = CompanyBrandingService(tx, companyRepo, PostgresCompanyBrandingRepository())
                val courseRepo = PostgresCourseManagementRepository(tx)
                val catalogRepo = PostgresPublicCourseCatalog(tx)

                val trainerPrincipal = AuthenticatedPrincipal(
                    userId = trainerA.userId,
                    issuer = authBaseUrl,
                    audience = "authenticated",
                    sessionId = UUID.randomUUID(),
                    aal = "aal1",
                    expiresAt = Instant.now().plusSeconds(3600),
                )
                val adminAPrincipal = trainerPrincipal.copy(userId = adminA.userId)
                val memberAPrincipal = trainerPrincipal.copy(userId = memberA.userId)
                val adminBPrincipal = trainerPrincipal.copy(userId = adminB.userId)

                runBlocking {
                    val drafts = PostgresDraftCourseRepository(tx)
                    assertTrue(drafts.saveIfAuthorized(Course(courseAId, companyA, "Branding Public Course"), trainerPrincipal) { _, _, _ -> true })
                    // Public branding hidden before any public course is published
                    testApplication {
                        application {
                            nexoraSaasModule(
                                config = localAppConfig(),
                                companyBrandingService = brandingService,
                                listPublicCourses = ListPublicCourses(catalogRepo),
                            )
                        }

                        // 1. Default empty branding readable by active members of A, 404 for adminB
                        val initialGet = client.get("/api/v1/companies/$companyA/branding") {
                            header(HttpHeaders.Authorization, "Bearer ${memberA.accessToken}")
                        }
                        assertEquals(HttpStatusCode.OK, initialGet.status)
                        assertEquals(companyA.toString(), mapper.readTree(initialGet.bodyAsText())["companyId"].asText())

                        assertEquals(
                            HttpStatusCode.NotFound,
                            client.get("/api/v1/companies/$companyA/branding") {
                                header(HttpHeaders.Authorization, "Bearer ${adminB.accessToken}")
                            }.status,
                        )

                        // 2. Non-admin (trainerA / memberA) cannot write branding (403); adminB gets 404
                        for (actor in listOf(trainerA, memberA)) {
                            assertEquals(
                                HttpStatusCode.Forbidden,
                                client.put("/api/v1/companies/$companyA/branding") {
                                    header(HttpHeaders.Authorization, "Bearer ${actor.accessToken}")
                                    contentType(ContentType.Application.Json)
                                    setBody("""{"displayName":"Unauthorized"}""")
                                }.status,
                            )
                        }
                        assertEquals(
                            HttpStatusCode.NotFound,
                            client.put("/api/v1/companies/$companyA/branding") {
                                header(HttpHeaders.Authorization, "Bearer ${adminB.accessToken}")
                                contentType(ContentType.Application.Json)
                                setBody("""{"displayName":"Cross Tenant"}""")
                            }.status,
                        )

                        // 3. adminA updates structured branding with correlation ID -> 200 OK
                        val corrId = "corr-8a-${UUID.randomUUID().toString().take(8)}"
                        val upsertResp = client.put("/api/v1/companies/$companyA/branding") {
                            header(HttpHeaders.Authorization, "Bearer ${adminA.accessToken}")
                            header(HttpHeaders.XRequestId, corrId)
                            contentType(ContentType.Application.Json)
                            setBody(
                                """
                                {
                                  "displayName": "Brand Alpha Studio",
                                  "tagline": "Formación segura y verificada",
                                  "primaryColor": "#1e3a8a",
                                  "secondaryColor": "#0f172a",
                                  "accentColor": "#22c55e",
                                  "logoPath": "companies/alpha/logo.png",
                                  "bannerPath": "companies/alpha/banner.jpg"
                                }
                                """.trimIndent(),
                            )
                        }
                        assertEquals(HttpStatusCode.OK, upsertResp.status)
                        val body = mapper.readTree(upsertResp.bodyAsText())
                        assertEquals("#1E3A8A", body["primaryColor"].asText())
                        assertEquals("#22C55E", body["accentColor"].asText())
                        assertEquals("Brand Alpha Studio", body["displayName"].asText())

                        // 4. Before public course exists, public company branding returns 404
                        assertEquals(HttpStatusCode.NotFound, client.get("/api/v1/catalog/companies/$companyA/branding").status)

                        // 5. Publish course as public -> both /catalog/courses and /catalog/companies/{id}/branding expose branding
                        val manage = ManageDraftCourse(courseRepo)
                        val publish = ChangeCoursePublication(courseRepo)
                        manage.execute(adminAPrincipal, companyA, courseAId, DraftCourseChange.SetPrimaryTrainer(trainerA.userId))
                        // Publishing requires a usable latest revision (V30).
                        LearningService(tx, PostgresLearningRepository()).publishRevision(
                            trainerPrincipal, companyA, courseAId,
                            SyllabusDraft(listOf(ModuleDraft("Módulo 1", listOf(LessonDraft("intro", "Introducción", LessonKind.TEXT, "Texto"))))),
                        )
                        publish.execute(
                            trainerPrincipal,
                            companyA,
                            courseAId,
                            CoursePublicationChange.Publish(CourseVisibility.PUBLIC, 0L, Currency.getInstance("EUR")),
                        )

                        val publicCompanyResp = client.get("/api/v1/catalog/companies/$companyA/branding")
                        assertEquals(HttpStatusCode.OK, publicCompanyResp.status)
                        assertEquals("no-store", publicCompanyResp.headers[HttpHeaders.CacheControl])
                        val publicCompanyJson = mapper.readTree(publicCompanyResp.bodyAsText())
                        assertEquals("Brand Alpha Studio", publicCompanyJson["displayName"].asText())
                        assertEquals("#1E3A8A", publicCompanyJson["primaryColor"].asText())

                        val catalogItems = mapper.readTree(
                            client.get("/api/v1/catalog/courses?companyId=$companyA").bodyAsText(),
                        )["items"]
                        assertEquals(1, catalogItems.size())
                        assertEquals("Brand Alpha Studio", catalogItems[0]["companyBranding"]["displayName"].asText())
                        assertEquals("#1E3A8A", catalogItems[0]["companyBranding"]["primaryColor"].asText())

                        // 6. Direct SQL RLS & privilege checks as app_runtime
                        val memberSqlUpdateRows = tx.inAuthenticatedTransaction(memberAPrincipal, readOnly = false) { session ->
                            session.connection.prepareStatement(
                                "UPDATE nexora.company_branding SET display_name = 'SQL Bypass' WHERE company_id = ?::uuid",
                            ).use { ps ->
                                ps.setString(1, companyA.toString())
                                ps.executeUpdate()
                            }
                        }
                        assertEquals(0, memberSqlUpdateRows, "Non-admin member UPDATE must affect 0 rows under RLS USING")

                        val memberSqlInsert = assertFailsWith<PSQLException> {
                            tx.inAuthenticatedTransaction(memberAPrincipal, readOnly = false) { session ->
                                session.connection.prepareStatement(
                                    "INSERT INTO nexora.company_branding (company_id, display_name) VALUES (?::uuid, 'SQL Bypass')",
                                ).use { ps ->
                                    ps.setString(1, companyA.toString())
                                    ps.executeUpdate()
                                }
                            }
                        }
                        assertEquals("42501", memberSqlInsert.sqlState, "Non-admin member INSERT must fail RLS WITH CHECK")

                        val crossTenantInsert = assertFailsWith<PSQLException> {
                            tx.inAuthenticatedTransaction(adminBPrincipal, readOnly = false) { session ->
                                session.connection.prepareStatement(
                                    "INSERT INTO nexora.company_branding (company_id, display_name) VALUES (?::uuid, 'B Evil')",
                                ).use { ps ->
                                    ps.setString(1, companyA.toString())
                                    ps.executeUpdate()
                                }
                            }
                        }
                        assertEquals("42501", crossTenantInsert.sqlState, "Cross-tenant admin INSERT must fail RLS")

                        val deleteErr = assertFailsWith<PSQLException> {
                            tx.inAuthenticatedTransaction(adminAPrincipal, readOnly = false) { session ->
                                session.connection.prepareStatement("DELETE FROM nexora.company_branding WHERE company_id = ?::uuid").use { ps ->
                                    ps.setString(1, companyA.toString())
                                    ps.executeUpdate()
                                }
                            }
                        }
                        assertEquals("42501", deleteErr.sqlState, "app_runtime must never have DELETE on company_branding")

                        // 7. Verify durable audit event in nexora.audit_events
                        openMigratorConnection().use { conn ->
                            conn.prepareStatement(
                                "SELECT action, target_type, target_id, outcome, correlation_id, actor_user_id FROM nexora.audit_events WHERE company_id = ?::uuid AND action = 'company.branding_updated'",
                            ).use { ps ->
                                ps.setString(1, companyA.toString())
                                ps.executeQuery().use { rs ->
                                    assertTrue(rs.next(), "Branding update must emit durable audit event")
                                    assertEquals("company.branding_updated", rs.getString(1))
                                    assertEquals("company_branding", rs.getString(2))
                                    assertEquals(companyA.toString(), rs.getString(3))
                                    assertEquals("succeeded", rs.getString(4))
                                    assertEquals(corrId, rs.getString(5))
                                    assertEquals(adminA.userId.toString(), rs.getString(6))
                                    assertFalse(rs.next())
                                }
                            }
                        }

                        // 8. Archive public course / suspend company -> hidden from catalog and public branding endpoint (404)
                        publish.execute(trainerPrincipal, companyA, courseAId, CoursePublicationChange.Archive)
                        assertEquals(HttpStatusCode.NotFound, client.get("/api/v1/catalog/companies/$companyA/branding").status)
                        assertEquals(
                            0,
                            mapper.readTree(client.get("/api/v1/catalog/courses?companyId=$companyA").bodyAsText())["items"].size(),
                        )
                    }
                }
            }
        } finally {
            openMigratorConnection().use { conn ->
                conn.autoCommit = false
                try {
                    conn.prepareStatement("UPDATE nexora.courses SET status = 'archived', primary_trainer_id = NULL WHERE id = ?").use { ps ->
                        ps.setObject(1, courseAId)
                        ps.executeUpdate()
                    }
                    conn.prepareStatement("DELETE FROM nexora.course_trainers WHERE course_id = ?").use { ps ->
                        ps.setObject(1, courseAId)
                        ps.executeUpdate()
                    }
                    for (sql in listOf(
                        "DELETE FROM nexora.revision_lessons WHERE revision_id IN (SELECT id FROM nexora.course_revisions WHERE course_id = ?)",
                        "DELETE FROM nexora.revision_modules WHERE revision_id IN (SELECT id FROM nexora.course_revisions WHERE course_id = ?)",
                        "DELETE FROM nexora.course_revisions WHERE course_id = ?",
                    )) conn.prepareStatement(sql).use { ps ->
                        ps.setObject(1, courseAId)
                        ps.executeUpdate()
                    }
                    conn.prepareStatement("DELETE FROM nexora.courses WHERE id = ?").use { ps ->
                        ps.setObject(1, courseAId)
                        ps.executeUpdate()
                    }
                    conn.prepareStatement("UPDATE nexora.companies SET status = 'suspended' WHERE id = ?::uuid").use { ps ->
                        for (co in listOf(companyA, companyB)) { ps.setString(1, co.toString()); ps.executeUpdate() }
                    }
                    conn.prepareStatement("DELETE FROM nexora.audit_events WHERE company_id = ?::uuid").use { ps ->
                        for (co in listOf(companyA, companyB)) { ps.setString(1, co.toString()); ps.executeUpdate() }
                    }
                    conn.prepareStatement("DELETE FROM nexora.company_branding WHERE company_id = ?::uuid").use { ps ->
                        for (co in listOf(companyA, companyB)) { ps.setString(1, co.toString()); ps.executeUpdate() }
                    }
                    conn.prepareStatement("DELETE FROM nexora.company_memberships WHERE company_id = ?::uuid").use { ps ->
                        for (co in listOf(companyA, companyB)) { ps.setString(1, co.toString()); ps.executeUpdate() }
                    }
                    conn.prepareStatement("DELETE FROM nexora.companies WHERE id = ?::uuid").use { ps ->
                        for (co in listOf(companyA, companyB)) { ps.setString(1, co.toString()); ps.executeUpdate() }
                    }
                    conn.prepareStatement("DELETE FROM nexora.profiles WHERE id = ?::uuid").use { ps ->
                        for (u in allUsers) { ps.setString(1, u.userId.toString()); ps.executeUpdate() }
                    }
                    conn.commit()
                } catch (_: Throwable) {
                    runCatching { conn.rollback() }
                }
            }
        }
    }
}
