package com.nexora.backend

import com.fasterxml.jackson.databind.ObjectMapper
import com.nexora.backend.adapter.persistence.postgres.PostgresEnrollmentRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresLearningRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresPrivateMediaRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresTutorChatRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresStaffCourseAdministration
import com.nexora.backend.adapter.persistence.postgres.PostgresPlatformCompanyRepository
import com.nexora.backend.adapter.persistence.postgres.PlatformDatabaseConfig
import com.nexora.backend.adapter.persistence.postgres.PostgresPlatformPool
import com.nexora.backend.application.courses.CourseAdminFilter
import com.nexora.backend.application.courses.CatalogFilters
import com.nexora.backend.application.courses.PlatformCourseChange
import com.nexora.backend.domain.auth.GlobalAdminPrincipal
import com.nexora.backend.application.chat.TutorChatService
import com.nexora.backend.application.courses.CoursePublicationChange
import com.nexora.backend.application.courses.DraftCourseChange
import com.nexora.backend.application.enrollment.EnrollmentService
import com.nexora.backend.application.enrollment.InvitationRedemptionResult
import com.nexora.backend.application.enrollment.IssueInvitationCommand
import com.nexora.backend.application.learning.LearningService
import com.nexora.backend.application.learning.LessonDraft
import com.nexora.backend.application.learning.ModuleDraft
import com.nexora.backend.application.learning.SyllabusDraft
import com.nexora.backend.application.learning.ExerciseDraft
import com.nexora.backend.application.learning.QuestionDraft
import com.nexora.backend.application.learning.buildModules
import com.nexora.backend.application.media.MediaScope
import com.nexora.backend.application.media.MediaStorageUnavailableException
import com.nexora.backend.application.media.MediaTarget
import com.nexora.backend.application.media.PrivateMediaService
import com.nexora.backend.application.media.PrivateObjectStore
import com.nexora.backend.application.multitenant.DomainConflictException
import com.nexora.backend.application.multitenant.ResourceNotFoundException
import com.nexora.backend.domain.courses.CourseStatus
import com.nexora.backend.domain.courses.CourseVisibility
import com.nexora.backend.domain.enrollment.InvitationMode
import com.nexora.backend.domain.enrollment.OrderStatus
import com.nexora.backend.domain.learning.LessonKind
import com.nexora.backend.domain.multitenant.PageRequest
import java.util.concurrent.CyclicBarrier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlin.test.assertIs
import kotlin.test.assertNull
import io.ktor.server.testing.testApplication
import io.ktor.http.contentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.ContentType
import io.ktor.client.statement.bodyAsText
import io.ktor.client.request.setBody
import io.ktor.client.request.put
import io.ktor.client.request.post
import io.ktor.client.request.get
import io.ktor.client.request.bearerAuth
import com.nexora.backend.bootstrap.AppConfig
import com.nexora.backend.application.courses.ManageDraftCourse
import com.nexora.backend.application.courses.ListPublicCourses
import com.nexora.backend.application.courses.ChangeCoursePublication
import com.nexora.backend.application.auth.TokenVerificationResult
import com.nexora.backend.application.auth.TokenRejectionReason
import com.nexora.backend.application.auth.AccessTokenVerifier
import com.nexora.backend.adapter.persistence.postgres.PostgresPublicCourseCatalog
import com.nexora.backend.adapter.persistence.postgres.PostgresCourseManagementRepository
import com.nexora.backend.adapter.http.ktor.nexoraSaasModule
import com.nexora.backend.adapter.persistence.postgres.DatabaseConfig
import com.nexora.backend.adapter.persistence.postgres.FlywayConfig
import com.nexora.backend.adapter.persistence.postgres.FlywayMigrator
import com.nexora.backend.adapter.persistence.postgres.JdbcTransactionManager
import com.nexora.backend.adapter.persistence.postgres.PostgresDraftCourseEditor
import com.nexora.backend.adapter.persistence.postgres.PostgresDraftCourseRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresRuntimePool
import com.nexora.backend.application.courses.CreateDraftCourse
import com.nexora.backend.application.courses.EditDraftCourse
import com.nexora.backend.application.multitenant.ForbiddenOperationException
import com.nexora.backend.domain.courses.Course
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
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
import java.util.Properties
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assume
import org.postgresql.util.PSQLException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Real PostgreSQL 17 integration tests for Phase 2B multitenant RLS and authorization:
 * - T03: Symmetric read isolation A/B, multi-company user, outsider, invited, suspended, suspended company, no identity.
 * - T04/T05/T06: Write isolation, anti-self-elevation, GRANT vs RLS enforcement, no company creation by app_runtime.
 * - T08: Physical connection reuse (HikariCP maxPoolSize=1) across real tenant rows.
 * - Active-admin continuity under app_runtime + real RLS: demotion/suspension denial, atomic replacement, concurrent race.
 * - Zero direct access for PUBLIC, anon, and authenticated roles.
 *
 * Opt-in via `-Dnexora.test.localPostgres=true` with passwords injected exclusively via environment variables.
 * Seeds fixtures via app_migrator and cleans up only its own synthetic UUIDs in finally.
 */
class MultitenantRlsIntegrationTest {
    private val jdbcUrl = System.getProperty(
        "nexora.test.localPostgresUrl",
        System.getenv("NEXORA_RUNTIME_JDBC_URL") ?: "jdbc:postgresql://127.0.0.1:55422/postgres",
    )
    private val authBaseUrl = System.getProperty("nexora.test.localAuthUrl", "http://127.0.0.1:55421").trimEnd('/')
    private val mapper = ObjectMapper()
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()

    private fun requireEnabled() {
        val enabled = System.getProperty("nexora.test.localPostgres", "false").equals("true", ignoreCase = true)
        Assume.assumeTrue("Set -Dnexora.test.localPostgres=true to run Phase 2B RLS integration tests", enabled)
        require(jdbcUrl.startsWith("jdbc:postgresql://127.0.0.1:") || jdbcUrl.startsWith("jdbc:postgresql://localhost:")) {
            "Integration tests must run exclusively against local loopback PostgreSQL, got '$jdbcUrl'"
        }
        val authHealthy = runCatching {
            http.send(
                HttpRequest.newBuilder(URI("$authBaseUrl/health")).GET().timeout(Duration.ofSeconds(2)).build(),
                HttpResponse.BodyHandlers.discarding(),
            ).statusCode() == 200
        }.getOrDefault(false)
        Assume.assumeTrue("Local Supabase Auth must be healthy at $authBaseUrl for real auth.users fixtures", authHealthy)
    }

    private fun runtimePassword(): String =
        System.getenv("NEXORA_RUNTIME_PASSWORD")?.takeIf { it.isNotEmpty() }
            ?: error("NEXORA_RUNTIME_PASSWORD environment variable is required")

    private fun migratorPassword(): String =
        (System.getenv("FLYWAY_PASSWORD") ?: System.getenv("NEXORA_MIGRATION_PASSWORD"))?.takeIf { it.isNotEmpty() }
            ?: error("FLYWAY_PASSWORD or NEXORA_MIGRATION_PASSWORD environment variable is required")

    private fun runFlyway() {
        val migrator = FlywayMigrator(
            FlywayConfig(
                jdbcUrl = jdbcUrl,
                username = "app_migrator",
                password = migratorPassword(),
                schema = "nexora",
                sslMode = "prefer",
            ),
        )
        migrator.migrate()
        assertTrue(migrator.validate().validationSuccessful)
    }

    private fun openMigratorConnection(): Connection {
        val props = Properties().apply {
            setProperty("user", "app_migrator")
            setProperty("password", migratorPassword())
            setProperty("sslmode", "prefer")
        }
        return DriverManager.getConnection(jdbcUrl, props)
    }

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

    private fun createLocalAuthUser(): UUID {
        val email = "nexora-2b-${UUID.randomUUID()}@example.test"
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
        return UUID.fromString(mapper.readTree(resp.body())["user"]["id"].asText())
    }

    private fun principalFor(userId: UUID): AuthenticatedPrincipal = AuthenticatedPrincipal(
        userId = userId,
        issuer = authBaseUrl,
        audience = "authenticated",
        sessionId = UUID.randomUUID(),
        aal = "aal1",
        issuedAt = Instant.now(),
        expiresAt = Instant.now().plusSeconds(3600),
    )

    private data class TenantFixture(
        val companyA: UUID,
        val companyB: UUID,
        val companySuspended: UUID,
        val adminA: AuthenticatedPrincipal,
        val trainerA: AuthenticatedPrincipal,
        val memberA: AuthenticatedPrincipal,
        val invitedA: AuthenticatedPrincipal,
        val suspendedA: AuthenticatedPrincipal,
        val adminB: AuthenticatedPrincipal,
        val dualUser: AuthenticatedPrincipal,
        val outsider: AuthenticatedPrincipal,
        val adminSuspendedCo: AuthenticatedPrincipal,
        val secondCandidate: AuthenticatedPrincipal,
    ) {
        val allCompanies: List<UUID> = listOf(companyA, companyB, companySuspended)
        val allUsers: List<UUID> = listOf(
            adminA, trainerA, memberA, invitedA, suspendedA,
            adminB, dualUser, outsider, adminSuspendedCo, secondCandidate,
        ).map { it.userId }
    }

    private fun withFixture(block: (TenantFixture) -> Unit) {
        val fixture = TenantFixture(
            companyA = UUID.randomUUID(),
            companyB = UUID.randomUUID(),
            companySuspended = UUID.randomUUID(),
            adminA = principalFor(createLocalAuthUser()),
            trainerA = principalFor(createLocalAuthUser()),
            memberA = principalFor(createLocalAuthUser()),
            invitedA = principalFor(createLocalAuthUser()),
            suspendedA = principalFor(createLocalAuthUser()),
            adminB = principalFor(createLocalAuthUser()),
            dualUser = principalFor(createLocalAuthUser()),
            outsider = principalFor(createLocalAuthUser()),
            adminSuspendedCo = principalFor(createLocalAuthUser()),
            secondCandidate = principalFor(createLocalAuthUser()),
        )

        openMigratorConnection().use { conn ->
            conn.autoCommit = false
            try {
                conn.prepareStatement("INSERT INTO nexora.profiles (id, display_name) VALUES (?::uuid, ?)").use { ps ->
                    for ((idx, uid) in fixture.allUsers.withIndex()) {
                        ps.setString(1, uid.toString())
                        ps.setString(2, "User $idx")
                        ps.executeUpdate()
                    }
                }
                conn.prepareStatement("INSERT INTO nexora.companies (id, slug, name, status) VALUES (?::uuid, ?, ?, ?)").use { ps ->
                    fun addCo(id: UUID, prefix: String, name: String, status: String) {
                        ps.setString(1, id.toString())
                        ps.setString(2, "$prefix-${id.toString().take(8)}")
                        ps.setString(3, name)
                        ps.setString(4, status)
                        ps.executeUpdate()
                    }
                    addCo(fixture.companyA, "rls-a", "Company A", "active")
                    addCo(fixture.companyB, "rls-b", "Company B", "active")
                    addCo(fixture.companySuspended, "rls-s", "Company Suspended", "suspended")
                }
                conn.prepareStatement(
                    "INSERT INTO nexora.company_memberships (company_id, user_id, role, status) VALUES (?::uuid, ?::uuid, ?, ?)",
                ).use { ps ->
                    fun addM(co: UUID, p: AuthenticatedPrincipal, role: String, status: String) {
                        ps.setString(1, co.toString())
                        ps.setString(2, p.userId.toString())
                        ps.setString(3, role)
                        ps.setString(4, status)
                        ps.executeUpdate()
                    }
                    // Company A
                    addM(fixture.companyA, fixture.adminA, "company_admin", "active")
                    addM(fixture.companyA, fixture.trainerA, "trainer", "active")
                    addM(fixture.companyA, fixture.memberA, "member", "active")
                    addM(fixture.companyA, fixture.invitedA, "member", "invited")
                    addM(fixture.companyA, fixture.suspendedA, "member", "suspended")
                    addM(fixture.companyA, fixture.dualUser, "company_admin", "active")
                    // Company B
                    addM(fixture.companyB, fixture.adminB, "company_admin", "active")
                    addM(fixture.companyB, fixture.dualUser, "member", "active")
                    // Suspended company
                    addM(fixture.companySuspended, fixture.adminSuspendedCo, "company_admin", "active")
                }
                conn.commit()
            } catch (ex: Throwable) {
                conn.rollback()
                throw ex
            }
        }

        try {
            block(fixture)
        } finally {
            // Clean up ONLY our synthetic fixture rows (suspend active companies first so admin trigger allows removal)
            openMigratorConnection().use { conn ->
                conn.autoCommit = false
                try {
                    conn.prepareStatement("UPDATE nexora.companies SET status = 'suspended' WHERE id = ?::uuid").use { ps ->
                        for (co in fixture.allCompanies) {
                            ps.setString(1, co.toString())
                            ps.executeUpdate()
                        }
                    }
                    conn.prepareStatement("DELETE FROM nexora.company_memberships WHERE company_id = ?::uuid").use { ps ->
                        for (co in fixture.allCompanies) {
                            ps.setString(1, co.toString())
                            ps.executeUpdate()
                        }
                    }
                    conn.prepareStatement("DELETE FROM nexora.companies WHERE id = ?::uuid").use { ps ->
                        for (co in fixture.allCompanies) {
                            ps.setString(1, co.toString())
                            ps.executeUpdate()
                        }
                    }
                    conn.prepareStatement("DELETE FROM nexora.profiles WHERE id = ?::uuid").use { ps ->
                        for (uid in fixture.allUsers) {
                            ps.setString(1, uid.toString())
                            ps.executeUpdate()
                        }
                    }
                    conn.commit()
                } catch (_: Throwable) {
                    runCatching { conn.rollback() }
                }
            }
        }
    }

    @Test
    fun `draft and trainer assignment persist together and reject cross-company writes`() {
        Assume.assumeTrue(
            "Enable -Dnexora.test.localCourses=true to run course persistence acceptance tests",
            java.lang.Boolean.getBoolean("nexora.test.localCourses"),
        )
        requireEnabled()
        runFlyway()
        openMigratorConnection().use { conn ->
            conn.createStatement().use { statement ->
                statement.executeQuery(
                    "SELECT to_regclass('nexora.courses'), to_regclass('nexora.course_trainers')",
                ).use { result ->
                    assertTrue(result.next())
                    assertTrue(
                        result.getString(1) != null && result.getString(2) != null,
                        "Apply the course migration before running course persistence acceptance tests",
                    )
                }
            }
        }

        withFixture { fixture ->
            val saved = UUID.randomUUID()
            val denied = UUID.randomUUID()
            val rolledBack = UUID.randomUUID()
            val courseIds = listOf(saved, denied, rolledBack)
            try {
                runtimePool().use { pool ->
                    val transactions = JdbcTransactionManager(pool)
                    runBlocking {
                        val trainer = fixture.trainerA
                        val repository = PostgresDraftCourseRepository(transactions)
                        assertTrue(repository.saveIfAuthorized(Course(saved, fixture.companyA, "Test draft"), trainer) { _, _, _ -> true })
                        assertEquals(1 to 1, courseRows(saved))

                        val editor = EditDraftCourse(PostgresDraftCourseEditor(transactions))
                        val updated = editor.execute(trainer, fixture.companyA, saved, "Updated draft")
                        assertEquals("Updated draft", updated.title)

                        val unassignedTrainer = fixture.memberA
                        openMigratorConnection().use { conn ->
                            conn.prepareStatement(
                                "UPDATE nexora.company_memberships SET role = 'trainer' WHERE company_id = ? AND user_id = ?",
                            ).use { statement ->
                                statement.setObject(1, fixture.companyA)
                                statement.setObject(2, unassignedTrainer.userId)
                                assertEquals(1, statement.executeUpdate())
                            }
                        }
                        val editDenied = assertFailsWith<ForbiddenOperationException> {
                            editor.execute(unassignedTrainer, fixture.companyA, saved, "Denied edit")
                        }
                        assertEquals("course_edit_forbidden", editDenied.code)
                        val updatedRows = transactions.inAuthenticatedTransaction(unassignedTrainer) { session ->
                            session.connection.prepareStatement(
                                "UPDATE nexora.courses SET title = 'Denied SQL edit' WHERE company_id = ? AND id = ?",
                            ).use { statement ->
                                statement.setObject(1, fixture.companyA)
                                statement.setObject(2, saved)
                                statement.executeUpdate()
                            }
                        }
                        assertEquals(0, updatedRows)
                        openMigratorConnection().use { conn ->
                            conn.prepareStatement("SELECT title FROM nexora.courses WHERE id = ?").use { statement ->
                                statement.setObject(1, saved)
                                statement.executeQuery().use { rows ->
                                    assertTrue(rows.next())
                                    assertEquals("Updated draft", rows.getString("title"))
                                }
                            }
                        }

                        assertFailsWith<ForbiddenOperationException> {
                            CreateDraftCourse(repository).execute(trainer, fixture.companyB, "Forbidden draft")
                        }

                        val isolationError = assertFailsWith<PSQLException> {
                            transactions.inAuthenticatedTransaction(trainer, readOnly = false) { session ->
                                insertDraft(session.connection, denied, fixture.companyB, trainer.userId)
                            }
                        }
                        assertEquals("42501", isolationError.sqlState)
                        assertEquals(0 to 0, courseRows(denied))

                        val duplicateError = assertFailsWith<PSQLException> {
                            transactions.inAuthenticatedTransaction(trainer, readOnly = false) { session ->
                                insertDraft(session.connection, rolledBack, fixture.companyA, trainer.userId)
                                assignTrainer(session.connection, rolledBack, fixture.companyA, trainer.userId)
                            }
                        }
                        assertEquals("23505", duplicateError.sqlState)
                        assertEquals(0 to 0, courseRows(rolledBack))
                    }
                }
            } finally {
                openMigratorConnection().use { conn ->
                    conn.prepareStatement("DELETE FROM nexora.course_trainers WHERE course_id = ?").use { statement ->
                        for (id in courseIds) {
                            statement.setObject(1, id)
                            statement.executeUpdate()
                        }
                    }
                    conn.prepareStatement("DELETE FROM nexora.courses WHERE id = ?").use { statement ->
                        for (id in courseIds) {
                            statement.setObject(1, id)
                            statement.executeUpdate()
                        }
                    }
                }
            }
        }
    }

    @Test
    fun `course publication persists and exposes only public catalog metadata`() {
        Assume.assumeTrue(
            "Enable -Dnexora.test.localCourses=true to run course publication acceptance tests",
            java.lang.Boolean.getBoolean("nexora.test.localCourses"),
        )
        requireEnabled()
        runFlyway()
        withFixture { fixture ->
            val courseId = UUID.randomUUID()
            try {
                runtimePool().use { pool ->
                    val transactions = JdbcTransactionManager(pool)
                    val management = PostgresCourseManagementRepository(transactions)
                    val catalog = PostgresPublicCourseCatalog(transactions)
                    val trainer = fixture.trainerA
                    runBlocking {
                        val drafts = PostgresDraftCourseRepository(transactions)
                        assertTrue(drafts.saveIfAuthorized(Course(courseId, fixture.companyA, "Catalog test"), trainer) { _, _, _ -> true })
                    }
                    val verifier = AccessTokenVerifier { token ->
                        when (token) {
                            "trainer" -> TokenVerificationResult.Valid(trainer)
                            "company-admin" -> TokenVerificationResult.Valid(fixture.adminA)
                            "foreign-admin" -> TokenVerificationResult.Valid(fixture.adminB)
                            else -> TokenVerificationResult.Invalid(TokenRejectionReason.INVALID_SIGNATURE)
                        }
                    }
                    testApplication {
                        application {
                            nexoraSaasModule(
                                AppConfig.fromEnv(emptyMap()), accessTokenVerifier = verifier,
                                manageDraftCourse = ManageDraftCourse(management),
                                changeCoursePublication = ChangeCoursePublication(management),
                                listPublicCourses = ListPublicCourses(catalog),
                                readCourseTaxonomy = catalog::taxonomy,
                            )
                        }
                        val coursePath = "/api/v1/companies/${fixture.companyA}/courses/$courseId"
                        val taxonomy = mapper.readTree(client.get("/api/v1/catalog/taxonomy").bodyAsText())
                        val category = taxonomy["categories"].first()["id"].asText()
                        val topic = taxonomy["topics"].first()["id"].asText()
                        val filtered = "/api/v1/catalog/courses?companyId=${fixture.companyA}&categoryId=$category" +
                            "&topicId=$topic&minPriceMinor=1000&maxPriceMinor=1300&currency=EUR&limit=1"
                        assertEquals(HttpStatusCode.Forbidden, client.put("$coursePath/primary-trainer/${trainer.userId}") {
                            bearerAuth("foreign-admin")
                        }.status)
                        assertEquals(HttpStatusCode.OK, client.put("$coursePath/classification") {
                            bearerAuth("trainer")
                            contentType(ContentType.Application.Json)
                            setBody("""{"categoryId":"$category","topicIds":["$topic"]}""")
                        }.status)
                        assertEquals(HttpStatusCode.Conflict, client.post("$coursePath/publish") {
                            bearerAuth("trainer")
                            contentType(ContentType.Application.Json)
                            setBody("""{"visibility":"public"}""")
                        }.status)
                        assertEquals(HttpStatusCode.OK, client.put("$coursePath/primary-trainer/${trainer.userId}") {
                            bearerAuth("company-admin")
                        }.status)
                        // V30: without a usable latest revision the same request is a 409 with an explicit code.
                        val withoutSyllabus = client.post("$coursePath/publish") {
                            bearerAuth("trainer")
                            contentType(ContentType.Application.Json)
                            setBody("""{"visibility":"public","priceMinor":1250,"currency":"EUR"}""")
                        }
                        assertEquals(HttpStatusCode.Conflict, withoutSyllabus.status)
                        assertEquals("course_revision_required",
                            mapper.readTree(withoutSyllabus.bodyAsText())["error"]["code"].asText())
                        LearningService(transactions, PostgresLearningRepository()).publishRevision(
                            trainer, fixture.companyA, courseId,
                            SyllabusDraft(listOf(ModuleDraft("Basics", listOf(LessonDraft("intro", "Introduction", LessonKind.TEXT))))),
                        )
                        assertEquals(HttpStatusCode.OK, client.post("$coursePath/publish") {
                            bearerAuth("trainer")
                            contentType(ContentType.Application.Json)
                            setBody("""{"visibility":"public","priceMinor":1250,"currency":"EUR"}""")
                        }.status)
                        val listed = mapper.readTree(client.get(filtered).bodyAsText())["items"].single()
                        assertEquals(courseId.toString(), listed["id"].asText())
                        assertEquals(1250, listed["priceMinor"].asInt())
                        assertFalse(listed.has("trainerIds"))
                        assertFalse(listed.has("createdBy"))
                        assertEquals(0, mapper.readTree(client.get("$filtered&offset=1").bodyAsText())["items"].size())
                        assertEquals(HttpStatusCode.OK, client.post("$coursePath/archive") { bearerAuth("trainer") }.status)
                        assertEquals(0, mapper.readTree(client.get(filtered).bodyAsText())["items"].size())
                    }
                }
            } finally {
                openMigratorConnection().use { conn ->
                    val statements = listOf(
                        "UPDATE nexora.courses SET status = 'archived', primary_trainer_id = NULL WHERE id = ?",
                        "DELETE FROM nexora.course_trainers WHERE course_id = ?",
                        "DELETE FROM nexora.revision_lessons WHERE revision_id IN (SELECT id FROM nexora.course_revisions WHERE course_id = ?)",
                        "DELETE FROM nexora.revision_modules WHERE revision_id IN (SELECT id FROM nexora.course_revisions WHERE course_id = ?)",
                        "DELETE FROM nexora.course_revisions WHERE course_id = ?",
                        "DELETE FROM nexora.courses WHERE id = ?",
                    )
                    for (sql in statements) {
                        conn.prepareStatement(sql).use { statement ->
                            statement.setObject(1, courseId)
                            statement.executeUpdate()
                        }
                    }
                }
            }
        }
    }

    @Test
    fun `published course recovers its primary trainer after concurrent assignments`() {
        withPublishedCourse { fixture, courseId, transactions ->
            val repository = PostgresCourseManagementRepository(transactions)
            val manage = ManageDraftCourse(repository)
            val publication = ChangeCoursePublication(repository)
            openMigratorConnection().use { conn ->
                conn.prepareStatement(
                    "UPDATE nexora.company_memberships SET role = 'trainer' WHERE company_id = ? AND user_id = ?",
                ).use { statement ->
                    statement.setObject(1, fixture.companyA)
                    statement.setObject(2, fixture.memberA.userId)
                    assertEquals(1, statement.executeUpdate())
                }
                conn.prepareStatement(
                    "UPDATE nexora.company_memberships SET status = 'suspended' WHERE company_id = ? AND user_id = ?",
                ).use { statement ->
                    statement.setObject(1, fixture.companyA)
                    statement.setObject(2, fixture.trainerA.userId)
                    assertEquals(1, statement.executeUpdate())
                }
            }

            val assign = DraftCourseChange.AssignTrainer(fixture.memberA.userId)
            val assignments = race(
                { manage.execute(fixture.adminA, fixture.companyA, courseId, assign) },
                { manage.execute(fixture.dualUser, fixture.companyA, courseId, assign) },
            )
            assertTrue(assignments.all { it.trainerIds == setOf(fixture.trainerA.userId, fixture.memberA.userId) })

            val replace = DraftCourseChange.SetPrimaryTrainer(fixture.memberA.userId)
            assertFailsWith<ForbiddenOperationException> {
                manage.execute(fixture.adminB, fixture.companyA, courseId, replace)
            }
            val replacement = manage.execute(fixture.adminA, fixture.companyA, courseId, replace)
            assertEquals(CourseStatus.PUBLISHED, replacement.course.status)
            assertEquals(fixture.memberA.userId, replacement.primaryTrainerId)

            assertFailsWith<ForbiddenOperationException> {
                publication.execute(fixture.trainerA, fixture.companyA, courseId, CoursePublicationChange.Archive)
            }
            val archived = publication.execute(
                fixture.memberA, fixture.companyA, courseId, CoursePublicationChange.Archive,
            )
            assertEquals(CourseStatus.ARCHIVED, archived.course.status)
            assertEquals(fixture.memberA.userId, archived.primaryTrainerId)
        }
    }

    @Test
    fun `parallel purchase requests reuse one order and confirm versus cancel grants at most once`() {
        withPublishedCourse { fixture, courseId, transactions ->
            val service = EnrollmentService(transactions, PostgresEnrollmentRepository())
            val buyer = fixture.memberA
            val starts = race(
                { service.startPurchase(buyer, courseId, "parallel-first") },
                { service.startPurchase(buyer, courseId, "parallel-second") },
            )
            val order = starts.single { !it.replayed }.order
            assertEquals(listOf(order.id, order.id), starts.map { it.order.id })
            assertEquals(1250L, order.priceMinor)
            assertEquals("EUR", order.currency.currencyCode)
            assertEquals(OrderStatus.PENDING, order.status)
            assertTrue(service.listMyEnrollments(buyer, PageRequest()).items.isEmpty())

            val outcomes = race(
                { runCatching { service.confirmOrder(buyer, order.id).order.status } },
                { runCatching { service.cancelOrder(buyer, order.id).status } },
            )
            val terminal = outcomes.single { it.isSuccess }.getOrThrow()
            val conflict = assertIs<DomainConflictException>(outcomes.single { it.isFailure }.exceptionOrNull())
            assertEquals("order_already_finalized", conflict.code)

            val enrollments = service.listMyEnrollments(buyer, PageRequest()).items
            if (terminal == OrderStatus.COMPLETED) {
                val enrollment = enrollments.single().enrollment
                assertEquals(order.id, enrollment.orderId)
                assertEquals(enrollment.id, service.confirmOrder(buyer, order.id).enrollment?.id)
            } else {
                assertEquals(OrderStatus.CANCELLED, terminal)
                assertTrue(enrollments.isEmpty())
                assertEquals(terminal, service.cancelOrder(buyer, order.id).status)
            }
            assertTrue(service.listMyEnrollments(fixture.outsider, PageRequest()).items.isEmpty())
        }
    }

    @Test
    fun `competing payments for the last invitation slot grant exactly one enrollment`() {
        withPublishedCourse { fixture, courseId, transactions ->
            val service = EnrollmentService(transactions, PostgresEnrollmentRepository())
            val issued = service.issueInvitation(
                fixture.adminA, courseId, IssueInvitationCommand(InvitationMode.SIMULATED_PURCHASE),
            )
            val first = fixture.memberA
            val second = fixture.outsider
            val firstOrder = assertIs<InvitationRedemptionResult.PaymentRequired>(
                service.redeemInvitation(first, issued.code),
            ).order
            val secondOrder = assertIs<InvitationRedemptionResult.PaymentRequired>(
                service.redeemInvitation(second, issued.code),
            ).order
            assertEquals(OrderStatus.PENDING, firstOrder.status)
            assertEquals(OrderStatus.PENDING, secondOrder.status)
            assertTrue(service.listMyEnrollments(first, PageRequest()).items.isEmpty())
            assertTrue(service.listMyEnrollments(second, PageRequest()).items.isEmpty())

            val confirmations = race(
                { service.confirmOrder(first, firstOrder.id) },
                { service.confirmOrder(second, secondOrder.id) },
            )
            val winner = confirmations.single { it.order.status == OrderStatus.COMPLETED }
            val loser = confirmations.single { it.order.status == OrderStatus.FAILED }
            assertEquals("invitation_exhausted", loser.order.failureReason)
            assertNull(loser.enrollment)
            val enrollments = service.listMyEnrollments(first, PageRequest()).items +
                service.listMyEnrollments(second, PageRequest()).items
            assertEquals(listOf(winner.enrollment), enrollments.map { it.enrollment })
            assertEquals(issued.invitation.id, enrollments.single().enrollment.invitationId)
            assertEquals(1, service.revokeInvitation(fixture.adminA, issued.invitation.id).uses)
        }
    }

    @Test
    fun `withdrawn learners lose access and can enroll again in PostgreSQL`() =
        withPublishedCourse(priceMinor = 0) { fixture, courseId, transactions ->
            val service = EnrollmentService(transactions, PostgresEnrollmentRepository())
            val first = service.enrollInFreeCourse(fixture.memberA, courseId).enrollment
            assertFailsWith<ResourceNotFoundException> { service.withdrawEnrollment(fixture.outsider, courseId) }
            service.withdrawEnrollment(fixture.memberA, courseId)
            assertTrue(service.listMyEnrollments(fixture.memberA, PageRequest()).items.isEmpty())
            assertFailsWith<ResourceNotFoundException> { service.withdrawEnrollment(fixture.memberA, courseId) }
            val again = service.enrollInFreeCourse(fixture.memberA, courseId)
            assertTrue(again.created)
            assertNotEquals(first.id, again.enrollment.id)
        }

    @Test
    fun `learners see the title of a private course only once enrolled`() =
        withPublishedCourse(priceMinor = 0, visibility = CourseVisibility.PRIVATE) { fixture, courseId, transactions ->
            val service = EnrollmentService(transactions, PostgresEnrollmentRepository())
            val issued = service.issueInvitation(fixture.adminA, courseId, IssueInvitationCommand(InvitationMode.COMPLIMENTARY))
            assertIs<InvitationRedemptionResult.Enrolled>(service.redeemInvitation(fixture.memberA, issued.code))
            assertEquals("Test draft", service.listMyEnrollments(fixture.memberA, PageRequest()).items.single().courseTitle)
            // Without an enrollment the function reveals nothing about the private course.
            val leaked = transactions.inAuthenticatedTransaction(fixture.outsider) { session ->
                session.connection.prepareStatement("SELECT nexora.enrolled_course_title(?)").use { statement ->
                    statement.setObject(1, courseId)
                    statement.executeQuery().use { rows -> rows.next(); rows.getString(1) }
                }
            }
            assertNull(leaked)
        }

    @Test
    fun `first learner access pins the revision and retains progress in PostgreSQL`() = withPublishedCourse(priceMinor = 0) { fixture, courseId, transactions ->
        val enrollments = EnrollmentService(transactions, PostgresEnrollmentRepository())
        val learning = LearningService(transactions, PostgresLearningRepository())
        val revision = learning.publishRevision(
            fixture.trainerA, fixture.companyA, courseId,
            SyllabusDraft(listOf(ModuleDraft("Inicio", listOf(
                LessonDraft("saludo", "Hola", LessonKind.TEXT, body = "Un saludo."),
                LessonDraft("variables", "Variables", LessonKind.TEXT, body = "Una variable.", prerequisiteKey = "saludo"),
            )))),
        )
        val learner = fixture.memberA
        val firstLesson = revision.modules.single().lessons.first()
        enrollments.enrollInFreeCourse(learner, courseId)

        assertEquals(revision.id, learning.openCourse(learner, courseId).revision.id)
        repeat(2) { assertEquals(50, learning.completeLesson(learner, courseId, firstLesson.id).percent) }
        assertEquals(50, learning.openCourse(learner, courseId).progress.percent)
        assertFailsWith<ResourceNotFoundException> { learning.openCourse(fixture.outsider, courseId) }
    }

    @Test
    fun `lesson PDFs follow the pinned revision and failed uploads stay invisible in PostgreSQL`() =
        withPublishedCourse(priceMinor = 0) { fixture, courseId, transactions ->
            val enrollments = EnrollmentService(transactions, PostgresEnrollmentRepository())
            val learning = LearningService(transactions, PostgresLearningRepository())
            val draft = SyllabusDraft(listOf(ModuleDraft("Materiales", listOf(LessonDraft("intro", "Introducción", LessonKind.TEXT)))))
            val first = learning.publishRevision(fixture.trainerA, fixture.companyA, courseId, draft)
            enrollments.enrollInFreeCourse(fixture.memberA, courseId)
            assertEquals(first.id, learning.openCourse(fixture.memberA, courseId).revision.id)
            val latest = learning.publishRevision(fixture.trainerA, fixture.companyA, courseId, draft)
            assertEquals(latest.id, learning.latestAuthorRevision(fixture.trainerA, fixture.companyA, courseId).id)
            assertFailsWith<ResourceNotFoundException> { learning.latestAuthorRevision(fixture.adminB, fixture.companyA, courseId) }
            val target = MediaTarget(MediaScope.LESSON, latest.modules.single().lessons.single().id)
            val bytes = "%PDF-1.7\nSynthetic storage fixture".toByteArray()
            val stored = mutableMapOf<UUID, ByteArray>()
            var available = true
            val storage = object : PrivateObjectStore {
                override suspend fun put(id: UUID, contentType: String, bytes: ByteArray) {
                    if (!available) throw MediaStorageUnavailableException()
                    stored[id] = bytes
                }

                override suspend fun sign(id: UUID, ttlSeconds: Int): URI {
                    assertEquals(60, ttlSeconds)
                    check(stored.containsKey(id))
                    return URI("https://media.example.test/$id")
                }
            }
            val media = PrivateMediaService(transactions, PostgresPrivateMediaRepository(), storage) { true }
            val uploaded = media.upload(fixture.trainerA, target, "application/pdf", bytes)
            assertTrue(bytes.contentEquals(stored.getValue(uploaded.id)))
            assertFailsWith<ResourceNotFoundException> { media.upload(fixture.adminB, target, "application/pdf", bytes) }
            assertFailsWith<ResourceNotFoundException> { media.download(fixture.memberA, uploaded.id) }
            assertFailsWith<ResourceNotFoundException> { media.download(fixture.adminB, uploaded.id) }
            enrollments.enrollInFreeCourse(fixture.outsider, courseId)
            assertEquals(latest.id, learning.openCourse(fixture.outsider, courseId).revision.id)
            assertEquals(listOf(uploaded), media.list(fixture.outsider, target))
            assertEquals("media.example.test", media.download(fixture.outsider, uploaded.id).host)
            available = false
            assertFailsWith<MediaStorageUnavailableException> { media.upload(fixture.trainerA, target, "application/pdf", bytes) }
            assertEquals(listOf(uploaded), media.list(fixture.trainerA, target))
            assertEquals(listOf(uploaded), media.list(fixture.outsider, target))
        }

    @Test
    fun `real PostgreSQL opens one tutor conversation and isolates participants`() = withPublishedCourse(priceMinor = 0) { fixture, courseId, transactions ->
        val enrollments = EnrollmentService(transactions, PostgresEnrollmentRepository())
        val chat = TutorChatService(transactions, PostgresTutorChatRepository())
        val learner = fixture.memberA
        val tutor = fixture.trainerA
        enrollments.enrollInFreeCourse(learner, courseId)
        val results = race({ chat.openConversation(learner, courseId, tutor.userId) }, { chat.openConversation(learner, courseId, null) })
        assertEquals(1, results.count { it.created })
        val conversation = results.first().conversation
        assertTrue(results.all { it.conversation == conversation })
        assertEquals(1, chat.listConversations(learner).size)
        assertEquals(1, chat.listConversations(tutor).size)
        assertTrue(chat.listConversations(fixture.adminB).isEmpty())
        assertFailsWith<ResourceNotFoundException> { chat.messages(fixture.adminB, conversation.id, 0, 10) }
        assertFailsWith<ResourceNotFoundException> { chat.messages(fixture.outsider, conversation.id, 0, 10) }
        val message = chat.send(learner, conversation.id, "Mensaje de prueba")
        assertEquals(1, message.seq)
        assertEquals(listOf(message), chat.messages(tutor, conversation.id, 0, 10).messages)
        chat.markRead(tutor, conversation.id, 1)
        assertEquals(0, chat.listConversations(tutor).single().unread)
    }

    @Test
    fun `company admin creates, edits, reloads the syllabus and publishes with app_runtime policies`() {
        Assume.assumeTrue(
            "Enable -Dnexora.test.localCourses=true to run course authoring tests",
            java.lang.Boolean.getBoolean("nexora.test.localCourses"),
        )
        requireEnabled()
        runFlyway()
        withFixture { fixture ->
            lateinit var courseId: UUID
            try {
                runtimePool().use { pool ->
                    val transactions = JdbcTransactionManager(pool)
                    val learning = LearningService(transactions, PostgresLearningRepository())
                    val publication = ChangeCoursePublication(PostgresCourseManagementRepository(transactions))
                    val editor = EditDraftCourse(PostgresDraftCourseEditor(transactions))
                    val syllabus = SyllabusDraft(listOf(ModuleDraft("Fundamentos", listOf(
                        LessonDraft("intro", "Introducción", LessonKind.TEXT, "Texto"),
                        LessonDraft("principios", "Principios", LessonKind.TEXT, "Texto", prerequisiteKey = "intro"),
                    ))))
                    runBlocking {
                        // 1. Draft created by the organizer: no trainer assignment, so no tutor role.
                        courseId = CreateDraftCourse(PostgresDraftCourseRepository(transactions))
                            .execute(fixture.adminA, fixture.companyA, "Curso del organizador").id
                        openMigratorConnection().use { conn ->
                            conn.prepareStatement("SELECT count(*) FROM nexora.course_trainers WHERE course_id = ?").use { st ->
                                st.setObject(1, courseId)
                                st.executeQuery().use { rows -> assertTrue(rows.next()); assertEquals(0, rows.getInt(1)) }
                            }
                        }
                        assertFailsWith<ForbiddenOperationException> {
                            CreateDraftCourse(PostgresDraftCourseRepository(transactions))
                                .execute(fixture.adminB, fixture.companyA, "Intruso")
                        }

                        // 2. Title: organizer of A yes, organizer of B and a client no.
                        assertEquals("Fundamentos del organizador",
                            editor.execute(fixture.adminA, fixture.companyA, courseId, "Fundamentos del organizador").title)
                        assertFailsWith<ForbiddenOperationException> {
                            editor.execute(fixture.adminB, fixture.companyA, courseId, "Intruso")
                        }
                        assertFailsWith<ForbiddenOperationException> {
                            editor.execute(fixture.memberA, fixture.companyA, courseId, "Intruso")
                        }

                        // 3. Save and reload the syllabus as the organizer (RLS read and write).
                        val saved = learning.publishRevision(fixture.adminA, fixture.companyA, courseId, syllabus)
                        val reloaded = learning.latestAuthorRevision(fixture.adminA, fixture.companyA, courseId)
                        assertEquals(saved.id, reloaded.id)
                        assertEquals(2, reloaded.modules.single().lessons.size)
                        assertFailsWith<ResourceNotFoundException> {
                            learning.latestAuthorRevision(fixture.adminB, fixture.companyA, courseId)
                        }
                        assertFailsWith<ResourceNotFoundException> {
                            learning.publishRevision(fixture.adminB, fixture.companyA, courseId, syllabus)
                        }
                    }

                    // 4. An empty latest revision blocks publication even if an older one has lessons.
                    openMigratorConnection().use { conn ->
                        conn.prepareStatement(
                            "INSERT INTO nexora.course_revisions (id, course_id, number, published_by) VALUES (?, ?, 2, ?)",
                        ).use { st ->
                            st.setObject(1, UUID.randomUUID())
                            st.setObject(2, courseId)
                            st.setObject(3, fixture.adminA.userId)
                            assertEquals(1, st.executeUpdate())
                        }
                    }
                    runBlocking {
                        val publish = CoursePublicationChange.Publish(CourseVisibility.PUBLIC)
                        val empty = assertFailsWith<DomainConflictException> {
                            publication.execute(fixture.adminA, fixture.companyA, courseId, publish)
                        }
                        assertEquals("course_revision_required", empty.code)

                        // 5. A usable latest revision: the organizer of A publishes without a primary trainer.
                        learning.publishRevision(fixture.adminA, fixture.companyA, courseId, syllabus)
                        assertFailsWith<ForbiddenOperationException> {
                            publication.execute(fixture.adminB, fixture.companyA, courseId, publish)
                        }
                        assertFailsWith<ForbiddenOperationException> {
                            publication.execute(fixture.memberA, fixture.companyA, courseId, publish)
                        }
                        val published = publication.execute(fixture.adminA, fixture.companyA, courseId, publish)
                        assertEquals(CourseStatus.PUBLISHED, published.course.status)
                        assertEquals(null, published.primaryTrainerId)
                        assertTrue(PostgresPublicCourseCatalog(transactions)
                            .list(CatalogFilters(companyId = fixture.companyA), PageRequest()).items.any { it.id == courseId })

                        // 6. The client enrolls and reads the latest revision; the organizer archives.
                        EnrollmentService(transactions, PostgresEnrollmentRepository()).enrollInFreeCourse(fixture.memberA, courseId)
                        assertEquals(3, learning.openCourse(fixture.memberA, courseId).revision.number)
                        val archived = publication.execute(fixture.adminA, fixture.companyA, courseId, CoursePublicationChange.Archive)
                        assertEquals(CourseStatus.ARCHIVED, archived.course.status)
                    }
                }
            } finally {
                openMigratorConnection().use { conn ->
                    for (sql in listOf(
                        "DELETE FROM nexora.enrollment_revisions WHERE course_id = ?",
                        "DELETE FROM nexora.enrollments WHERE course_id = ?",
                        "DELETE FROM nexora.revision_lessons WHERE revision_id IN (SELECT id FROM nexora.course_revisions WHERE course_id = ?)",
                        "DELETE FROM nexora.revision_modules WHERE revision_id IN (SELECT id FROM nexora.course_revisions WHERE course_id = ?)",
                        "DELETE FROM nexora.course_revisions WHERE course_id = ?",
                        "DELETE FROM nexora.course_trainers WHERE course_id = ?",
                        "DELETE FROM nexora.courses WHERE id = ?",
                    )) conn.prepareStatement(sql).use { st ->
                        st.setObject(1, courseId)
                        st.executeUpdate()
                    }
                }
            }
        }
    }

    @Test
    fun `course administration scopes staff and audits global lifecycle changes`() =
        withPublishedCourse(publish = false) { fixture, courseId, transactions ->
            val otherCourse = UUID.randomUUID()
            openMigratorConnection().use { conn ->
                conn.prepareStatement("INSERT INTO nexora.courses (id, company_id, created_by, title, status) VALUES (?, ?, ?, 'Other company draft', 'draft')").use { statement ->
                    statement.setObject(1, otherCourse)
                    statement.setObject(2, fixture.companyB)
                    statement.setObject(3, fixture.adminB.userId)
                    statement.executeUpdate()
                }
            }
            try {
                checkCourseAdministration(fixture, courseId, otherCourse, transactions)
            } finally {
                openMigratorConnection().use { conn ->
                    conn.prepareStatement("DELETE FROM nexora.courses WHERE id = ?").use { statement ->
                        statement.setObject(1, otherCourse)
                        statement.executeUpdate()
                    }
                }
            }
        }

    private suspend fun checkCourseAdministration(
        fixture: TenantFixture, courseId: UUID, otherCourse: UUID, transactions: JdbcTransactionManager,
    ) {
        val staff = PostgresStaffCourseAdministration(transactions)
        val filter = CourseAdminFilter(null, null)
        val page = PageRequest()
        val admin = staff.list(fixture.adminA, filter, page).items.single()
        assertEquals(courseId, admin.id)
        assertTrue(admin.actions.assignTrainers)
        // V30: the company admin edits and publishes the company's drafts directly.
        assertTrue(admin.actions.editTitle)
        assertTrue(admin.actions.publish)
        assertTrue(admin.actions.publishRevision)
        val trainer = staff.list(fixture.trainerA, filter, page).items.single()
        assertTrue(trainer.actions.editTitle)
        assertTrue(trainer.actions.publish)
        assertFalse(trainer.actions.assignTrainers)
        assertEquals(otherCourse, staff.list(fixture.adminB, filter, page).items.single().id)
        assertTrue(staff.list(fixture.memberA, filter, page).items.isEmpty())
        assertTrue(staff.hasStaffAccess(fixture.adminA))
        assertTrue(staff.hasStaffAccess(fixture.trainerA))
        assertFalse(staff.hasStaffAccess(fixture.memberA))
        assertTrue(staff.list(fixture.trainerA, CourseAdminFilter(fixture.companyB, null), page).items.isEmpty())
        assertEquals(fixture.trainerA.userId, staff.listTrainers(fixture.adminA, fixture.companyA, page).items.single().id)
        assertFailsWith<ResourceNotFoundException> { staff.listTrainers(fixture.adminB, fixture.companyA, page) }

        val now = Instant.now()
        val platformActor = GlobalAdminPrincipal(fixture.outsider.userId, fixture.outsider.issuer,
            UUID.randomUUID(), "aal2", "totp", now, now)
        val password = requireNotNull(System.getenv("NEXORA_PLATFORM_PASSWORD"))
        PostgresPlatformPool.create(PlatformDatabaseConfig(jdbcUrl, "app_platform", password)).use { pool ->
            val platform = PostgresPlatformCompanyRepository(pool)
            openMigratorConnection().use { conn ->
                conn.prepareStatement("UPDATE nexora.courses SET title = title || ? WHERE id IN (?, ?)").use { statement ->
                    statement.setString(1, " $courseId")
                    statement.setObject(2, courseId)
                    statement.setObject(3, otherCourse)
                    statement.executeUpdate()
                }
            }
            val search = CourseAdminFilter(null, courseId.toString())
            val firstPage = platform.listGlobal(platformActor, search, PageRequest(limit = 1, offset = 0))
            val secondPage = platform.listGlobal(platformActor, search, PageRequest(limit = 1, offset = 1))
            assertTrue(firstPage.hasMore)
            assertFalse(secondPage.hasMore)
            assertEquals(setOf(courseId, otherCourse), (firstPage.items + secondPage.items).map { it.id }.toSet())
            assertEquals(otherCourse, platform.listGlobal(platformActor, CourseAdminFilter(fixture.companyB, null), page).items.single().id)
            val company = CourseAdminFilter(fixture.companyA, "test draft")
            val global = platform.listGlobal(platformActor, company, page).items.single()
            assertEquals(courseId, global.id)
            assertTrue(global.actions.editTitle)
            assertTrue(global.actions.classify)
            assertTrue(global.actions.publishRevision)
            assertFalse(global.actions.assignTrainers)
            assertFailsWith<ResourceNotFoundException> {
                platform.changeGlobal(platformActor, fixture.companyB, courseId, PlatformCourseChange.Rename("Wrong company"), null)
            }
            platform.changeGlobal(platformActor, fixture.companyA, courseId, PlatformCourseChange.Rename("Renamed"), "req-course-1")
            val category = openMigratorConnection().use { conn ->
                conn.prepareStatement("SELECT id FROM nexora.course_categories ORDER BY id LIMIT 1").use { statement ->
                    statement.executeQuery().use { rows -> assertTrue(rows.next()); rows.getObject(1, UUID::class.java) }
                }
            }
            platform.changeGlobal(platformActor, fixture.companyA, courseId,
                PlatformCourseChange.Classify(DraftCourseChange.Classify(category, emptySet())), "req-course-classify")
            val revision = buildModules(SyllabusDraft(listOf(ModuleDraft("Basics", listOf(
                LessonDraft("intro", "Introduction", LessonKind.TEXT),
                LessonDraft("quiz", "Quiz", LessonKind.EXERCISE, prerequisiteKey = "intro", exercise = ExerciseDraft(
                    2, 60, listOf(QuestionDraft("Choose one", listOf("First", "Second"), 1)),
                )),
            )))))
            // V30: the global publication follows the same syllabus rule and keeps the reason.
            val withoutSyllabus = assertFailsWith<DomainConflictException> {
                platform.changeGlobal(platformActor, fixture.companyA, courseId,
                    PlatformCourseChange.Publish(CoursePublicationChange.Publish(CourseVisibility.PUBLIC)), null)
            }
            assertEquals("course_revision_required", withoutSyllabus.code)
            platform.changeGlobal(platformActor, fixture.companyA, courseId, PlatformCourseChange.Revise(revision), "req-course-revise")
            val storedRevision = platform.readRevision(platformActor, fixture.companyA, courseId, 1)
            assertEquals(revision, storedRevision.modules)
            assertEquals(platformActor.userId, storedRevision.publishedBy)
            assertEquals(storedRevision, platform.readRevision(platformActor, fixture.companyA, courseId, null))
            assertFailsWith<ResourceNotFoundException> {
                platform.readRevision(platformActor, fixture.companyB, courseId, 1)
            }
            platform.changeGlobal(platformActor, fixture.companyA, courseId,
                PlatformCourseChange.Publish(CoursePublicationChange.Publish(CourseVisibility.PUBLIC)), "req-course-2")
            val catalog = PostgresPublicCourseCatalog(transactions)
            val catalogFilter = CatalogFilters(companyId = fixture.companyA)
            assertTrue(catalog.list(catalogFilter, page).items.any { it.id == courseId })
            val enrollment = EnrollmentService(transactions, PostgresEnrollmentRepository())
            val learning = LearningService(transactions, PostgresLearningRepository())
            enrollment.enrollInFreeCourse(fixture.memberA, courseId)
            val opened = learning.openCourse(fixture.memberA, courseId)
            // V31: the global admin moderates published courses (rename) ...
            val published = platform.listGlobal(platformActor, CourseAdminFilter(fixture.companyA, null), page).items.single { it.id == courseId }
            assertTrue(published.actions.editTitle)
            assertTrue(published.actions.archive)
            platform.changeGlobal(platformActor, fixture.companyA, courseId, PlatformCourseChange.Rename("Renamed live"), "req-course-live")
            // ... and archives it even with a suspended company and no active primary trainer.
            fun companyStatus(status: String) = openMigratorConnection().use { conn ->
                conn.prepareStatement("UPDATE nexora.companies SET status = ? WHERE id = ?").use { statement ->
                    statement.setString(1, status)
                    statement.setObject(2, fixture.companyA)
                    statement.executeUpdate()
                }
            }
            openMigratorConnection().use { conn ->
                conn.prepareStatement("UPDATE nexora.courses SET primary_trainer_id = NULL WHERE id = ?").use { statement ->
                    statement.setObject(1, courseId)
                    statement.executeUpdate()
                }
            }
            companyStatus("suspended")
            try {
                val suspended = platform.listGlobal(platformActor, CourseAdminFilter(fixture.companyA, null), page).items.single { it.id == courseId }
                assertEquals("suspended", suspended.companyStatus)
                assertFalse(suspended.primaryTrainerActive)
                assertTrue(suspended.actions.archive)
                assertFalse(suspended.actions.editTitle)
                assertFalse(suspended.actions.publishRevision)
                assertFailsWith<ResourceNotFoundException> {
                    platform.changeGlobal(platformActor, fixture.companyA, courseId, PlatformCourseChange.Rename("Invalid"), null)
                }
                platform.changeGlobal(platformActor, fixture.companyA, courseId, PlatformCourseChange.Archive, "req-course-3")
                assertEquals("archived", platform.listGlobal(platformActor,
                    CourseAdminFilter(fixture.companyA, null), page).items.single { it.id == courseId }.status)
            } finally {
                companyStatus("active")
            }
            assertTrue(catalog.list(catalogFilter, page).items.none { it.id == courseId })
            assertEquals(courseId, enrollment.listMyEnrollments(fixture.memberA, page).items.single().enrollment.courseId)
            val archived = learning.openCourse(fixture.memberA, courseId)
            assertEquals(opened.revision.id, archived.revision.id)
            assertFalse(archived.canProgress)
            assertFailsWith<DomainConflictException> {
                learning.completeLesson(fixture.memberA, courseId, opened.revision.modules.single().lessons.first().id)
            }
            val updated = staff.list(fixture.adminA, filter, page).items.single()
            assertEquals("Renamed live", updated.title)
            assertEquals("archived", updated.status)
            assertEquals(category, updated.categoryId)
            openMigratorConnection().use { conn ->
                conn.prepareStatement("SELECT count(*) FROM nexora.audit_events WHERE actor_user_id = ? AND target_id = ? AND action LIKE 'platform.course.%'").use { statement ->
                    statement.setObject(1, platformActor.userId)
                    statement.setString(2, courseId.toString())
                    statement.executeQuery().use { rows -> assertTrue(rows.next()); assertEquals(6, rows.getInt(1)) }
                }
                conn.prepareStatement("""SELECT r.published_by, r.number, l.prerequisite_key, l.exercise->'questions'->0->>'correctOption'
                    FROM nexora.course_revisions r JOIN nexora.revision_lessons l ON l.revision_id = r.id
                    WHERE r.course_id = ? AND l.activity_key = 'quiz'""").use { statement ->
                    statement.setObject(1, courseId)
                    statement.executeQuery().use { rows ->
                        assertTrue(rows.next())
                        assertEquals(platformActor.userId, rows.getObject(1, UUID::class.java))
                        assertEquals(1, rows.getInt(2))
                        assertEquals("intro", rows.getString(3))
                        assertEquals("1", rows.getString(4))
                    }
                }
            }
        }
    }

    private fun withPublishedCourse(
        priceMinor: Long = 1250,
        publish: Boolean = true,
        visibility: CourseVisibility = CourseVisibility.PUBLIC,
        block: suspend (TenantFixture, UUID, JdbcTransactionManager) -> Unit,
    ) {
        Assume.assumeTrue(
            "Enable -Dnexora.test.localCourses=true to run course and enrollment persistence tests",
            java.lang.Boolean.getBoolean("nexora.test.localCourses"),
        )
        requireEnabled()
        runFlyway()
        withFixture { fixture ->
            val courseId = UUID.randomUUID()
            try {
                runtimePool().use { pool ->
                    val transactions = JdbcTransactionManager(pool)
                    val repository = PostgresCourseManagementRepository(transactions)
                    runBlocking {
                        openMigratorConnection().use { conn ->
                            conn.autoCommit = false
                            conn.prepareStatement("SELECT set_config('app.user_id', ?, true)").use { statement ->
                                statement.setString(1, fixture.trainerA.userId.toString())
                                statement.execute()
                            }
                            insertDraft(conn, courseId, fixture.companyA, fixture.trainerA.userId)
                            conn.commit()
                        }
                        ManageDraftCourse(repository).execute(
                            fixture.adminA, fixture.companyA, courseId,
                            DraftCourseChange.SetPrimaryTrainer(fixture.trainerA.userId),
                        )
                        if (publish) {
                            // V30: publication requires a usable latest revision.
                            LearningService(transactions, PostgresLearningRepository()).publishRevision(
                                fixture.trainerA, fixture.companyA, courseId,
                                SyllabusDraft(listOf(ModuleDraft("Inicio", listOf(LessonDraft("setup", "Preparación", LessonKind.TEXT, "Texto"))))),
                            )
                            ChangeCoursePublication(repository).execute(
                                fixture.trainerA, fixture.companyA, courseId,
                                CoursePublicationChange.Publish(visibility, priceMinor = priceMinor),
                            )
                        }
                        block(fixture, courseId, transactions)
                    }
                }
            } finally {
                openMigratorConnection().use { conn ->
                    val statements = listOf(
                        "DELETE FROM nexora.private_media WHERE course_id = ?",
                        """DELETE FROM nexora.lesson_completions WHERE enrollment_id IN
                            (SELECT id FROM nexora.enrollments WHERE course_id = ?)""",
                        "DELETE FROM nexora.enrollment_revisions WHERE course_id = ?",
                        """DELETE FROM nexora.tutor_conversation_reads WHERE conversation_id IN
                            (SELECT id FROM nexora.tutor_conversations WHERE course_id = ?)""",
                        """DELETE FROM nexora.tutor_messages WHERE conversation_id IN
                            (SELECT id FROM nexora.tutor_conversations WHERE course_id = ?)""",
                        "DELETE FROM nexora.tutor_conversations WHERE course_id = ?",
                        "DELETE FROM nexora.enrollments WHERE course_id = ?",
                        """DELETE FROM nexora.revision_lessons WHERE revision_id IN
                            (SELECT id FROM nexora.course_revisions WHERE course_id = ?)""",
                        """DELETE FROM nexora.revision_modules WHERE revision_id IN
                            (SELECT id FROM nexora.course_revisions WHERE course_id = ?)""",
                        "DELETE FROM nexora.course_revisions WHERE course_id = ?",
                        "DELETE FROM nexora.simulated_orders WHERE course_id = ?",
                        """DELETE FROM nexora.course_invitation_redemptions
                            WHERE invitation_id IN (SELECT id FROM nexora.course_invitations WHERE course_id = ?)""",
                        "DELETE FROM nexora.course_invitations WHERE course_id = ?",
                        "UPDATE nexora.courses SET status = 'archived', primary_trainer_id = NULL WHERE id = ?",
                        "DELETE FROM nexora.course_trainers WHERE course_id = ?",
                        "DELETE FROM nexora.courses WHERE id = ?",
                    )
                    for (sql in statements) {
                        conn.prepareStatement(sql).use { statement ->
                            statement.setObject(1, courseId)
                            statement.executeUpdate()
                        }
                    }
                }
            }
        }
    }

    private suspend fun <T> race(first: suspend () -> T, second: suspend () -> T): List<T> = coroutineScope {
        val start = CyclicBarrier(2)
        listOf(first, second).map { operation ->
            async(Dispatchers.IO) {
                start.await(5, TimeUnit.SECONDS)
                operation()
            }
        }.awaitAll()
    }

    private fun insertDraft(conn: Connection, courseId: UUID, companyId: UUID, trainerId: UUID) {
        conn.prepareStatement(
            "INSERT INTO nexora.courses (id, company_id, title, status) VALUES (?, ?, 'Test draft', 'draft')",
        ).use { statement ->
            statement.setObject(1, courseId)
            statement.setObject(2, companyId)
            assertEquals(1, statement.executeUpdate())
        }
        assignTrainer(conn, courseId, companyId, trainerId)
    }

    private fun assignTrainer(conn: Connection, courseId: UUID, companyId: UUID, trainerId: UUID) {
        conn.prepareStatement(
            "INSERT INTO nexora.course_trainers (course_id, company_id, user_id) VALUES (?, ?, ?)",
        ).use { statement ->
            statement.setObject(1, courseId)
            statement.setObject(2, companyId)
            statement.setObject(3, trainerId)
            assertEquals(1, statement.executeUpdate())
        }
    }

    private fun courseRows(id: UUID): Pair<Int, Int> = openMigratorConnection().use { conn ->
        conn.prepareStatement(
            """
            SELECT (SELECT count(*) FROM nexora.courses WHERE id = ?),
                   (SELECT count(*) FROM nexora.course_trainers WHERE course_id = ?)
            """.trimIndent(),
        ).use { statement ->
            statement.setObject(1, id)
            statement.setObject(2, id)
            statement.executeQuery().use { result ->
                assertTrue(result.next())
                result.getInt(1) to result.getInt(2)
            }
        }
    }

    @Test
    fun `T03 read isolation enforces symmetric A-B boundaries, role scoping, and denies inactive or anonymous access`() {
        requireEnabled()
        runFlyway()

        withFixture { f ->
            runtimePool(maxPoolSize = 1).use { pool ->
                val tx = JdbcTransactionManager(pool)

                fun visibleProfileIds(actor: AuthenticatedPrincipal?): Set<UUID> = runBlocking {
                    val query: (Connection) -> Set<UUID> = { conn ->
                        conn.createStatement().use { st ->
                            st.executeQuery("SELECT id FROM nexora.profiles").use { rs ->
                                buildSet { while (rs.next()) add(UUID.fromString(rs.getString(1))) }
                            }
                        }
                    }
                    if (actor != null) tx.inAuthenticatedTransaction(actor, readOnly = true) { query(it.connection) }
                    else tx.inInfrastructureTransaction(readOnly = true) { query(it.connection) }
                }

                fun visibleCompanyIds(actor: AuthenticatedPrincipal?): Set<UUID> = runBlocking {
                    val query: (Connection) -> Set<UUID> = { conn ->
                        conn.createStatement().use { st ->
                            st.executeQuery("SELECT id FROM nexora.companies").use { rs ->
                                buildSet { while (rs.next()) add(UUID.fromString(rs.getString(1))) }
                            }
                        }
                    }
                    if (actor != null) tx.inAuthenticatedTransaction(actor, readOnly = true) { query(it.connection) }
                    else tx.inInfrastructureTransaction(readOnly = true) { query(it.connection) }
                }

                fun visibleMemberships(actor: AuthenticatedPrincipal?): Set<Pair<UUID, UUID>> = runBlocking {
                    val query: (Connection) -> Set<Pair<UUID, UUID>> = { conn ->
                        conn.createStatement().use { st ->
                            st.executeQuery("SELECT company_id, user_id FROM nexora.company_memberships").use { rs ->
                                buildSet {
                                    while (rs.next()) {
                                        add(UUID.fromString(rs.getString(1)) to UUID.fromString(rs.getString(2)))
                                    }
                                }
                            }
                        }
                    }
                    if (actor != null) tx.inAuthenticatedTransaction(actor, readOnly = true) { query(it.connection) }
                    else tx.inInfrastructureTransaction(readOnly = true) { query(it.connection) }
                }

                // 1. No identity -> zero rows across all 3 tables
                assertEquals(emptySet(), visibleProfileIds(null))
                assertEquals(emptySet(), visibleCompanyIds(null))
                assertEquals(emptySet(), visibleMemberships(null))

                // 2. Admin A sees own profile, ONLY Company A, and ALL 6 memberships of Company A (0 from B)
                assertEquals(setOf(f.adminA.userId), visibleProfileIds(f.adminA))
                assertEquals(setOf(f.companyA), visibleCompanyIds(f.adminA))
                val adminAMembers = visibleMemberships(f.adminA)
                assertEquals(6, adminAMembers.size)
                assertTrue(adminAMembers.all { it.first == f.companyA })

                // 3. Admin B sees own profile, ONLY Company B, and ALL 2 memberships of Company B (0 from A)
                assertEquals(setOf(f.adminB.userId), visibleProfileIds(f.adminB))
                assertEquals(setOf(f.companyB), visibleCompanyIds(f.adminB))
                assertEquals(
                    setOf(f.companyB to f.adminB.userId, f.companyB to f.dualUser.userId),
                    visibleMemberships(f.adminB),
                )

                // 4. Trainer A and Member A see ONLY Company A and ONLY their own active membership
                assertEquals(setOf(f.companyA), visibleCompanyIds(f.trainerA))
                assertEquals(setOf(f.companyA to f.trainerA.userId), visibleMemberships(f.trainerA))
                assertEquals(setOf(f.companyA), visibleCompanyIds(f.memberA))
                assertEquals(setOf(f.companyA to f.memberA.userId), visibleMemberships(f.memberA))

                // 5. Dual user (company_admin in A, member in B) sees both companies, ALL of A's memberships,
                //    and ONLY own membership in B (admin privilege in A NEVER leaks to B)
                assertEquals(setOf(f.companyA, f.companyB), visibleCompanyIds(f.dualUser))
                val dualMembers = visibleMemberships(f.dualUser)
                assertEquals(6, dualMembers.count { it.first == f.companyA })
                assertEquals(setOf(f.companyB to f.dualUser.userId), dualMembers.filter { it.first == f.companyB }.toSet())

                // 6. Outsider, invited, suspended, and suspended-company user see ZERO companies and ZERO memberships
                for (restrictedActor in listOf(f.outsider, f.invitedA, f.suspendedA, f.adminSuspendedCo)) {
                    assertEquals(setOf(restrictedActor.userId), visibleProfileIds(restrictedActor))
                    assertEquals(emptySet(), visibleCompanyIds(restrictedActor))
                    assertEquals(emptySet(), visibleMemberships(restrictedActor))
                }
            }
        }
    }

    @Test
    fun `T04 T05 T06 write isolation prevents cross-tenant mutations, self-elevation, and unauthorized company creation`() {
        requireEnabled()
        runFlyway()

        withFixture { f ->
            runtimePool(maxPoolSize = 1).use { pool ->
                val tx = JdbcTransactionManager(pool)

                runBlocking {
                    // 1. Profile: own display_name update succeeds; other profile = 0 rows (RLS); id update & DELETE = 42501 (GRANT)
                    val ownProfileUpdated = tx.inAuthenticatedTransaction(f.memberA) { session ->
                        session.connection.prepareStatement(
                            "UPDATE nexora.profiles SET display_name = 'Member A Updated', updated_at = now() WHERE id = ?::uuid",
                        ).use { ps ->
                            ps.setString(1, f.memberA.userId.toString())
                            ps.executeUpdate()
                        }
                    }
                    assertEquals(1, ownProfileUpdated)

                    val otherProfileUpdated = tx.inAuthenticatedTransaction(f.memberA) { session ->
                        session.connection.prepareStatement(
                            "UPDATE nexora.profiles SET display_name = 'Hacked' WHERE id = ?::uuid",
                        ).use { ps ->
                            ps.setString(1, f.adminB.userId.toString())
                            ps.executeUpdate()
                        }
                    }
                    assertEquals(0, otherProfileUpdated, "Cross-user profile UPDATE must affect 0 rows via RLS")

                    val idTamperErr = assertFailsWith<PSQLException> {
                        tx.inAuthenticatedTransaction(f.memberA) { session ->
                            session.connection.prepareStatement("UPDATE nexora.profiles SET id = ?::uuid WHERE id = ?::uuid").use { ps ->
                                ps.setString(1, UUID.randomUUID().toString())
                                ps.setString(2, f.memberA.userId.toString())
                                ps.executeUpdate()
                            }
                        }
                    }
                    assertEquals("42501", idTamperErr.sqlState)

                    val profileDeleteErr = assertFailsWith<PSQLException> {
                        tx.inAuthenticatedTransaction(f.memberA) { session ->
                            session.connection.createStatement().use { it.executeUpdate("DELETE FROM nexora.profiles") }
                        }
                    }
                    assertEquals("42501", profileDeleteErr.sqlState)

                    // 2. Companies: app_runtime CANNOT INSERT (T06 GRANT 42501), CANNOT DELETE (GRANT 42501),
                    //    CANNOT modify slug/status (column GRANT 42501)
                    val createCompanyErr = assertFailsWith<PSQLException> {
                        tx.inAuthenticatedTransaction(f.adminA) { session ->
                            session.connection.createStatement().use {
                                it.executeUpdate("INSERT INTO nexora.companies (slug, name) VALUES ('rogue-co', 'Rogue')")
                            }
                        }
                    }
                    assertEquals("42501", createCompanyErr.sqlState)

                    val statusTamperErr = assertFailsWith<PSQLException> {
                        tx.inAuthenticatedTransaction(f.adminA) { session ->
                            session.connection.prepareStatement("UPDATE nexora.companies SET status = 'suspended' WHERE id = ?::uuid").use { ps ->
                                ps.setString(1, f.companyA.toString())
                                ps.executeUpdate()
                            }
                        }
                    }
                    assertEquals("42501", statusTamperErr.sqlState)

                    // Admin A CAN update Company A name; CANNOT update Company B (0 rows via RLS)
                    val renameA = tx.inAuthenticatedTransaction(f.adminA) { session ->
                        session.connection.prepareStatement("UPDATE nexora.companies SET name = 'Company A Renamed', updated_at = now() WHERE id = ?::uuid").use { ps ->
                            ps.setString(1, f.companyA.toString())
                            ps.executeUpdate()
                        }
                    }
                    assertEquals(1, renameA)

                    val adminARenameB = tx.inAuthenticatedTransaction(f.adminA) { session ->
                        session.connection.prepareStatement("UPDATE nexora.companies SET name = 'Hacked B' WHERE id = ?::uuid").use { ps ->
                            ps.setString(1, f.companyB.toString())
                            ps.executeUpdate()
                        }
                    }
                    assertEquals(0, adminARenameB)

                    // Dual user (admin in A, member in B) CAN rename A, CANNOT rename B (T05)
                    val dualRenameA = tx.inAuthenticatedTransaction(f.dualUser) { session ->
                        session.connection.prepareStatement("UPDATE nexora.companies SET name = 'Company A Dual' WHERE id = ?::uuid").use { ps ->
                            ps.setString(1, f.companyA.toString())
                            ps.executeUpdate()
                        }
                    }
                    assertEquals(1, dualRenameA)
                    val dualRenameB = tx.inAuthenticatedTransaction(f.dualUser) { session ->
                        session.connection.prepareStatement("UPDATE nexora.companies SET name = 'Dual Hack B' WHERE id = ?::uuid").use { ps ->
                            ps.setString(1, f.companyB.toString())
                            ps.executeUpdate()
                        }
                    }
                    assertEquals(0, dualRenameB)

                    // Trainer & member CANNOT rename Company A (0 rows via RLS)
                    for (nonAdmin in listOf(f.trainerA, f.memberA, f.invitedA, f.suspendedA, f.outsider)) {
                        val rows = tx.inAuthenticatedTransaction(nonAdmin) { session ->
                            session.connection.prepareStatement("UPDATE nexora.companies SET name = 'NoPerm' WHERE id = ?::uuid").use { ps ->
                                ps.setString(1, f.companyA.toString())
                                ps.executeUpdate()
                            }
                        }
                        assertEquals(0, rows)
                    }

                    // 3. Memberships: self-elevation and cross-tenant writes blocked
                    // Trainer/member/dualUser(in B) attempting UPDATE self -> company_admin = 0 rows via RLS USING
                    for ((actor, company) in listOf(
                        f.memberA to f.companyA,
                        f.trainerA to f.companyA,
                        f.dualUser to f.companyB,
                    )) {
                        val rows = tx.inAuthenticatedTransaction(actor) { session ->
                            session.connection.prepareStatement(
                                "UPDATE nexora.company_memberships SET role = 'company_admin' WHERE company_id = ?::uuid AND user_id = ?::uuid",
                            ).use { ps ->
                                ps.setString(1, company.toString())
                                ps.setString(2, actor.userId.toString())
                                ps.executeUpdate()
                            }
                        }
                        assertEquals(0, rows, "Non-admin must not self-elevate to company_admin")
                    }

                    // Outsider / invited / suspended / adminA(in B) attempting INSERT company_admin -> RLS WITH CHECK 42501
                    for ((actor, company) in listOf(
                        f.outsider to f.companyA,
                        f.invitedA to f.companyA,
                        f.suspendedA to f.companyA,
                        f.adminA to f.companyB,
                    )) {
                        val err = assertFailsWith<PSQLException> {
                            tx.inAuthenticatedTransaction(actor) { session ->
                                session.connection.prepareStatement(
                                    "INSERT INTO nexora.company_memberships (company_id, user_id, role, status) VALUES (?::uuid, ?::uuid, 'company_admin', 'active')",
                                ).use { ps ->
                                    ps.setString(1, company.toString())
                                    ps.setString(2, f.secondCandidate.userId.toString())
                                    ps.executeUpdate()
                                }
                            }
                        }
                        assertEquals("42501", err.sqlState)
                    }

                    // Transferring company_id or DELETE membership -> GRANT 42501
                    val transferErr = assertFailsWith<PSQLException> {
                        tx.inAuthenticatedTransaction(f.adminA) { session ->
                            session.connection.prepareStatement(
                                "UPDATE nexora.company_memberships SET company_id = ?::uuid WHERE company_id = ?::uuid AND user_id = ?::uuid",
                            ).use { ps ->
                                ps.setString(1, f.companyB.toString())
                                ps.setString(2, f.companyA.toString())
                                ps.setString(3, f.memberA.userId.toString())
                                ps.executeUpdate()
                            }
                        }
                    }
                    assertEquals("42501", transferErr.sqlState)

                    val deleteMemberErr = assertFailsWith<PSQLException> {
                        tx.inAuthenticatedTransaction(f.adminA) { session ->
                            session.connection.createStatement().use {
                                it.executeUpdate("DELETE FROM nexora.company_memberships")
                            }
                        }
                    }
                    assertEquals("42501", deleteMemberErr.sqlState)

                    // Positive control: Admin A promotes Member A to trainer in Company A
                    val promoted = tx.inAuthenticatedTransaction(f.adminA) { session ->
                        session.connection.prepareStatement(
                            "UPDATE nexora.company_memberships SET role = 'trainer', updated_at = now() WHERE company_id = ?::uuid AND user_id = ?::uuid",
                        ).use { ps ->
                            ps.setString(1, f.companyA.toString())
                            ps.setString(2, f.memberA.userId.toString())
                            ps.executeUpdate()
                        }
                    }
                    assertEquals(1, promoted)
                }
            }
        }
    }

    @Test
    fun `T08 physical connection reuse with pool size 1 isolates real tenant rows across alternating users`() {
        requireEnabled()
        runFlyway()

        withFixture { f ->
            runtimePool(maxPoolSize = 1).use { pool ->
                val tx = JdbcTransactionManager(pool)
                val observedPids = mutableSetOf<Int>()

                runBlocking {
                    val sequence = listOf(
                        f.adminA to setOf(f.companyA),
                        f.adminB to setOf(f.companyB),
                        f.outsider to emptySet(),
                        null to emptySet(),
                        f.adminB to setOf(f.companyB),
                        f.adminA to setOf(f.companyA),
                    )
                    for ((actor, expectedCompanies) in sequence) {
                        val (pid, companies) = if (actor != null) {
                            tx.inAuthenticatedTransaction(actor, readOnly = true) { session ->
                                val pid = session.connection.createStatement().use { st ->
                                    st.executeQuery("SELECT pg_backend_pid()").use { rs -> rs.next(); rs.getInt(1) }
                                }
                                val ids = session.connection.createStatement().use { st ->
                                    st.executeQuery("SELECT id FROM nexora.companies").use { rs ->
                                        buildSet { while (rs.next()) add(UUID.fromString(rs.getString(1))) }
                                    }
                                }
                                pid to ids
                            }
                        } else {
                            tx.inInfrastructureTransaction(readOnly = true) { session ->
                                val pid = session.connection.createStatement().use { st ->
                                    st.executeQuery("SELECT pg_backend_pid()").use { rs -> rs.next(); rs.getInt(1) }
                                }
                                val ids = session.connection.createStatement().use { st ->
                                    st.executeQuery("SELECT id FROM nexora.companies").use { rs ->
                                        buildSet { while (rs.next()) add(UUID.fromString(rs.getString(1))) }
                                    }
                                }
                                pid to ids
                            }
                        }
                        observedPids.add(pid)
                        assertEquals(expectedCompanies, companies)
                    }
                }
                assertEquals(1, observedPids.size, "Pool of size 1 must reuse the exact same physical PostgreSQL backend PID")
            }
        }
    }

    @Test
    fun `last active admin trigger works under app_runtime with RLS for denial, atomic replacement, and concurrent race`() {
        requireEnabled()
        runFlyway()

        withFixture { f ->
            runtimePool(maxPoolSize = 3).use { pool ->
                val tx = JdbcTransactionManager(pool)

                runBlocking {
                    // Company B has ONLY adminB as active company_admin:
                    // 1. Demoting sole active admin under app_runtime + RLS MUST fail (23514)
                    val demoteSoleErr = assertFailsWith<PSQLException> {
                        tx.inAuthenticatedTransaction(f.adminB) { session ->
                            session.connection.prepareStatement(
                                "UPDATE nexora.company_memberships SET role = 'trainer' WHERE company_id = ?::uuid AND user_id = ?::uuid",
                            ).use { ps ->
                                ps.setString(1, f.companyB.toString())
                                ps.setString(2, f.adminB.userId.toString())
                                ps.executeUpdate()
                            }
                        }
                    }
                    assertEquals("23514", demoteSoleErr.sqlState)

                    // 2. Suspending sole active admin under app_runtime + RLS MUST fail (23514)
                    val suspendSoleErr = assertFailsWith<PSQLException> {
                        tx.inAuthenticatedTransaction(f.adminB) { session ->
                            session.connection.prepareStatement(
                                "UPDATE nexora.company_memberships SET status = 'suspended' WHERE company_id = ?::uuid AND user_id = ?::uuid",
                            ).use { ps ->
                                ps.setString(1, f.companyB.toString())
                                ps.setString(2, f.adminB.userId.toString())
                                ps.executeUpdate()
                            }
                        }
                    }
                    assertEquals("23514", suspendSoleErr.sqlState)

                    // 3. Atomic replacement in ONE transaction as app_runtime (adminB adds secondCandidate as admin, then demotes self)
                    tx.inAuthenticatedTransaction(f.adminB) { session ->
                        session.connection.prepareStatement(
                            "INSERT INTO nexora.company_memberships (company_id, user_id, role, status) VALUES (?::uuid, ?::uuid, 'company_admin', 'active')",
                        ).use { ps ->
                            ps.setString(1, f.companyB.toString())
                            ps.setString(2, f.secondCandidate.userId.toString())
                            ps.executeUpdate()
                        }
                        session.connection.prepareStatement(
                            "UPDATE nexora.company_memberships SET role = 'trainer' WHERE company_id = ?::uuid AND user_id = ?::uuid",
                        ).use { ps ->
                            ps.setString(1, f.companyB.toString())
                            ps.setString(2, f.adminB.userId.toString())
                            ps.executeUpdate()
                        }
                    }

                    // Verify adminB is now trainer (cannot rename Company B) and secondCandidate is active admin (can rename B)
                    val formerAdminRename = tx.inAuthenticatedTransaction(f.adminB) { session ->
                        session.connection.prepareStatement("UPDATE nexora.companies SET name = 'Blocked' WHERE id = ?::uuid").use { ps ->
                            ps.setString(1, f.companyB.toString())
                            ps.executeUpdate()
                        }
                    }
                    assertEquals(0, formerAdminRename)
                    val newAdminRename = tx.inAuthenticatedTransaction(f.secondCandidate) { session ->
                        session.connection.prepareStatement("UPDATE nexora.companies SET name = 'Company B Handed Off' WHERE id = ?::uuid").use { ps ->
                            ps.setString(1, f.companyB.toString())
                            ps.executeUpdate()
                        }
                    }
                    assertEquals(1, newAdminRename)
                }

                // 4. Concurrent demotion race on Company A (which has exactly 2 active admins: adminA and dualUser):
                //    Both attempt to demote themselves concurrently on two separate physical connections.
                //    FOR UPDATE serialization in enforce_company_has_active_admin() guarantees EXACTLY 1 succeeds
                //    and EXACTLY 1 fails with SQLSTATE 23514, preserving >= 1 active admin.
                val readyToCommit = CountDownLatch(2)
                val releaseCommit = CountDownLatch(1)
                val executor = Executors.newFixedThreadPool(2)
                try {
                    fun submitSelfDemotion(actor: AuthenticatedPrincipal) = executor.submit<String> {
                        try {
                            runBlocking {
                                tx.inAuthenticatedTransaction(actor) { session ->
                                    session.connection.prepareStatement(
                                        "UPDATE nexora.company_memberships SET role = 'trainer' WHERE company_id = ?::uuid AND user_id = ?::uuid",
                                    ).use { ps ->
                                        ps.setString(1, f.companyA.toString())
                                        ps.setString(2, actor.userId.toString())
                                        assertEquals(1, ps.executeUpdate())
                                    }
                                    readyToCommit.countDown()
                                    assertTrue(releaseCommit.await(5, TimeUnit.SECONDS))
                                }
                            }
                            "COMMITTED"
                        } catch (ex: PSQLException) {
                            "PSQL:${ex.sqlState}"
                        }
                    }

                    val f1 = submitSelfDemotion(f.adminA)
                    val f2 = submitSelfDemotion(f.dualUser)
                    assertTrue(readyToCommit.await(5, TimeUnit.SECONDS), "Both concurrent transactions must reach commit barrier")
                    releaseCommit.countDown()

                    val outcomes = listOf(f1.get(10, TimeUnit.SECONDS), f2.get(10, TimeUnit.SECONDS)).sorted()
                    assertEquals(listOf("COMMITTED", "PSQL:23514"), outcomes)
                } finally {
                    executor.shutdownNow()
                }

                // Confirm Company A still has exactly 1 active company_admin
                openMigratorConnection().use { conn ->
                    conn.prepareStatement(
                        "SELECT count(*) FROM nexora.company_memberships WHERE company_id = ?::uuid AND role = 'company_admin' AND status = 'active'",
                    ).use { ps ->
                        ps.setString(1, f.companyA.toString())
                        ps.executeQuery().use { rs ->
                            assertTrue(rs.next())
                            assertEquals(1, rs.getInt(1))
                        }
                    }
                }
            }
        }
    }

    @Test
    fun `PUBLIC, anon, and authenticated have zero access to nexora schema, tables, and security helpers`() {
        requireEnabled()
        runFlyway()

        openMigratorConnection().use { conn ->
            conn.createStatement().use { stmt ->
                stmt.executeQuery(
                    """
                    SELECT r.rolname,
                           has_schema_privilege(r.rolname, 'nexora', 'USAGE') AS schema_usage,
                           has_table_privilege(r.rolname, 'nexora.profiles', 'SELECT') AS profiles_sel,
                           has_table_privilege(r.rolname, 'nexora.companies', 'SELECT') AS companies_sel,
                           has_table_privilege(r.rolname, 'nexora.company_memberships', 'SELECT') AS memberships_sel,
                           has_function_privilege(r.rolname, 'nexora.is_active_company_admin(uuid)', 'EXECUTE') AS admin_fn_exec,
                           has_function_privilege(r.rolname, 'nexora.is_active_company_member(uuid)', 'EXECUTE') AS member_fn_exec
                    FROM pg_roles r
                    WHERE r.rolname IN ('anon', 'authenticated')
                    ORDER BY r.rolname
                    """.trimIndent(),
                ).use { rs ->
                    val rolesChecked = mutableListOf<String>()
                    while (rs.next()) {
                        val role = rs.getString(1)
                        rolesChecked.add(role)
                        assertFalse(rs.getBoolean(2), "$role must not have USAGE on schema nexora")
                        assertFalse(rs.getBoolean(3), "$role must not have SELECT on nexora.profiles")
                        assertFalse(rs.getBoolean(4), "$role must not have SELECT on nexora.companies")
                        assertFalse(rs.getBoolean(5), "$role must not have SELECT on nexora.company_memberships")
                        assertFalse(rs.getBoolean(6), "$role must not have EXECUTE on is_active_company_admin")
                        assertFalse(rs.getBoolean(7), "$role must not have EXECUTE on is_active_company_member")
                    }
                    assertEquals(listOf("anon", "authenticated"), rolesChecked)
                }

                // PUBLIC also has zero access
                stmt.executeQuery(
                    """
                    SELECT has_schema_privilege('public', 'nexora', 'USAGE'),
                           has_table_privilege('public', 'nexora.profiles', 'SELECT'),
                           has_table_privilege('public', 'nexora.companies', 'SELECT'),
                           has_table_privilege('public', 'nexora.company_memberships', 'SELECT'),
                           has_function_privilege('public', 'nexora.is_active_company_admin(uuid)', 'EXECUTE'),
                           has_function_privilege('public', 'nexora.is_active_company_member(uuid)', 'EXECUTE')
                    """.trimIndent(),
                ).use { rs ->
                    assertTrue(rs.next())
                    for (col in 1..6) {
                        assertFalse(rs.getBoolean(col), "PUBLIC privilege column $col must be false")
                    }
                }
            }
        }
    }
}
