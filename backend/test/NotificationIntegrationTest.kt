package com.nexora.backend

import com.fasterxml.jackson.databind.ObjectMapper
import com.nexora.backend.adapter.http.ktor.nexoraSaasModule
import com.nexora.backend.adapter.persistence.postgres.DatabaseConfig
import com.nexora.backend.adapter.persistence.postgres.FlywayConfig
import com.nexora.backend.adapter.persistence.postgres.FlywayMigrator
import com.nexora.backend.adapter.persistence.postgres.JdbcTransactionManager
import com.nexora.backend.adapter.persistence.postgres.PostgresCertificateRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresCommunityRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresCompanyQueryRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresCourseManagementRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresDraftCourseRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresEnrollmentRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresLearningRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresMembershipManagementRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresNotificationRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresRuntimePool
import com.nexora.backend.application.certificates.CertificateService
import com.nexora.backend.application.community.CommunityService
import com.nexora.backend.application.courses.ChangeCoursePublication
import com.nexora.backend.application.courses.CoursePublicationChange
import com.nexora.backend.application.courses.DraftCourseChange
import com.nexora.backend.application.courses.ManageDraftCourse
import com.nexora.backend.application.enrollment.EnrollmentService
import com.nexora.backend.application.learning.LessonDraft
import com.nexora.backend.application.learning.LearningService
import com.nexora.backend.application.learning.ModuleDraft
import com.nexora.backend.application.learning.SyllabusDraft
import com.nexora.backend.application.multitenant.MembershipManagementService
import com.nexora.backend.application.notifications.NotificationService
import com.nexora.backend.bootstrap.AppConfig
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.courses.Course
import com.nexora.backend.domain.courses.CourseVisibility
import com.nexora.backend.domain.learning.LessonKind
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
 * Phase 8D T20 end-to-end integration tests against real PostgreSQL 17, Flyway V1-V21, RLS,
 * server-side SECURITY DEFINER triggers, opt-out preferences, and Supabase Auth ES256 JWTs.
 */
class NotificationIntegrationTest {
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
        Assume.assumeTrue("Set -Dnexora.test.localPostgres=true to run Phase 8D integration tests", enabled)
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
        val email = "nexora-8d-${UUID.randomUUID()}@example.test"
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
    fun `T20 notifications deliver trigger events cleanly, enforce RLS and read-state guards, and respect opt-out preferences`() {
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
        val adminB = createLocalAuthActor()
        val trainerA = createLocalAuthActor()
        val learnerA = createLocalAuthActor()
        val learnerPeer = createLocalAuthActor()
        val allUsers = listOf(adminA, adminB, trainerA, learnerA, learnerPeer)

        openMigratorConnection().use { conn ->
            conn.autoCommit = false
            try {
                conn.prepareStatement("INSERT INTO nexora.profiles (id, display_name) VALUES (?::uuid, ?)").use { ps ->
                    val names = listOf("Admin A", "Admin B", "Trainer A", "Lucia Learner", "Pedro Peer")
                    allUsers.forEachIndexed { idx, actor ->
                        ps.setString(1, actor.userId.toString())
                        ps.setString(2, names[idx])
                        ps.executeUpdate()
                    }
                }
                conn.prepareStatement("INSERT INTO nexora.companies (id, slug, name, status) VALUES (?::uuid, ?, ?, 'active')").use { ps ->
                    ps.setString(1, companyA.toString())
                    ps.setString(2, "notif-a-${companyA.toString().take(8)}")
                    ps.setString(3, "Notif Academy A")
                    ps.executeUpdate()

                    ps.setString(1, companyB.toString())
                    ps.setString(2, "notif-b-${companyB.toString().take(8)}")
                    ps.setString(3, "Notif Academy B")
                    ps.executeUpdate()
                }
                conn.prepareStatement(
                    "INSERT INTO nexora.company_memberships (company_id, user_id, role, status) VALUES (?::uuid, ?::uuid, ?, 'active')",
                ).use { ps ->
                    ps.setString(1, companyA.toString()); ps.setString(2, adminA.userId.toString()); ps.setString(3, "company_admin"); ps.executeUpdate()
                    ps.setString(1, companyA.toString()); ps.setString(2, trainerA.userId.toString()); ps.setString(3, "trainer"); ps.executeUpdate()
                    ps.setString(1, companyB.toString()); ps.setString(2, adminB.userId.toString()); ps.setString(3, "company_admin"); ps.executeUpdate()
                }
                conn.commit()
            } catch (t: Throwable) {
                conn.rollback()
                throw t
            }
        }

        runtimePool().use { pool ->
            val tx = JdbcTransactionManager(pool)
            val companyQueryRepo = PostgresCompanyQueryRepository()
            val membershipService = MembershipManagementService(tx, companyQueryRepo, PostgresMembershipManagementRepository())
            val draftRepo = PostgresDraftCourseRepository(tx)
            val courseRepo = PostgresCourseManagementRepository(tx)
            val manageDraft = ManageDraftCourse(courseRepo)
            val changePub = ChangeCoursePublication(courseRepo)
            val enrollmentService = EnrollmentService(tx, PostgresEnrollmentRepository())
            val learningRepo = PostgresLearningRepository()
            val learningService = LearningService(tx, learningRepo)
            val communityService = CommunityService(tx, PostgresCommunityRepository())
            val certificateService = CertificateService(tx, companyQueryRepo, PostgresCertificateRepository())
            val notificationService = NotificationService(tx, PostgresNotificationRepository())

            fun principal(actor: AuthActor) = AuthenticatedPrincipal(
                userId = actor.userId,
                issuer = authBaseUrl,
                audience = "authenticated",
                sessionId = UUID.randomUUID(),
                aal = "aal1",
                expiresAt = Instant.now().plusSeconds(3600),
            )

            // 1. Trigger: invitation in Company A for learnerA + peer
            runBlocking {
                membershipService.createInvitation(
                    principal = principal(adminA),
                    companyId = companyA,
                    inviteeUserId = learnerA.userId,
                    rawRole = "member",
                    correlationId = "corr-8d-inv-a",
                )

                // Publish free public course with 1 lesson, enroll learnerA and learnerPeer
                assertTrue(draftRepo.saveIfAuthorized(Course(courseAId, companyA, "Curso con Notificaciones"), principal(trainerA)) { _, _, _ -> true })
                manageDraft.execute(principal(adminA), companyA, courseAId, DraftCourseChange.SetPrimaryTrainer(trainerA.userId))
                changePub.execute(principal(trainerA), companyA, courseAId, CoursePublicationChange.Publish(CourseVisibility.PUBLIC, 0L, Currency.getInstance("EUR")))
                val rev1 = learningService.publishRevision(
                    principal(trainerA),
                    companyA,
                    courseAId,
                    SyllabusDraft(listOf(ModuleDraft("Módulo 1", listOf(LessonDraft("intro", "Lección única", LessonKind.TEXT, "Contenido válido del curso"))))),
                )
                val lessonId = rev1.modules.first().lessons.first().id

                val enrollA = enrollmentService.enrollInFreeCourse(principal(learnerA), courseAId)
                enrollmentService.enrollInFreeCourse(principal(learnerPeer), courseAId)

                // Trigger: certificate_issued for learnerA (and idempotent repeat does not duplicate)
                learningService.openCourse(principal(learnerA), courseAId)
                learningService.completeLesson(principal(learnerA), courseAId, lessonId)
                certificateService.issueCertificate(principal(learnerA), enrollA.enrollment.id, "corr-8d-1")
                certificateService.issueCertificate(principal(learnerA), enrollA.enrollment.id, "corr-8d-2")

                // Trigger: community_comment on learnerA's post by learnerPeer (and self-comment ignored)
                val post = communityService.createPost(principal(learnerA), courseAId, "Duda inicial", "Texto de publicación", emptyList())
                communityService.addComment(principal(learnerA), post.item.id, "Auto respuesta que no debe notificar", emptyList())
                communityService.addComment(principal(learnerPeer), post.item.id, "PRIVATE_COMMENT_BODY_SHOULD_NOT_LEAK", emptyList())
            }

            // 2. Direct SQL hardening checks as app_runtime
            runBlocking {
                tx.inAuthenticatedTransaction(principal(learnerPeer), readOnly = false) { session ->
                    // Cross-user read under RLS returns empty
                    session.connection.prepareStatement("SELECT count(*) FROM nexora.notifications WHERE recipient_user_id = ?::uuid").use { ps ->
                        ps.setString(1, learnerA.userId.toString())
                        ps.executeQuery().use { rs ->
                            rs.next()
                            assertEquals(0L, rs.getLong(1), "RLS must hide learnerA notifications from learnerPeer")
                        }
                    }
                    // Direct INSERT into nexora.notifications must fail with 42501
                    val insertEx = assertFailsWith<PSQLException> {
                        session.connection.createStatement().execute(
                            "INSERT INTO nexora.notifications (recipient_user_id, kind, title, body, target_type, target_id) VALUES ('${learnerA.userId}', 'company_invitation', 'Fake', 'Fake body', 'company_invitation', 'fake')",
                        )
                    }
                    assertEquals("42501", insertEx.sqlState)
                }
            }

            // 3. HTTP verification via Ktor
            testApplication {
                application {
                    nexoraSaasModule(
                        config = localAppConfig(),
                        notificationService = notificationService,
                    )
                }

                // learnerA receives 3 unread notifications (invitation, certificate, peer comment)
                val listA = client.get("/api/v1/me/notifications") {
                    header(HttpHeaders.Authorization, "Bearer ${learnerA.accessToken}")
                }
                assertEquals(HttpStatusCode.OK, listA.status)
                assertEquals("no-store", listA.headers[HttpHeaders.CacheControl])
                val listAJson = mapper.readTree(listA.bodyAsText())
                assertEquals(3L, listAJson["unreadCount"].asLong())
                assertEquals(3, listAJson["items"].size())

                // Ensure raw comment body never leaks into notification preview
                val allText = listAJson["items"].toString()
                assertFalse(allText.contains("PRIVATE_COMMENT_BODY_SHOULD_NOT_LEAK"), "Notification preview must not copy raw comment text")
                assertFalse(allText.contains("@example.test"), "Notification must not expose email addresses")

                // AdminA received no invitation notification for inviting learnerA
                val listAdminA = client.get("/api/v1/me/notifications") {
                    header(HttpHeaders.Authorization, "Bearer ${adminA.accessToken}")
                }
                assertEquals(0L, mapper.readTree(listAdminA.bodyAsText())["unreadCount"].asLong())

                // Cross-user read & markRead -> 0 items / 404
                val firstId = listAJson["items"][0]["id"].asText()
                val peerMarkA = client.post("/api/v1/me/notifications/$firstId/read") {
                    header(HttpHeaders.Authorization, "Bearer ${learnerPeer.accessToken}")
                }
                assertEquals(HttpStatusCode.NotFound, peerMarkA.status)

                // learnerA marks one read (idempotently) and checks ?unreadOnly=true
                val markFirst = client.post("/api/v1/me/notifications/$firstId/read") {
                    header(HttpHeaders.Authorization, "Bearer ${learnerA.accessToken}")
                }
                assertEquals(HttpStatusCode.OK, markFirst.status)
                val readAt1 = mapper.readTree(markFirst.bodyAsText())["readAt"].asText()

                val markFirstAgain = client.post("/api/v1/me/notifications/$firstId/read") {
                    header(HttpHeaders.Authorization, "Bearer ${learnerA.accessToken}")
                }
                assertEquals(HttpStatusCode.OK, markFirstAgain.status)
                assertEquals(readAt1, mapper.readTree(markFirstAgain.bodyAsText())["readAt"].asText())

                val unreadOnly = client.get("/api/v1/me/notifications?unreadOnly=true") {
                    header(HttpHeaders.Authorization, "Bearer ${learnerA.accessToken}")
                }
                assertEquals(HttpStatusCode.OK, unreadOnly.status)
                val unreadJson = mapper.readTree(unreadOnly.bodyAsText())
                assertEquals(2L, unreadJson["unreadCount"].asLong())
                assertEquals(2, unreadJson["items"].size())

                // Mark all remaining read
                val markAll = client.post("/api/v1/me/notifications/read-all") {
                    header(HttpHeaders.Authorization, "Bearer ${learnerA.accessToken}")
                }
                assertEquals(HttpStatusCode.OK, markAll.status)
                val markAllJson = mapper.readTree(markAll.bodyAsText())
                assertEquals(2, markAllJson["markedCount"].asInt())
                assertEquals(0L, markAllJson["unreadCount"].asLong())

                // Opt-out preferences: disable invitationEventsEnabled -> new invitation creates no notification
                val updatePrefs = client.put("/api/v1/me/notification-preferences") {
                    header(HttpHeaders.Authorization, "Bearer ${learnerA.accessToken}")
                    contentType(ContentType.Application.Json)
                    setBody("""{"inAppEnabled":true,"invitationEventsEnabled":false,"certificateEventsEnabled":true,"communityEventsEnabled":true}""")
                }
                assertEquals(HttpStatusCode.OK, updatePrefs.status)
                assertFalse(mapper.readTree(updatePrefs.bodyAsText())["invitationEventsEnabled"].asBoolean())

                runBlocking {
                    membershipService.createInvitation(
                        principal = principal(adminB),
                        companyId = companyB,
                        inviteeUserId = learnerA.userId,
                        rawRole = "member",
                        correlationId = "corr-8d-inv-b",
                    )
                }

                val afterOptOut = client.get("/api/v1/me/notifications") {
                    header(HttpHeaders.Authorization, "Bearer ${learnerA.accessToken}")
                }
                val afterOptOutJson = mapper.readTree(afterOptOut.bodyAsText())
                assertEquals(0L, afterOptOutJson["unreadCount"].asLong())
                assertEquals(3, afterOptOutJson["items"].size(), "Suppressed invitation must not add a 4th notification")
            }
        }
    }
}
