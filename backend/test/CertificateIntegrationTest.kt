package com.nexora.backend

import com.fasterxml.jackson.databind.ObjectMapper
import com.nexora.backend.adapter.http.ktor.nexoraSaasModule
import com.nexora.backend.adapter.persistence.postgres.DatabaseConfig
import com.nexora.backend.adapter.persistence.postgres.FlywayConfig
import com.nexora.backend.adapter.persistence.postgres.FlywayMigrator
import com.nexora.backend.adapter.persistence.postgres.JdbcTransactionManager
import com.nexora.backend.adapter.persistence.postgres.PostgresCertificateRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresCompanyQueryRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresCourseManagementRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresDraftCourseRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresEnrollmentRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresLearningRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresRuntimePool
import com.nexora.backend.application.certificates.CertificateService
import com.nexora.backend.application.courses.ChangeCoursePublication
import com.nexora.backend.application.courses.CoursePublicationChange
import com.nexora.backend.application.courses.DraftCourseChange
import com.nexora.backend.application.courses.ManageDraftCourse
import com.nexora.backend.application.enrollment.EnrollmentService
import com.nexora.backend.application.learning.ExerciseDraft
import com.nexora.backend.application.learning.LearningService
import com.nexora.backend.application.learning.LessonDraft
import com.nexora.backend.application.learning.ModuleDraft
import com.nexora.backend.application.learning.QuestionDraft
import com.nexora.backend.application.learning.SyllabusDraft
import com.nexora.backend.bootstrap.AppConfig
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.courses.Course
import com.nexora.backend.domain.courses.CourseVisibility
import com.nexora.backend.domain.learning.LessonKind
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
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
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Assume
import org.postgresql.util.PSQLException

/**
 * Phase 8C T20 end-to-end integration tests against real PostgreSQL 17, Flyway V1-V20, RLS,
 * durable audit_events, and local Supabase Auth ES256 JWTs.
 */
class CertificateIntegrationTest {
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
        Assume.assumeTrue("Set -Dnexora.test.localPostgres=true to run Phase 8C integration tests", enabled)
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
        val email = "nexora-8c-${UUID.randomUUID()}@example.test"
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
    fun `T20 certificates enforce completion, idempotency, revision immutability after archive, RLS, and audit trail`() {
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
        val adminB = createLocalAuthActor()
        val learner1 = createLocalAuthActor()
        val outsider = createLocalAuthActor()
        val allUsers = listOf(adminA, trainerA, adminB, learner1, outsider)

        openMigratorConnection().use { conn ->
            conn.autoCommit = false
            try {
                conn.prepareStatement("INSERT INTO nexora.profiles (id, display_name) VALUES (?::uuid, ?)").use { ps ->
                    val names = listOf("Admin A", "Trainer A", "Admin B", "Carla Cert", "Outsider")
                    allUsers.forEachIndexed { idx, actor ->
                        ps.setString(1, actor.userId.toString())
                        ps.setString(2, names[idx])
                        ps.executeUpdate()
                    }
                }
                conn.prepareStatement("INSERT INTO nexora.companies (id, slug, name, status) VALUES (?::uuid, ?, ?, 'active')").use { ps ->
                    ps.setString(1, companyA.toString())
                    ps.setString(2, "cert-a-${companyA.toString().take(8)}")
                    ps.setString(3, "Cert Academy A")
                    ps.executeUpdate()

                    ps.setString(1, companyB.toString())
                    ps.setString(2, "cert-b-${companyB.toString().take(8)}")
                    ps.setString(3, "Cert Academy B")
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
                val drafts = PostgresDraftCourseRepository(tx)
                val courseRepo = PostgresCourseManagementRepository(tx)
                val manage = ManageDraftCourse(courseRepo)
                val publish = ChangeCoursePublication(courseRepo)
                val enrollments = EnrollmentService(tx, PostgresEnrollmentRepository())
                val learning = LearningService(tx, PostgresLearningRepository())
                val certService = CertificateService(tx, PostgresCompanyQueryRepository(), PostgresCertificateRepository())

                fun principalOf(actor: AuthActor) = AuthenticatedPrincipal(
                    userId = actor.userId,
                    issuer = authBaseUrl,
                    audience = "authenticated",
                    sessionId = UUID.randomUUID(),
                    aal = "aal1",
                    expiresAt = Instant.now().plusSeconds(3600),
                )

                val pAdminA = principalOf(adminA)
                val pTrainerA = principalOf(trainerA)
                val pLearner1 = principalOf(learner1)
                val pAdminB = principalOf(adminB)

                lateinit var enrollmentId: UUID
                lateinit var textLessonId: UUID
                lateinit var quizLessonId: UUID

                runBlocking {
                    assertTrue(drafts.saveIfAuthorized(Course(courseAId, companyA, "Seguridad Aplicada"), pTrainerA) { _, _, _ -> true })
                    manage.execute(pAdminA, companyA, courseAId, DraftCourseChange.SetPrimaryTrainer(trainerA.userId))

                    val rev1 = learning.publishRevision(
                        pTrainerA,
                        companyA,
                        courseAId,
                        SyllabusDraft(
                            listOf(
                                ModuleDraft(
                                    title = "Módulo 1",
                                    lessons = listOf(
                                        LessonDraft("intro", "Fundamentos", LessonKind.TEXT, "Texto"),
                                        LessonDraft(
                                            activityKey = "exam",
                                            title = "Examen",
                                            kind = LessonKind.EXERCISE,
                                            prerequisiteKey = "intro",
                                            exercise = ExerciseDraft(
                                                maxAttempts = 3,
                                                passingScorePercent = 50,
                                                questions = listOf(
                                                    QuestionDraft("Q1", listOf("A", "B"), correctOption = 1),
                                                    QuestionDraft("Q2", listOf("A", "B"), correctOption = 0),
                                                ),
                                            ),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    )
                    // Publishing requires a usable latest revision (V30).
                    publish.execute(pTrainerA, companyA, courseAId, CoursePublicationChange.Publish(CourseVisibility.PUBLIC, 0L, Currency.getInstance("EUR")))
                    textLessonId = rev1.modules[0].lessons[0].id
                    quizLessonId = rev1.modules[0].lessons[1].id

                    enrollmentId = enrollments.enrollInFreeCourse(pLearner1, courseAId).enrollment.id
                    learning.openCourse(pLearner1, courseAId)
                    learning.completeLesson(pLearner1, courseAId, textLessonId)
                }

                testApplication {
                    application {
                        nexoraSaasModule(
                            config = localAppConfig(),
                            certificateService = certService,
                        )
                    }

                    // 1. Before 100% completion -> 409 course_not_completed
                    val premature = client.post("/api/v1/enrollments/$enrollmentId/certificate") {
                        header(HttpHeaders.Authorization, "Bearer ${learner1.accessToken}")
                    }
                    assertEquals(HttpStatusCode.Conflict, premature.status)
                    assertEquals("course_not_completed", mapper.readTree(premature.bodyAsText())["error"]["code"].asText())

                    // 2. Pass the final exercise -> 100% completed -> 201 Created
                    runBlocking {
                        learning.submitAttempt(pLearner1, courseAId, quizLessonId, listOf(1, 0))
                    }

                    val corrId = "corr-8c-${UUID.randomUUID().toString().take(8)}"
                    val issuedResp = client.post("/api/v1/enrollments/$enrollmentId/certificate") {
                        header(HttpHeaders.Authorization, "Bearer ${learner1.accessToken}")
                        header(HttpHeaders.XRequestId, corrId)
                    }
                    assertEquals(HttpStatusCode.Created, issuedResp.status)
                    assertEquals("no-store", issuedResp.headers[HttpHeaders.CacheControl])
                    val issuedJson = mapper.readTree(issuedResp.bodyAsText())
                    val certId = issuedJson["id"].asText()
                    val certNum = issuedJson["certificateNumber"].asText()
                    assertTrue(certNum.matches(Regex("^NX-[0-9]{4}-[A-F0-9]{10}$")))
                    assertEquals(1, issuedJson["revisionNumber"].asInt())
                    assertEquals(2, issuedJson["completedLessons"].asInt())
                    assertEquals(2, issuedJson["totalLessons"].asInt())
                    assertEquals(100, issuedJson["averageExerciseScorePercent"].asInt())
                    assertEquals("Seguridad Aplicada", issuedJson["courseTitle"].asText())
                    assertEquals("Cert Academy A", issuedJson["companyName"].asText())
                    assertEquals("Carla Cert", issuedJson["learnerName"].asText())

                    // 3. Idempotent retry -> 200 OK with same certificate and single audit row
                    val replayResp = client.post("/api/v1/enrollments/$enrollmentId/certificate") {
                        header(HttpHeaders.Authorization, "Bearer ${learner1.accessToken}")
                    }
                    assertEquals(HttpStatusCode.OK, replayResp.status)
                    assertEquals(certId, mapper.readTree(replayResp.bodyAsText())["id"].asText())
                    assertEquals(certNum, mapper.readTree(replayResp.bodyAsText())["certificateNumber"].asText())

                    openMigratorConnection().use { conn ->
                        conn.prepareStatement(
                            "SELECT COUNT(*), MAX(correlation_id) FROM nexora.audit_events WHERE company_id = ?::uuid AND action = 'certificate.issued'",
                        ).use { ps ->
                            ps.setString(1, companyA.toString())
                            ps.executeQuery().use { rs ->
                                assertTrue(rs.next())
                                assertEquals(1, rs.getInt(1), "Idempotent certificate replay must not duplicate audit events")
                                assertEquals(corrId, rs.getString(2))
                            }
                        }
                    }

                    // 4. Trainer publishes revision 2 (3 lessons) and then archives the course:
                    //    Learner certificate MUST stay intact with revision 1 / 2 lessons!
                    runBlocking {
                        learning.publishRevision(
                            pTrainerA,
                            companyA,
                            courseAId,
                            SyllabusDraft(
                                listOf(
                                    ModuleDraft(
                                        title = "Módulo V2",
                                        lessons = listOf(
                                            LessonDraft("v2-1", "L1", LessonKind.TEXT, "1"),
                                            LessonDraft("v2-2", "L2", LessonKind.TEXT, "2"),
                                            LessonDraft("v2-3", "L3", LessonKind.TEXT, "3"),
                                        ),
                                    ),
                                ),
                            ),
                        )
                        publish.execute(pTrainerA, companyA, courseAId, CoursePublicationChange.Archive)
                    }

                    val myCerts = mapper.readTree(
                        client.get("/api/v1/me/certificates") {
                            header(HttpHeaders.Authorization, "Bearer ${learner1.accessToken}")
                        }.bodyAsText(),
                    )["items"]
                    assertEquals(1, myCerts.size())
                    assertEquals(1, myCerts[0]["revisionNumber"].asInt())
                    assertEquals(2, myCerts[0]["totalLessons"].asInt())

                    val singleCert = client.get("/api/v1/me/certificates/$certId") {
                        header(HttpHeaders.Authorization, "Bearer ${learner1.accessToken}")
                    }
                    assertEquals(HttpStatusCode.OK, singleCert.status)
                    assertEquals(certNum, mapper.readTree(singleCert.bodyAsText())["certificateNumber"].asText())

                    // 5. Isolation: outsider cannot issue or read certificate (404); adminA sees A's certificate; trainerA=403; adminB=404
                    assertEquals(
                        HttpStatusCode.NotFound,
                        client.post("/api/v1/enrollments/$enrollmentId/certificate") {
                            header(HttpHeaders.Authorization, "Bearer ${outsider.accessToken}")
                        }.status,
                    )
                    assertEquals(
                        HttpStatusCode.NotFound,
                        client.get("/api/v1/me/certificates/$certId") {
                            header(HttpHeaders.Authorization, "Bearer ${outsider.accessToken}")
                        }.status,
                    )
                    assertEquals(
                        HttpStatusCode.Forbidden,
                        client.get("/api/v1/companies/$companyA/certificates") {
                            header(HttpHeaders.Authorization, "Bearer ${trainerA.accessToken}")
                        }.status,
                    )
                    assertEquals(
                        HttpStatusCode.NotFound,
                        client.get("/api/v1/companies/$companyA/certificates") {
                            header(HttpHeaders.Authorization, "Bearer ${adminB.accessToken}")
                        }.status,
                    )
                    val adminAList = mapper.readTree(
                        client.get("/api/v1/companies/$companyA/certificates?courseId=$courseAId") {
                            header(HttpHeaders.Authorization, "Bearer ${adminA.accessToken}")
                        }.bodyAsText(),
                    )["items"]
                    assertEquals(1, adminAList.size())
                    assertEquals(certNum, adminAList[0]["certificateNumber"].asText())
                }

                // 6. Direct SQL checks as app_runtime: zero INSERT/UPDATE/DELETE and strict RLS SELECT isolation
                runBlocking {
                    for (sql in listOf(
                        "INSERT INTO nexora.course_certificates (certificate_number, enrollment_id, course_id, company_id, user_id, revision_id, revision_number, course_title_snapshot, company_name_snapshot, learner_name_snapshot, completed_lessons, total_lessons) VALUES ('NX-2026-AAAAAAAAAA', '$enrollmentId', '$courseAId', '$companyA', '${learner1.userId}', '${UUID.randomUUID()}', 1, 'X', 'Y', 'Z', 1, 1)",
                        "UPDATE nexora.course_certificates SET revision_number = 2",
                        "DELETE FROM nexora.course_certificates",
                    )) {
                        val err = assertFailsWith<PSQLException> {
                            tx.inAuthenticatedTransaction(pAdminA, readOnly = false) { s ->
                                s.connection.createStatement().use { it.executeUpdate(sql) }
                            }
                        }
                        assertEquals("42501", err.sqlState, "Expected 42501 for direct DML: $sql")
                    }

                    val crossSelectCount = tx.inAuthenticatedTransaction(pAdminB, readOnly = true) { s ->
                        s.connection.createStatement().use { st ->
                            st.executeQuery("SELECT COUNT(*) FROM nexora.course_certificates").use { rs ->
                                rs.next(); rs.getInt(1)
                            }
                        }
                    }
                    assertEquals(0, crossSelectCount, "adminB must see 0 certificates from Company A")
                }
            }
        } finally {
            openMigratorConnection().use { conn ->
                conn.autoCommit = false
                try {
                    conn.prepareStatement("DELETE FROM nexora.course_certificates WHERE course_id = ?").use { ps ->
                        ps.setObject(1, courseAId); ps.executeUpdate()
                    }
                    conn.prepareStatement(
                        "DELETE FROM nexora.exercise_attempts WHERE enrollment_id IN (SELECT id FROM nexora.enrollments WHERE course_id = ?)",
                    ).use { ps -> ps.setObject(1, courseAId); ps.executeUpdate() }
                    conn.prepareStatement(
                        "DELETE FROM nexora.lesson_completions WHERE enrollment_id IN (SELECT id FROM nexora.enrollments WHERE course_id = ?)",
                    ).use { ps -> ps.setObject(1, courseAId); ps.executeUpdate() }
                    conn.prepareStatement(
                        "DELETE FROM nexora.enrollment_revisions WHERE enrollment_id IN (SELECT id FROM nexora.enrollments WHERE course_id = ?)",
                    ).use { ps -> ps.setObject(1, courseAId); ps.executeUpdate() }
                    conn.prepareStatement("DELETE FROM nexora.enrollments WHERE course_id = ?").use { ps ->
                        ps.setObject(1, courseAId); ps.executeUpdate()
                    }
                    conn.prepareStatement(
                        "UPDATE nexora.revision_lessons SET prerequisite_key = NULL WHERE revision_id IN (SELECT id FROM nexora.course_revisions WHERE course_id = ?)",
                    ).use { ps -> ps.setObject(1, courseAId); ps.executeUpdate() }
                    conn.prepareStatement(
                        "DELETE FROM nexora.revision_lessons WHERE revision_id IN (SELECT id FROM nexora.course_revisions WHERE course_id = ?)",
                    ).use { ps -> ps.setObject(1, courseAId); ps.executeUpdate() }
                    conn.prepareStatement(
                        "DELETE FROM nexora.revision_modules WHERE revision_id IN (SELECT id FROM nexora.course_revisions WHERE course_id = ?)",
                    ).use { ps -> ps.setObject(1, courseAId); ps.executeUpdate() }
                    conn.prepareStatement("DELETE FROM nexora.course_revisions WHERE course_id = ?").use { ps ->
                        ps.setObject(1, courseAId); ps.executeUpdate()
                    }
                    conn.prepareStatement("UPDATE nexora.courses SET status = 'archived', primary_trainer_id = NULL WHERE id = ?").use { ps ->
                        ps.setObject(1, courseAId); ps.executeUpdate()
                    }
                    conn.prepareStatement("DELETE FROM nexora.course_trainers WHERE course_id = ?").use { ps ->
                        ps.setObject(1, courseAId); ps.executeUpdate()
                    }
                    conn.prepareStatement("DELETE FROM nexora.courses WHERE id = ?").use { ps ->
                        ps.setObject(1, courseAId); ps.executeUpdate()
                    }
                    conn.prepareStatement("UPDATE nexora.companies SET status = 'suspended' WHERE id = ?::uuid").use { ps ->
                        for (co in listOf(companyA, companyB)) { ps.setString(1, co.toString()); ps.executeUpdate() }
                    }
                    conn.prepareStatement("DELETE FROM nexora.audit_events WHERE company_id = ?::uuid").use { ps ->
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
