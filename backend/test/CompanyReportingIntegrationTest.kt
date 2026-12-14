package com.nexora.backend

import com.fasterxml.jackson.databind.ObjectMapper
import com.nexora.backend.adapter.http.ktor.nexoraSaasModule
import com.nexora.backend.adapter.persistence.postgres.DatabaseConfig
import com.nexora.backend.adapter.persistence.postgres.FlywayConfig
import com.nexora.backend.adapter.persistence.postgres.FlywayMigrator
import com.nexora.backend.adapter.persistence.postgres.JdbcTransactionManager
import com.nexora.backend.adapter.persistence.postgres.PostgresCompanyQueryRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresCourseManagementRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresDraftCourseRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresEnrollmentRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresLearningRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresReportingRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresRuntimePool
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
import com.nexora.backend.application.reporting.CompanyReportingService
import com.nexora.backend.bootstrap.AppConfig
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.courses.Course
import com.nexora.backend.domain.courses.CourseVisibility
import com.nexora.backend.domain.learning.LessonKind
import io.ktor.client.request.get
import io.ktor.client.request.header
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
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Assume
import org.postgresql.util.PSQLException

/**
 * Phase 8B T19 end-to-end integration tests against real PostgreSQL 17, Flyway V1-V19, RLS,
 * durable audit_events, and local Supabase Auth ES256 JWTs.
 */
class CompanyReportingIntegrationTest {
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
        Assume.assumeTrue("Set -Dnexora.test.localPostgres=true to run Phase 8B integration tests", enabled)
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
        val email = "nexora-8b-${UUID.randomUUID()}@example.test"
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
    fun `T19 read-only academic reports and audit queries enforce tenant isolation, role bounds, data minimization, and audit trail`() {
        requireEnabled()

        val migrator = FlywayMigrator(
            FlywayConfig(jdbcUrl = jdbcUrl, username = "app_migrator", password = migratorPassword(), schema = "nexora", sslMode = "prefer"),
        )
        migrator.migrate()
        assertTrue(migrator.validate().validationSuccessful)

        val companyA = UUID.randomUUID()
        val companyB = UUID.randomUUID()
        val courseA1 = UUID.randomUUID()
        val courseA2 = UUID.randomUUID()
        val courseB1 = UUID.randomUUID()
        val allCourseIds = listOf(courseA1, courseA2, courseB1)

        val adminA = createLocalAuthActor()
        val trainerA1 = createLocalAuthActor()
        val trainerA2 = createLocalAuthActor()
        val memberA = createLocalAuthActor()
        val adminB = createLocalAuthActor()
        val trainerB1 = createLocalAuthActor()
        val learner1 = createLocalAuthActor()
        val learner2 = createLocalAuthActor()
        val allUsers = listOf(adminA, trainerA1, trainerA2, memberA, adminB, trainerB1, learner1, learner2)

        openMigratorConnection().use { conn ->
            conn.autoCommit = false
            try {
                conn.prepareStatement("INSERT INTO nexora.profiles (id, display_name) VALUES (?::uuid, ?)").use { ps ->
                    val names = listOf("Admin A", "Trainer A1", "Trainer A2", "Member A", "Admin B", "Trainer B1", "Alice Learner", "Bob Learner")
                    allUsers.forEachIndexed { idx, actor ->
                        ps.setString(1, actor.userId.toString())
                        ps.setString(2, names[idx])
                        ps.executeUpdate()
                    }
                }
                conn.prepareStatement("INSERT INTO nexora.companies (id, slug, name, status) VALUES (?::uuid, ?, ?, 'active')").use { ps ->
                    ps.setString(1, companyA.toString())
                    ps.setString(2, "rep-a-${companyA.toString().take(8)}")
                    ps.setString(3, "Report Alpha")
                    ps.executeUpdate()

                    ps.setString(1, companyB.toString())
                    ps.setString(2, "rep-b-${companyB.toString().take(8)}")
                    ps.setString(3, "Report Beta")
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
                    addM(companyA, trainerA1, "trainer")
                    addM(companyA, trainerA2, "trainer")
                    addM(companyA, memberA, "member")
                    addM(companyB, adminB, "company_admin")
                    addM(companyB, trainerB1, "trainer")
                }
                conn.commit()
            } catch (ex: Throwable) {
                conn.rollback()
                throw ex
            }
        }

        val secretChatText = "CONFIDENTIAL_PRIVATE_TUTOR_MESSAGE_SHOULD_NEVER_LEAK"

        try {
            runtimePool(maxPoolSize = 2).use { pool ->
                val tx = JdbcTransactionManager(pool)
                val drafts = PostgresDraftCourseRepository(tx)
                val courseRepo = PostgresCourseManagementRepository(tx)
                val manage = ManageDraftCourse(courseRepo)
                val publish = ChangeCoursePublication(courseRepo)
                val enrollments = EnrollmentService(tx, PostgresEnrollmentRepository())
                val learning = LearningService(tx, PostgresLearningRepository())
                val reportingService = CompanyReportingService(tx, PostgresCompanyQueryRepository(), PostgresReportingRepository())

                fun principalOf(actor: AuthActor) = AuthenticatedPrincipal(
                    userId = actor.userId,
                    issuer = authBaseUrl,
                    audience = "authenticated",
                    sessionId = UUID.randomUUID(),
                    aal = "aal1",
                    expiresAt = Instant.now().plusSeconds(3600),
                )

                val pAdminA = principalOf(adminA)
                val pTrainerA1 = principalOf(trainerA1)
                val pTrainerA2 = principalOf(trainerA2)
                val pAdminB = principalOf(adminB)
                val pTrainerB1 = principalOf(trainerB1)
                val pLearner1 = principalOf(learner1)
                val pLearner2 = principalOf(learner2)

                runBlocking {
                    // Create Course A1 (published public by trainerA1), Course A2 (draft by trainerA2), and Course B1 (published public by trainerB1)
                    assertTrue(drafts.saveIfAuthorized(Course(courseA1, companyA, "Curso A1 Seguridad"), pTrainerA1) { _, _, _ -> true })
                    manage.execute(pAdminA, companyA, courseA1, DraftCourseChange.SetPrimaryTrainer(trainerA1.userId))

                    assertTrue(drafts.saveIfAuthorized(Course(courseA2, companyA, "Curso A2 Borrador"), pTrainerA2) { _, _, _ -> true })

                    assertTrue(drafts.saveIfAuthorized(Course(courseB1, companyB, "Curso B1 Ajeno"), pTrainerB1) { _, _, _ -> true })
                    manage.execute(pAdminB, companyB, courseB1, DraftCourseChange.SetPrimaryTrainer(trainerB1.userId))

                    // Publish a 2-lesson syllabus for A1 (1 text lesson + 1 graded exercise) and 1-lesson syllabus for B1
                    val revA1 = learning.publishRevision(
                        pTrainerA1,
                        companyA,
                        courseA1,
                        SyllabusDraft(
                            listOf(
                                ModuleDraft(
                                    title = "Módulo 1",
                                    lessons = listOf(
                                        LessonDraft("intro", "Introducción", LessonKind.TEXT, "Contenido"),
                                        LessonDraft(
                                            activityKey = "quiz",
                                            title = "Evaluación",
                                            kind = LessonKind.EXERCISE,
                                            prerequisiteKey = "intro",
                                            exercise = ExerciseDraft(
                                                maxAttempts = 3,
                                                passingScorePercent = 50,
                                                questions = listOf(
                                                    QuestionDraft("Q1", listOf("Wrong", "Right"), correctOption = 1),
                                                    QuestionDraft("Q2", listOf("Right", "Wrong"), correctOption = 0),
                                                ),
                                            ),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    )
                    val lTextId = revA1.modules[0].lessons[0].id
                    val lExerciseId = revA1.modules[0].lessons[1].id

                    learning.publishRevision(
                        pTrainerB1,
                        companyB,
                        courseB1,
                        SyllabusDraft(
                            listOf(
                                ModuleDraft(
                                    title = "B1",
                                    lessons = listOf(LessonDraft("b1-l1", "Lección B", LessonKind.TEXT, "B")),
                                ),
                            ),
                        ),
                    )

                    // Publishing requires a usable latest revision (V30): publish once both syllabi exist.
                    publish.execute(pTrainerA1, companyA, courseA1, CoursePublicationChange.Publish(CourseVisibility.PUBLIC, 0L, Currency.getInstance("EUR")))
                    publish.execute(pTrainerB1, companyB, courseB1, CoursePublicationChange.Publish(CourseVisibility.PUBLIC, 0L, Currency.getInstance("EUR")))

                    // Learner 1 & Learner 2 enroll in A1; Learner 1 finishes 100% with 100% score; Learner 2 finishes 50% (0% quiz)
                    enrollments.enrollInFreeCourse(pLearner1, courseA1)
                    learning.openCourse(pLearner1, courseA1)
                    learning.completeLesson(pLearner1, courseA1, lTextId)
                    learning.submitAttempt(pLearner1, courseA1, lExerciseId, listOf(1, 0)) // 100% passed + auto-completes exercise lesson

                    enrollments.enrollInFreeCourse(pLearner2, courseA1)
                    learning.openCourse(pLearner2, courseA1)
                    learning.completeLesson(pLearner2, courseA1, lTextId)
                    learning.submitAttempt(pLearner2, courseA1, lExerciseId, listOf(0, 1)) // 0% failed -> 1/2 completed = 50% progress

                    // Learner 1 also enrolls in B1 so Company B has distinct data
                    val learner1A1Enrollment = enrollments.enrollInFreeCourse(pLearner1, courseA1).enrollment
                    enrollments.enrollInFreeCourse(pLearner1, courseB1)
                    learning.openCourse(pLearner1, courseB1)

                    // Seed a private tutor conversation & message in Course A1 (adminA must NEVER see this in reports!)
                    val convId = UUID.randomUUID()
                    openMigratorConnection().use { conn ->
                        conn.autoCommit = false
                        conn.prepareStatement(
                            "INSERT INTO nexora.tutor_conversations (id, course_id, enrollment_id, student_id, tutor_id) VALUES (?, ?, ?, ?, ?)",
                        ).use { ps ->
                            ps.setObject(1, convId)
                            ps.setObject(2, courseA1)
                            ps.setObject(3, learner1A1Enrollment.id)
                            ps.setObject(4, learner1.userId)
                            ps.setObject(5, trainerA1.userId)
                            ps.executeUpdate()
                        }
                        conn.prepareStatement(
                            "INSERT INTO nexora.tutor_messages (conversation_id, seq, sender_id, body) VALUES (?, 1, ?, ?)",
                        ).use { ps ->
                            ps.setObject(1, convId)
                            ps.setObject(2, learner1.userId)
                            ps.setString(3, secretChatText)
                            ps.executeUpdate()
                        }
                        conn.commit()
                    }
                }

                testApplication {
                    application {
                        nexoraSaasModule(
                            config = localAppConfig(),
                            companyReportingService = reportingService,
                        )
                    }

                    // 1. adminA queries Company A overview -> 200 OK with exact aggregates & audit correlation
                    val overviewCorr = "corr-ov-${UUID.randomUUID().toString().take(8)}"
                    val overviewResp = client.get("/api/v1/companies/$companyA/reports/overview") {
                        header(HttpHeaders.Authorization, "Bearer ${adminA.accessToken}")
                        header(HttpHeaders.XRequestId, overviewCorr)
                    }
                    assertEquals(HttpStatusCode.OK, overviewResp.status)
                    assertEquals("no-store", overviewResp.headers[HttpHeaders.CacheControl])
                    val overviewText = overviewResp.bodyAsText()
                    assertFalse(overviewText.contains(secretChatText), "Private chat text must never appear in overview")
                    val overview = mapper.readTree(overviewText)
                    assertEquals(2, overview["totalCourses"].asInt())
                    assertEquals(1, overview["publishedCourses"].asInt())
                    assertEquals(1, overview["draftCourses"].asInt())
                    assertEquals(2, overview["totalEnrollments"].asInt())
                    assertEquals(2, overview["activeLearners"].asInt())
                    assertEquals(1, overview["completedEnrollments"].asInt())
                    assertEquals(75, overview["averageProgressPercent"].asInt()) // (100 + 50) / 2
                    val courseA1Summary = overview["courses"].first { it["courseId"].asText() == courseA1.toString() }
                    assertEquals(50, courseA1Summary["averageExerciseScorePercent"].asInt()) // avg best score (100, 0) = 50

                    // 2. adminA and assigned trainerA1 query Course A1 learner progress -> 200 OK, exact grades, no secrets
                    val progressCorr = "corr-pr-${UUID.randomUUID().toString().take(8)}"
                    for (actor in listOf(adminA, trainerA1)) {
                        val resp = client.get("/api/v1/companies/$companyA/courses/$courseA1/reports/progress?limit=10&offset=0") {
                            header(HttpHeaders.Authorization, "Bearer ${actor.accessToken}")
                            if (actor == adminA) header(HttpHeaders.XRequestId, progressCorr)
                        }
                        assertEquals(HttpStatusCode.OK, resp.status)
                        val bodyText = resp.bodyAsText()
                        assertFalse(bodyText.contains(secretChatText))
                        assertFalse(bodyText.contains("@example.test"), "Learner emails must never leak in reports")
                        assertFalse(bodyText.contains("correctOption"))
                        val items = mapper.readTree(bodyText)["items"]
                        assertEquals(2, items.size())
                        val l1Item = items.first { it["userId"].asText() == learner1.userId.toString() }
                        assertEquals("Alice Learner", l1Item["displayName"].asText())
                        assertEquals(100, l1Item["progressPercent"].asInt())
                        assertEquals(100, l1Item["bestAverageScorePercent"].asInt())
                        assertEquals(1, l1Item["passedExercisesCount"].asInt())

                        val l2Item = items.first { it["userId"].asText() == learner2.userId.toString() }
                        assertEquals(50, l2Item["progressPercent"].asInt())
                        assertEquals(0, l2Item["bestAverageScorePercent"].asInt())
                        assertEquals(0, l2Item["passedExercisesCount"].asInt())
                    }

                    // 3. Role bounds inside Company A: trainerA2 (not assigned to A1), memberA, and learner1 are denied (403/404)
                    assertEquals(
                        HttpStatusCode.Forbidden,
                        client.get("/api/v1/companies/$companyA/courses/$courseA1/reports/progress") {
                            header(HttpHeaders.Authorization, "Bearer ${trainerA2.accessToken}")
                        }.status,
                    )
                    assertEquals(
                        HttpStatusCode.Forbidden,
                        client.get("/api/v1/companies/$companyA/reports/overview") {
                            header(HttpHeaders.Authorization, "Bearer ${trainerA1.accessToken}")
                        }.status,
                    )
                    assertEquals(
                        HttpStatusCode.Forbidden,
                        client.get("/api/v1/companies/$companyA/audit-events") {
                            header(HttpHeaders.Authorization, "Bearer ${trainerA1.accessToken}")
                        }.status,
                    )
                    assertEquals(
                        HttpStatusCode.Forbidden,
                        client.get("/api/v1/companies/$companyA/courses/$courseA1/reports/progress") {
                            header(HttpHeaders.Authorization, "Bearer ${memberA.accessToken}")
                        }.status,
                    )
                    assertEquals(
                        HttpStatusCode.NotFound,
                        client.get("/api/v1/companies/$companyA/courses/$courseA1/reports/progress") {
                            header(HttpHeaders.Authorization, "Bearer ${learner1.accessToken}")
                        }.status,
                    )

                    // 4. Cross-tenant isolation (adminA <-> Company B)
                    assertEquals(
                        HttpStatusCode.NotFound,
                        client.get("/api/v1/companies/$companyB/reports/overview") {
                            header(HttpHeaders.Authorization, "Bearer ${adminA.accessToken}")
                        }.status,
                    )
                    assertEquals(
                        HttpStatusCode.NotFound,
                        client.get("/api/v1/companies/$companyA/courses/$courseB1/reports/progress") {
                            header(HttpHeaders.Authorization, "Bearer ${adminA.accessToken}")
                        }.status,
                    )
                    assertEquals(
                        HttpStatusCode.NotFound,
                        client.get("/api/v1/companies/$companyB/courses/$courseB1/reports/progress") {
                            header(HttpHeaders.Authorization, "Bearer ${adminA.accessToken}")
                        }.status,
                    )
                    assertEquals(
                        HttpStatusCode.NotFound,
                        client.get("/api/v1/companies/$companyB/audit-events") {
                            header(HttpHeaders.Authorization, "Bearer ${adminA.accessToken}")
                        }.status,
                    )

                    // 5. Durable audit trail verification via HTTP GET /audit-events (scoped strictly to Company A)
                    val auditOverview = client.get("/api/v1/companies/$companyA/audit-events?action=report.company_overview_viewed&outcome=succeeded") {
                        header(HttpHeaders.Authorization, "Bearer ${adminA.accessToken}")
                    }
                    assertEquals(HttpStatusCode.OK, auditOverview.status)
                    val overviewEvents = mapper.readTree(auditOverview.bodyAsText())["items"]
                    assertEquals(1, overviewEvents.size())
                    assertEquals(overviewCorr, overviewEvents[0]["correlationId"].asText())
                    assertEquals(companyA.toString(), overviewEvents[0]["companyId"].asText())

                    val auditProgress = client.get("/api/v1/companies/$companyA/audit-events?action=report.course_progress_viewed") {
                        header(HttpHeaders.Authorization, "Bearer ${adminA.accessToken}")
                    }
                    assertEquals(HttpStatusCode.OK, auditProgress.status)
                    val progressEvents = mapper.readTree(auditProgress.bodyAsText())["items"]
                    assertEquals(2, progressEvents.size(), "Both adminA and trainerA1 report queries must be audited")
                    assertTrue(progressEvents.any { it["correlationId"]?.asText() == progressCorr })

                    // Company B admin sees 0 events in Company B and cannot see Company A events
                    val auditB = client.get("/api/v1/companies/$companyB/audit-events") {
                        header(HttpHeaders.Authorization, "Bearer ${adminB.accessToken}")
                    }
                    assertEquals(HttpStatusCode.OK, auditB.status)
                    val auditBItems = mapper.readTree(auditB.bodyAsText())["items"]
                    assertTrue(auditBItems.all { it["companyId"].asText() == companyB.toString() })
                }

                // 6. Direct SQL checks as app_runtime: unauthorized callers rejected with 42501; no grade mutation; no private chat leak
                runBlocking {
                    val badOverviewSql = assertFailsWith<PSQLException> {
                        tx.inAuthenticatedTransaction(pTrainerA2, readOnly = false) { s ->
                            s.connection.prepareStatement("SELECT * FROM nexora.report_company_overview(?::uuid, NULL, NULL, NULL)").use { ps ->
                                ps.setString(1, companyA.toString())
                                ps.executeQuery().close()
                            }
                        }
                    }
                    assertEquals("42501", badOverviewSql.sqlState)

                    val crossCourseProgressSql = assertFailsWith<PSQLException> {
                        tx.inAuthenticatedTransaction(pAdminB, readOnly = false) { s ->
                            s.connection.prepareStatement(
                                "SELECT * FROM nexora.report_course_progress(?::uuid, ?::uuid, NULL, NULL, 20, 0, NULL)",
                            ).use { ps ->
                                ps.setString(1, companyA.toString())
                                ps.setString(2, courseA1.toString())
                                ps.executeQuery().close()
                            }
                        }
                    }
                    assertEquals("42501", crossCourseProgressSql.sqlState)

                    val mutateGradesErr = assertFailsWith<PSQLException> {
                        tx.inAuthenticatedTransaction(pAdminA, readOnly = false) { s ->
                            s.connection.createStatement().use { it.executeUpdate("UPDATE nexora.exercise_attempts SET score_percent = 100") }
                        }
                    }
                    assertEquals("42501", mutateGradesErr.sqlState)

                    // Company admin cannot read private tutor messages via SQL RLS either
                    val visibleChats = tx.inAuthenticatedTransaction(pAdminA, readOnly = true) { s ->
                        s.connection.createStatement().use { st ->
                            st.executeQuery("SELECT COUNT(*) FROM nexora.tutor_messages").use { rs ->
                                rs.next(); rs.getInt(1)
                            }
                        }
                    }
                    assertEquals(0, visibleChats, "company_admin must never read private tutor messages")
                }
            }
        } finally {
            openMigratorConnection().use { conn ->
                conn.autoCommit = false
                try {
                    for (cid in allCourseIds) {
                        conn.prepareStatement(
                            "DELETE FROM nexora.tutor_messages WHERE conversation_id IN (SELECT id FROM nexora.tutor_conversations WHERE course_id = ?)",
                        ).use { ps -> ps.setObject(1, cid); ps.executeUpdate() }
                        conn.prepareStatement("DELETE FROM nexora.tutor_conversations WHERE course_id = ?").use { ps ->
                            ps.setObject(1, cid); ps.executeUpdate()
                        }
                        conn.prepareStatement(
                            "DELETE FROM nexora.exercise_attempts WHERE enrollment_id IN (SELECT id FROM nexora.enrollments WHERE course_id = ?)",
                        ).use { ps -> ps.setObject(1, cid); ps.executeUpdate() }
                        conn.prepareStatement(
                            "DELETE FROM nexora.lesson_completions WHERE enrollment_id IN (SELECT id FROM nexora.enrollments WHERE course_id = ?)",
                        ).use { ps -> ps.setObject(1, cid); ps.executeUpdate() }
                        conn.prepareStatement(
                            "DELETE FROM nexora.enrollment_revisions WHERE enrollment_id IN (SELECT id FROM nexora.enrollments WHERE course_id = ?)",
                        ).use { ps -> ps.setObject(1, cid); ps.executeUpdate() }
                        conn.prepareStatement("DELETE FROM nexora.enrollments WHERE course_id = ?").use { ps ->
                            ps.setObject(1, cid); ps.executeUpdate()
                        }
                        conn.prepareStatement(
                            "UPDATE nexora.revision_lessons SET prerequisite_key = NULL WHERE revision_id IN (SELECT id FROM nexora.course_revisions WHERE course_id = ?)",
                        ).use { ps -> ps.setObject(1, cid); ps.executeUpdate() }
                        conn.prepareStatement(
                            "DELETE FROM nexora.revision_lessons WHERE revision_id IN (SELECT id FROM nexora.course_revisions WHERE course_id = ?)",
                        ).use { ps -> ps.setObject(1, cid); ps.executeUpdate() }
                        conn.prepareStatement(
                            "DELETE FROM nexora.revision_modules WHERE revision_id IN (SELECT id FROM nexora.course_revisions WHERE course_id = ?)",
                        ).use { ps -> ps.setObject(1, cid); ps.executeUpdate() }
                        conn.prepareStatement("DELETE FROM nexora.course_revisions WHERE course_id = ?").use { ps ->
                            ps.setObject(1, cid); ps.executeUpdate()
                        }
                        conn.prepareStatement("UPDATE nexora.courses SET status = 'archived', primary_trainer_id = NULL WHERE id = ?").use { ps ->
                            ps.setObject(1, cid); ps.executeUpdate()
                        }
                        conn.prepareStatement("DELETE FROM nexora.course_trainers WHERE course_id = ?").use { ps ->
                            ps.setObject(1, cid); ps.executeUpdate()
                        }
                        conn.prepareStatement("DELETE FROM nexora.courses WHERE id = ?").use { ps ->
                            ps.setObject(1, cid); ps.executeUpdate()
                        }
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
