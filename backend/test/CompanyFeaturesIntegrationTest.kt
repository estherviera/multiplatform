package com.nexora.backend

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.nexora.backend.adapter.http.ktor.nexoraSaasModule
import com.nexora.backend.adapter.persistence.postgres.DatabaseConfig
import com.nexora.backend.adapter.persistence.postgres.FlywayConfig
import com.nexora.backend.adapter.persistence.postgres.FlywayMigrator
import com.nexora.backend.adapter.persistence.postgres.JdbcTransactionManager
import com.nexora.backend.adapter.persistence.postgres.PostgresAccountAdministration
import com.nexora.backend.adapter.persistence.postgres.PostgresCompanyBrandingRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresCompanyFeedRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresCompanyMediaRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresCompanyQueryRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresCourseFavoriteRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresMembershipManagementRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresNotificationRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresPublicCourseCatalog
import com.nexora.backend.adapter.persistence.postgres.PostgresRuntimePool
import com.nexora.backend.application.auth.AccountAdministration
import com.nexora.backend.application.companyfeed.CompanyFeedService
import com.nexora.backend.application.notifications.NotificationService
import com.nexora.backend.application.courses.ListPublicCourses
import com.nexora.backend.application.companymedia.CompanyObjectStore
import com.nexora.backend.application.companymedia.CompanyResourceService
import com.nexora.backend.application.companymedia.CompanyVideoConfig
import com.nexora.backend.application.companymedia.CompanyVideoService
import com.nexora.backend.application.companymedia.MediaFileScanner
import com.nexora.backend.application.companymedia.MediaSource
import com.nexora.backend.application.companymedia.MediaTooLargeException
import com.nexora.backend.application.companymedia.VideoStatus
import com.nexora.backend.application.companymedia.VideoUploadCommand
import com.nexora.backend.application.favorites.CourseFavoriteService
import com.nexora.backend.application.media.PrivateMediaScanner
import com.nexora.backend.application.multitenant.CompanyBrandingService
import com.nexora.backend.application.multitenant.DomainConflictException
import com.nexora.backend.application.multitenant.MembershipManagementService
import com.nexora.backend.bootstrap.AppConfig
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import io.ktor.client.HttpClient
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpRequest
import java.nio.file.Files
import java.nio.file.Path
import java.security.SecureRandom
import java.sql.Connection
import java.sql.DriverManager
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.Properties
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assume

/**
 * Phase 1 (Android on Supabase) end-to-end checks against real PostgreSQL (Flyway V1–V29, RLS, SECURITY DEFINER
 * functions) and Supabase Auth ES256 tokens: company profile and directory, company wall, videos (Storage and
 * ClamAV replaced by in-memory fakes), resources, favorites and in-app invitations by exact email and UUID.
 */
class CompanyFeaturesIntegrationTest {
    private val jdbcUrl = System.getProperty(
        "nexora.test.localPostgresUrl",
        System.getenv("NEXORA_RUNTIME_JDBC_URL") ?: "jdbc:postgresql://127.0.0.1:55422/postgres",
    )
    private val authBaseUrl = System.getProperty("nexora.test.localAuthUrl", "http://127.0.0.1:55421").trimEnd('/')
    private val mapper = ObjectMapper()
    private val http = java.net.http.HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()

    private data class Actor(val userId: UUID, val email: String, val token: String)

    private class MemoryStore : CompanyObjectStore {
        val objects = ConcurrentHashMap<String, ByteArray>()
        var puts = 0
        override suspend fun putFile(path: String, contentType: String, file: Path, size: Long) {
            check(objects.putIfAbsent(path, Files.readAllBytes(file)) == null) { "object exists" }
            puts++
        }
        override suspend fun putBytes(path: String, contentType: String, bytes: ByteArray) {
            check(objects.putIfAbsent(path, bytes) == null) { "object exists" }
            puts++
        }
        override suspend fun signPath(path: String, ttlSeconds: Int): URI {
            check(objects.containsKey(path)) { "missing object" }
            return URI.create("https://storage.test/object/sign/bucket/$path?token=t$ttlSeconds")
        }
        override suspend fun deletePath(path: String) {
            objects.remove(path)
        }
    }

    private class SwitchScanner : MediaFileScanner, PrivateMediaScanner {
        @Volatile var clean = true
        override suspend fun isCleanFile(file: Path) = clean
        override suspend fun isClean(bytes: ByteArray) = clean
    }

    private fun requireEnabled() {
        val enabled = System.getProperty("nexora.test.localPostgres", "false").equals("true", ignoreCase = true)
        Assume.assumeTrue("Set -Dnexora.test.localPostgres=true to run company feature integration tests", enabled)
        require(jdbcUrl.startsWith("jdbc:postgresql://127.0.0.1:") || jdbcUrl.startsWith("jdbc:postgresql://localhost:")) {
            "Integration tests must run exclusively against local loopback PostgreSQL, got '$jdbcUrl'"
        }
        val authHealthy = runCatching {
            http.send(
                HttpRequest.newBuilder(URI("$authBaseUrl/health")).GET().timeout(Duration.ofSeconds(2)).build(),
                java.net.http.HttpResponse.BodyHandlers.discarding(),
            ).statusCode() == 200
        }.getOrDefault(false)
        Assume.assumeTrue("Local Supabase Auth must be healthy at $authBaseUrl", authHealthy)
    }

    private fun secret(name: String, vararg fallbacks: String): String =
        (listOf(name) + fallbacks).firstNotNullOfOrNull { System.getenv(it)?.takeIf(String::isNotEmpty) }
            ?: error("$name environment variable is required")

    private fun migrator(): Connection = DriverManager.getConnection(jdbcUrl, Properties().apply {
        setProperty("user", "app_migrator")
        setProperty("password", secret("FLYWAY_PASSWORD", "NEXORA_MIGRATION_PASSWORD"))
        setProperty("sslmode", "prefer")
    })

    private fun signUp(): Actor {
        val email = "nexora-company-${UUID.randomUUID()}@example.test"
        val random = ByteArray(24).also { SecureRandom().nextBytes(it) }
        val password = "Nx!" + Base64.getUrlEncoder().withoutPadding().encodeToString(random)
        val response = http.send(
            HttpRequest.newBuilder(URI("$authBaseUrl/signup"))
                .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(mapOf("email" to email, "password" to password))))
                .header("Content-Type", "application/json")
                .timeout(Duration.ofSeconds(5))
                .build(),
            java.net.http.HttpResponse.BodyHandlers.ofString(),
        )
        assertEquals(200, response.statusCode(), "Local GoTrue signup should succeed")
        val body = mapper.readTree(response.body())
        return Actor(UUID.fromString(body["user"]["id"].asText()), email, body["access_token"].asText())
    }

    private fun principal(actor: Actor) = AuthenticatedPrincipal(
        userId = actor.userId,
        issuer = authBaseUrl,
        audience = "authenticated",
        sessionId = UUID.randomUUID(),
        aal = "aal1",
        expiresAt = Instant.now().plusSeconds(3600),
    )

    private fun Connection.exec(sql: String, vararg args: Any?) = prepareStatement(sql).use { statement ->
        args.forEachIndexed { index, value -> statement.setObject(index + 1, value) }
        statement.execute()
    }

    private fun Connection.long(sql: String, vararg args: Any?): Long = prepareStatement(sql).use { statement ->
        args.forEachIndexed { index, value -> statement.setObject(index + 1, value) }
        statement.executeQuery().use { rows -> rows.next(); rows.getLong(1) }
    }

    private fun mp4(size: Int = 64): ByteArray = ByteArray(size).also { "ftypisom".toByteArray().copyInto(it, 4) }

    private suspend fun HttpResponse.json(): JsonNode = mapper.readTree(bodyAsText())

    private fun enc(value: String) = URLEncoder.encode(value, Charsets.UTF_8)

    @Test
    fun `company profile, wall, videos, resources, favorites and in-app invitations enforce roles end to end`() {
        requireEnabled()
        val flyway = FlywayMigrator(
            FlywayConfig(jdbcUrl, "app_migrator", secret("FLYWAY_PASSWORD", "NEXORA_MIGRATION_PASSWORD"), "nexora", sslMode = "prefer"),
        )
        flyway.migrate()
        assertTrue(flyway.validate().validationSuccessful)

        val admin = signUp()
        val trainer = signUp()
        val member = signUp()
        val outsider = signUp()
        val invitee = signUp()
        val intruder = signUp()
        val company = UUID.randomUUID()
        val publicCourse = UUID.randomUUID()
        val draftCourse = UUID.randomUUID()

        migrator().use { db ->
            db.autoCommit = false
            listOf(admin to "Admin", trainer to "Trainer", member to "Miembro", outsider to "Ajeno", intruder to "Intruso").forEach { (actor, name) ->
                db.exec("INSERT INTO nexora.profiles (id, display_name) VALUES (?, ?)", actor.userId, name)
            }
            db.exec("INSERT INTO nexora.companies (id, slug, name) VALUES (?, ?, 'Compañía Muro')", company, "muro-${company.toString().take(8)}")
            listOf(admin to "company_admin", trainer to "trainer", member to "member").forEach { (actor, role) ->
                db.exec(
                    "INSERT INTO nexora.company_memberships (company_id, user_id, role, status) VALUES (?, ?, ?, 'active')",
                    company, actor.userId, role,
                )
            }
            listOf(publicCourse to "Curso público", draftCourse to "Curso borrador").forEach { (course, title) ->
                db.exec("INSERT INTO nexora.courses (id, company_id, created_by, title) VALUES (?, ?, ?, ?)", course, company, trainer.userId, title)
                db.exec("INSERT INTO nexora.course_trainers (course_id, company_id, user_id) VALUES (?, ?, ?)", course, company, trainer.userId)
            }
            db.exec(
                "UPDATE nexora.courses SET status = 'published', visibility = 'public', primary_trainer_id = ? WHERE id = ?",
                trainer.userId, publicCourse,
            )
            db.commit()
        }

        val store = MemoryStore()
        val scanner = SwitchScanner()
        PostgresRuntimePool.create(
            DatabaseConfig(jdbcUrl, "app_runtime", secret("NEXORA_RUNTIME_PASSWORD"), "nexora", "prefer", maxPoolSize = 4, minIdle = 1),
            failFast = true,
        ).use { pool ->
            val tx = JdbcTransactionManager(pool)
            val companies = PostgresCompanyQueryRepository()
            val mediaRepository = PostgresCompanyMediaRepository()
            val videos = CompanyVideoService(tx, mediaRepository, store, scanner, CompanyVideoConfig(heartbeatMillis = 1_000))
            val resources = CompanyResourceService(tx, mediaRepository, store, scanner)
            val config = AppConfig.fromEnv(mapOf(
                "NEXORA_ENV" to "local",
                "NEXORA_AUTH_ISSUER" to authBaseUrl,
                "NEXORA_AUTH_AUDIENCE" to "authenticated",
                "NEXORA_AUTH_JWKS_URL" to "$authBaseUrl/.well-known/jwks.json",
                "NEXORA_AUTH_ALLOWED_ALGS" to "ES256",
            ))

            testApplication {
                application {
                    nexoraSaasModule(
                        config = config,
                        membershipManagementService = MembershipManagementService(tx, companies, PostgresMembershipManagementRepository()),
                        companyBrandingService = CompanyBrandingService(tx, companies, PostgresCompanyBrandingRepository()),
                        companyFeedService = CompanyFeedService(tx, PostgresCompanyFeedRepository()),
                        companyVideoService = videos,
                        companyResourceService = resources,
                        courseFavoriteService = CourseFavoriteService(tx, PostgresCourseFavoriteRepository()),
                        notificationService = NotificationService(tx, PostgresNotificationRepository()),
                        listPublicCourses = ListPublicCourses(PostgresPublicCourseCatalog(tx)),
                        accountAdministration = AccountAdministration(PostgresAccountAdministration(tx, null)),
                    )
                }
                val api: HttpClient = client
                suspend fun get(path: String, actor: Actor?) = api.get(path) { actor?.let { header(HttpHeaders.Authorization, "Bearer ${it.token}") } }
                suspend fun send(method: String, path: String, actor: Actor, json: String? = null): HttpResponse {
                    val build: io.ktor.client.request.HttpRequestBuilder.() -> Unit = {
                        header(HttpHeaders.Authorization, "Bearer ${actor.token}")
                        if (json != null) {
                            contentType(ContentType.Application.Json)
                            setBody(json)
                        }
                    }
                    return when (method) {
                        "POST" -> api.post(path, build)
                        "PUT" -> api.put(path, build)
                        "PATCH" -> api.patch(path, build)
                        else -> api.delete(path, build)
                    }
                }
                suspend fun uploadVideo(actor: Actor, key: UUID, bytes: ByteArray, title: String = "Clip") =
                    api.post("/api/v1/companies/$company/videos?uploadKey=$key&title=${enc(title)}") {
                        header(HttpHeaders.Authorization, "Bearer ${actor.token}")
                        contentType(ContentType("video", "mp4"))
                        setBody(bytes)
                    }

                // 1. Company profile: category + emoji icon, public directory with counts.
                val branding = send("PUT", "/api/v1/companies/$company/branding", admin, """{"displayName":"Muro SA","category":"Diseño","icon":"🎬"}""")
                assertEquals(HttpStatusCode.OK, branding.status)
                assertEquals("🎬", branding.json()["icon"].asText())
                assertEquals(HttpStatusCode.BadRequest, send("PUT", "/api/v1/companies/$company/branding", admin, """{"icon":"abc"}""").status)
                assertEquals(HttpStatusCode.Forbidden, send("PUT", "/api/v1/companies/$company/branding", member, """{"icon":"🎬"}""").status)
                val directory = get("/api/v1/catalog/companies?limit=100", null).json()["items"].single { it["companyId"].asText() == company.toString() }
                assertEquals(3, directory["activeMemberCount"].asInt())
                assertEquals(1, directory["publishedCourseCount"].asInt())
                assertEquals("Diseño", directory["branding"]["category"].asText())
                val catalogCourse = get("/api/v1/catalog/courses?companyId=$company", null).json()["items"].single()
                assertEquals("🎬", catalogCourse["companyBranding"]["icon"].asText())

                // 2. Favorites: idempotent PUT/DELETE, only for courses the caller may mark.
                val fav1 = send("PUT", "/api/v1/me/favorites/$publicCourse", outsider)
                assertEquals(HttpStatusCode.OK, fav1.status)
                val fav2 = send("PUT", "/api/v1/me/favorites/$publicCourse", outsider)
                assertEquals(fav1.json()["createdAt"].asText(), fav2.json()["createdAt"].asText())
                assertEquals(HttpStatusCode.NotFound, send("PUT", "/api/v1/me/favorites/$draftCourse", outsider).status)
                val favorites = get("/api/v1/me/favorites", outsider).json()["items"]
                assertEquals(listOf(publicCourse.toString()), favorites.map { it["courseId"].asText() })
                assertEquals("Curso público", favorites.single()["title"].asText())
                assertEquals(0, get("/api/v1/me/favorites", member).json()["items"].size())
                assertEquals(HttpStatusCode.NoContent, send("DELETE", "/api/v1/me/favorites/$publicCourse", outsider).status)
                assertEquals(HttpStatusCode.NoContent, send("DELETE", "/api/v1/me/favorites/$publicCourse", outsider).status)
                assertEquals(0, get("/api/v1/me/favorites", outsider).json()["items"].size())

                // 3. Company wall: members write, outsiders get 404, comments notify, admins moderate (audited).
                assertEquals(HttpStatusCode.NotFound, get("/api/v1/companies/$company/feed/posts", outsider).status)
                assertEquals(HttpStatusCode.NotFound, send("POST", "/api/v1/companies/$company/feed/posts", outsider, """{"body":"Hola"}""").status)
                val post = send("POST", "/api/v1/companies/$company/feed/posts", member, """{"body":"Primera publicación","links":["https://example.com/a"]}""")
                assertEquals(HttpStatusCode.Created, post.status)
                val postId = post.json()["id"].asText()
                val second = send("POST", "/api/v1/companies/$company/feed/posts", trainer, """{"title":"Aviso","body":"Segunda"}""").json()["id"].asText()
                val page1 = get("/api/v1/companies/$company/feed/posts?limit=1", member).json()
                assertEquals(second, page1["posts"].single()["id"].asText())
                assertFalse(page1["isModerator"].asBoolean())
                val page2 = get("/api/v1/companies/$company/feed/posts?limit=1&cursor=${enc(page1["nextCursor"].asText())}", member).json()
                assertEquals(postId, page2["posts"].single()["id"].asText())
                val comment = send("POST", "/api/v1/feed/items/$postId/comments", trainer, """{"body":"Buen trabajo"}""")
                assertEquals(HttpStatusCode.Created, comment.status)
                assertEquals(HttpStatusCode.OK, send("PUT", "/api/v1/feed/items/$postId/reactions/like", admin).status)
                val thread = get("/api/v1/feed/items/$postId", member).json()
                assertEquals(1, thread["post"]["reactions"]["counts"]["like"].asInt())
                assertEquals(1, thread["comments"].size())
                assertEquals(1, thread["post"]["commentCount"].asInt())
                assertEquals(HttpStatusCode.NotFound, get("/api/v1/feed/items/$postId", outsider).status)
                val report = send("POST", "/api/v1/feed/items/$second/reports", member, """{"reason":"spam"}""")
                assertEquals(HttpStatusCode.Created, report.status)
                assertEquals(HttpStatusCode.Conflict, send("POST", "/api/v1/feed/items/$postId/reports", member, """{"reason":"spam"}""").status)
                assertEquals(HttpStatusCode.Forbidden, get("/api/v1/companies/$company/feed/reports", member).status)
                assertEquals(HttpStatusCode.Forbidden, send("DELETE", "/api/v1/feed/items/$second", member).status)
                val reportId = get("/api/v1/companies/$company/feed/reports", admin).json()["reports"].single()["id"].asText()
                val resolved = send("POST", "/api/v1/feed/reports/$reportId/resolve", admin, """{"resolution":"remove_content"}""")
                assertEquals("actioned", resolved.json()["status"].asText())
                val removed = get("/api/v1/feed/items/$second", member).json()["post"]
                assertEquals("removed", removed["status"].asText())
                assertFalse(removed.has("body"))
                assertEquals(HttpStatusCode.Conflict, send("POST", "/api/v1/feed/items/$second/comments", member, """{"body":"Tarde"}""").status)
                assertEquals(HttpStatusCode.NoContent, send("DELETE", "/api/v1/feed/items/$postId", member).status)

                // 4. Videos: upload, >20 MB rejection, same-key replay/restart without duplicates, playback by members only.
                val keyA = UUID.randomUUID()
                assertEquals(HttpStatusCode.Forbidden, uploadVideo(member, keyA, mp4()).status)
                assertEquals(HttpStatusCode.NotFound, uploadVideo(outsider, keyA, mp4()).status)
                assertEquals(HttpStatusCode.UnsupportedMediaType, api.post("/api/v1/companies/$company/videos?uploadKey=$keyA&title=x") {
                    header(HttpHeaders.Authorization, "Bearer ${admin.token}")
                    contentType(ContentType.Application.Pdf)
                    setBody("%PDF-1.7".toByteArray())
                }.status)
                assertEquals(HttpStatusCode.PayloadTooLarge, uploadVideo(admin, keyA, ByteArray(20_000_001)).status)
                assertEquals(HttpStatusCode.BadRequest, uploadVideo(admin, keyA, "not a video at all".toByteArray()).status)
                val created = uploadVideo(admin, keyA, mp4(), "Bienvenida")
                assertEquals(HttpStatusCode.Created, created.status)
                val videoA = created.json()
                assertEquals("published", videoA["status"].asText())
                val putsAfterFirst = store.puts
                val replay = uploadVideo(admin, keyA, mp4(), "Bienvenida")
                assertEquals(HttpStatusCode.OK, replay.status)
                assertEquals("true", replay.headers["X-Idempotency-Replayed"])
                assertEquals(videoA["id"].asText(), replay.json()["id"].asText())
                assertEquals(putsAfterFirst, store.puts)

                val playback = get("/api/v1/companies/$company/videos/${videoA["id"].asText()}/playback", member)
                assertEquals(HttpStatusCode.OK, playback.status)
                assertEquals(600, playback.json()["expiresIn"].asInt())
                assertEquals(HttpStatusCode.NotFound, get("/api/v1/companies/$company/videos/${videoA["id"].asText()}/playback", outsider).status)
                assertEquals(HttpStatusCode.NotFound, get("/api/v1/companies/$company/videos", outsider).status)

                // Infected upload fails; retrying the same key restarts the same row (attempt 2) and publishes.
                val keyB = UUID.randomUUID()
                scanner.clean = false
                assertEquals(HttpStatusCode.BadRequest, uploadVideo(trainer, keyB, mp4()).status)
                scanner.clean = true
                val failedId = migrator().use { it.long("SELECT count(*) FROM nexora.company_videos WHERE upload_key = ? AND status = 'failed'", keyB) }
                assertEquals(1L, failedId)
                val memberList = get("/api/v1/companies/$company/videos", member).json()["items"]
                assertTrue(memberList.all { it["status"].asText() == "published" })
                assertTrue(get("/api/v1/companies/$company/videos", trainer).json()["items"].any { it["status"].asText() == "failed" })
                val retried = uploadVideo(trainer, keyB, mp4(128))
                assertEquals(HttpStatusCode.Created, retried.status)
                migrator().use { db ->
                    assertEquals(1L, db.long("SELECT count(*) FROM nexora.company_videos WHERE company_id = ? AND upload_key = ?", company, keyB))
                    assertEquals(2L, db.long("SELECT attempt FROM nexora.company_videos WHERE upload_key = ?", keyB))
                }
                // Another account cannot reuse someone else's key.
                assertEquals(HttpStatusCode.Conflict, uploadVideo(admin, keyB, mp4()).status)

                runBlocking {
                    // A live upload holds its key: a concurrent retry gets 409 and nothing is duplicated.
                    val keyC = UUID.randomUUID()
                    val started = CompletableDeferred<Unit>()
                    val release = CompletableDeferred<Unit>()
                    val slow = async {
                        videos.upload(principal(admin), VideoUploadCommand(company, keyC, "Lento", null, 64), MediaSource { out, _ ->
                            started.complete(Unit)
                            release.await()
                            out.write(mp4())
                            64
                        })
                    }
                    started.await()
                    val busy = assertFailsWith<DomainConflictException> {
                        videos.upload(principal(admin), VideoUploadCommand(company, keyC, "Lento", null, 64), MediaSource { _, _ -> error("not read") })
                    }
                    assertEquals("video_upload_in_progress", busy.code)
                    release.complete(Unit)
                    assertEquals(VideoStatus.PUBLISHED, slow.await().video.status)

                    // A body that grows past the limit is cut off and the attempt is marked failed.
                    val keyD = UUID.randomUUID()
                    assertFailsWith<MediaTooLargeException> {
                        videos.upload(principal(admin), VideoUploadCommand(company, keyD, "Grande", null, 64), MediaSource { out, limit ->
                            out.write(ByteArray(limit.toInt()))
                            throw MediaTooLargeException()
                        })
                    }
                    // An interrupted upload left "uploading" with an expired lease is abandoned: the same key restarts it.
                    migrator().use { db ->
                        db.exec(
                            "UPDATE nexora.company_videos SET status = 'uploading', failure_reason = NULL, lease_expires_at = now() - interval '1 minute' WHERE upload_key = ?",
                            keyD,
                        )
                    }
                    val restarted = videos.upload(principal(admin), VideoUploadCommand(company, keyD, "Grande", null, 64), MediaSource { out, _ ->
                        out.write(mp4())
                        64
                    })
                    assertEquals(VideoStatus.PUBLISHED, restarted.video.status)
                    migrator().use { db ->
                        assertEquals(1L, db.long("SELECT count(*) FROM nexora.company_videos WHERE upload_key = ?", keyD))
                        assertEquals(2L, db.long("SELECT attempt FROM nexora.company_videos WHERE upload_key = ?", keyD))
                    }
                    // An interrupted connection marks the attempt failed.
                    val keyE = UUID.randomUUID()
                    assertFailsWith<IOException> {
                        videos.upload(principal(trainer), VideoUploadCommand(company, keyE, "Corte", null, 64), MediaSource { _, _ -> throw IOException("reset") })
                    }
                    migrator().use { db ->
                        assertEquals(1L, db.long("SELECT count(*) FROM nexora.company_videos WHERE upload_key = ? AND status = 'failed' AND failure_reason = 'interrupted'", keyE))
                    }
                    // Quota is checked against the whole project.
                    val tight = CompanyVideoService(tx, mediaRepository, store, scanner, CompanyVideoConfig(quotaBytes = 100))
                    val quota = assertFailsWith<DomainConflictException> {
                        tight.upload(principal(admin), VideoUploadCommand(company, UUID.randomUUID(), "Cuota", null, 64), MediaSource { _, _ -> error("not read") })
                    }
                    assertEquals("storage_quota_exceeded", quota.code)
                }

                val usage = get("/api/v1/companies/$company/storage-usage", trainer).json()
                assertTrue(usage["companyBytes"].asLong() >= 64 * 3)
                assertEquals(20_000_000L, usage["videoMaxBytes"].asLong())
                assertEquals(HttpStatusCode.Forbidden, get("/api/v1/companies/$company/storage-usage", member).status)
                val videoAPath = store.objects.keys.single { it.contains(videoA["id"].asText()) }
                assertEquals(HttpStatusCode.Forbidden, send("DELETE", "/api/v1/companies/$company/videos/${videoA["id"].asText()}", member).status)
                assertEquals(HttpStatusCode.NoContent, send("DELETE", "/api/v1/companies/$company/videos/${videoA["id"].asText()}", admin).status)
                assertFalse(store.objects.containsKey(videoAPath))
                assertEquals(HttpStatusCode.NotFound, get("/api/v1/companies/$company/videos/${videoA["id"].asText()}/playback", member).status)

                // 5. Resources: trainers and admins create, members read, authors or admins edit and delete.
                assertEquals(HttpStatusCode.Forbidden, send("POST", "/api/v1/companies/$company/resources", member, """{"title":"Guía","url":"https://example.com/g"}""").status)
                assertEquals(HttpStatusCode.BadRequest, send("POST", "/api/v1/companies/$company/resources", trainer, """{"title":"Guía","url":"http://example.com/g"}""").status)
                val link = send("POST", "/api/v1/companies/$company/resources", trainer, """{"title":"Guía","url":"https://example.com/g"}""")
                assertEquals(HttpStatusCode.Created, link.status)
                val linkId = link.json()["id"].asText()
                val file = api.post("/api/v1/companies/$company/resources/files?title=${enc("Manual PDF")}") {
                    header(HttpHeaders.Authorization, "Bearer ${admin.token}")
                    contentType(ContentType.Application.Pdf)
                    setBody("%PDF-1.7 demo".toByteArray())
                }
                assertEquals(HttpStatusCode.Created, file.status)
                val fileId = file.json()["id"].asText()
                assertEquals(2, get("/api/v1/companies/$company/resources", member).json()["items"].size())
                assertEquals(HttpStatusCode.NotFound, get("/api/v1/companies/$company/resources", outsider).status)
                val opened = send("POST", "/api/v1/companies/$company/resources/$fileId/open", member).json()
                assertTrue(opened["url"].asText().startsWith("https://storage.test/"))
                assertEquals("https://example.com/g", send("POST", "/api/v1/companies/$company/resources/$linkId/open", member).json()["url"].asText())
                assertEquals(HttpStatusCode.Forbidden, send("PATCH", "/api/v1/companies/$company/resources/$linkId", member, """{"title":"Hack"}""").status)
                assertEquals("Guía 2", send("PATCH", "/api/v1/companies/$company/resources/$linkId", trainer, """{"title":"Guía 2"}""").json()["title"].asText())
                assertEquals(HttpStatusCode.NoContent, send("DELETE", "/api/v1/companies/$company/resources/$fileId", admin).status)
                assertTrue(store.objects.keys.none { it.contains("/resources/") })

                // 6. In-app invitation: exact-email candidate (audited), UUID invitation is idempotent, only the invitee accepts.
                assertEquals(HttpStatusCode.NotFound, get("/api/v1/companies/$company/user-administration/candidates?email=${enc(invitee.email)}", member).status)
                assertEquals(0, get("/api/v1/companies/$company/user-administration/candidates?email=nobody-${UUID.randomUUID()}@example.test", admin).json()["items"].size())
                assertEquals(0, get("/api/v1/companies/$company/user-administration/candidates?email=${enc(invitee.email.substring(0, 12))}%40example.test", admin).json()["items"].size())
                val memberCandidate = get("/api/v1/companies/$company/user-administration/candidates?email=${enc(member.email.uppercase())}", admin).json()["items"].single()
                assertTrue(memberCandidate["member"].asBoolean())
                assertEquals(member.email.lowercase(), memberCandidate["email"].asText())
                val candidate = get("/api/v1/companies/$company/user-administration/candidates?email=${enc(invitee.email)}", admin)
                assertEquals(HttpStatusCode.OK, candidate.status)
                val candidateJson = candidate.json()["items"].single()
                assertEquals(invitee.userId.toString(), candidateJson["id"].asText())
                assertFalse(candidateJson["member"].asBoolean())
                val inviteBody = """{"inviteeUserId":"${invitee.userId}","role":"member"}"""
                val firstInvite = send("POST", "/api/v1/companies/$company/invitations", admin, inviteBody)
                assertEquals(HttpStatusCode.Created, firstInvite.status)
                val invitationId = firstInvite.json()["id"].asText()
                val retryInvite = send("POST", "/api/v1/companies/$company/invitations", admin, inviteBody)
                assertEquals(HttpStatusCode.OK, retryInvite.status)
                assertEquals(invitationId, retryInvite.json()["id"].asText())
                val stolen = send("POST", "/api/v1/me/invitations/$invitationId/accept", intruder)
                assertFalse(stolen.status.value in 200..299)
                val accepted = send("POST", "/api/v1/me/invitations/$invitationId/accept", invitee)
                assertEquals(HttpStatusCode.OK, accepted.status)
                // Accepting again is an idempotent replay; the DB checks below prove there is still one membership.
                assertEquals(HttpStatusCode.OK, send("POST", "/api/v1/me/invitations/$invitationId/accept", invitee).status)
                assertEquals(HttpStatusCode.Conflict, send("POST", "/api/v1/companies/$company/invitations", admin, inviteBody).status)
                assertEquals(HttpStatusCode.OK, get("/api/v1/companies/$company/feed/posts", invitee).status)
                val memberNotifications = get("/api/v1/me/notifications", member)
                assertEquals(HttpStatusCode.OK, memberNotifications.status)
                assertTrue(memberNotifications.bodyAsText().contains("\"company_feed_comment\""))
                migrator().use { db ->
                    assertEquals(1L, db.long("SELECT count(*) FROM nexora.company_invitations WHERE company_id = ? AND invitee_user_id = ?", company, invitee.userId))
                    assertEquals(1L, db.long("SELECT count(*) FROM nexora.company_memberships WHERE company_id = ? AND user_id = ? AND status = 'active'", company, invitee.userId))
                    assertEquals(0L, db.long("SELECT count(*) FROM nexora.company_memberships WHERE company_id = ? AND user_id = ?", company, intruder.userId))
                    assertTrue(db.long("SELECT count(*) FROM nexora.audit_events WHERE company_id = ? AND action = 'account.candidate_lookup'", company) >= 4)
                    assertEquals(1L, db.long("SELECT count(*) FROM nexora.audit_events WHERE company_id = ? AND action = 'company_feed.item_removed'", company))
                    assertEquals(1L, db.long("SELECT count(*) FROM nexora.audit_events WHERE company_id = ? AND action = 'company_feed.report_resolved'", company))
                    assertEquals(4L, db.long("SELECT count(*) FROM nexora.audit_events WHERE company_id = ? AND action = 'company_video.published'", company))
                    assertEquals(1L, db.long("SELECT count(*) FROM nexora.audit_events WHERE company_id = ? AND action = 'company_video.deleted'", company))
                    assertEquals(1L, db.long(
                        "SELECT count(*) FROM nexora.notifications WHERE recipient_user_id = ? AND kind = 'company_feed_comment' AND company_id = ?",
                        member.userId, company,
                    ))
                    assertNotEquals(0L, db.long("SELECT nexora.storage_usage_bytes()"))
                }
            }
        }
    }
}
