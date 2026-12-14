package com.nexora.backend

import com.fasterxml.jackson.databind.ObjectMapper
import com.nexora.backend.adapter.http.ktor.nexoraSaasModule
import com.nexora.backend.application.auth.AccessTokenVerifier
import com.nexora.backend.application.auth.TokenRejectionReason
import com.nexora.backend.application.auth.TokenVerificationResult
import com.nexora.backend.application.courses.CatalogCourseCandidate
import com.nexora.backend.application.courses.ChangeCoursePublication
import com.nexora.backend.application.courses.CoursePublicationContext
import com.nexora.backend.application.courses.CoursePublicationRepository
import com.nexora.backend.application.courses.CourseTaxonomy
import com.nexora.backend.application.courses.CourseTaxonomyEntry
import com.nexora.backend.application.courses.DraftCourseChange
import com.nexora.backend.application.courses.DraftCourseEditAccess
import com.nexora.backend.application.courses.DraftCourseManagementContext
import com.nexora.backend.application.courses.DraftCourseManagementRepository
import com.nexora.backend.application.courses.ListPublicCourses
import com.nexora.backend.application.courses.ManageDraftCourse
import com.nexora.backend.application.courses.PublicCatalogCourse
import com.nexora.backend.bootstrap.AppConfig
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.courses.Course
import com.nexora.backend.domain.courses.DraftCourseDetails
import com.nexora.backend.domain.multitenant.CompanyRole
import com.nexora.backend.domain.multitenant.CompanyStatus
import com.nexora.backend.domain.multitenant.MembershipStatus
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import java.sql.SQLException
import java.sql.SQLTransientConnectionException
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class CoursePublicationRoutesTest {
    @Test
    fun `catalog dependency failures return 503 without masking unexpected SQL errors`() = testApplication {
        application {
            nexoraSaasModule(
                config = config,
                listPublicCourses = ListPublicCourses {
                    throw SQLTransientConnectionException("database pool temporarily unavailable")
                },
                readCourseTaxonomy = { throw SQLException("unexpected query error", "42601") },
            )
        }
        val unavailable = client.get(catalogPath)
        assertEquals(HttpStatusCode.ServiceUnavailable, unavailable.status)
        assertEquals("persistence_unavailable", mapper.readTree(unavailable.bodyAsText())["error"]["code"].asText())
        val faulty = client.get("/api/v1/catalog/taxonomy")
        assertEquals(HttpStatusCode.InternalServerError, faulty.status)
    }

    private val company = UUID.randomUUID()
    private val trainer = UUID.randomUUID()
    private val admin = UUID.randomUUID()
    private val candidate = UUID.randomUUID()
    private val category = UUID.randomUUID()
    private val topic = UUID.randomUUID()
    private val initial = DraftCourseDetails(
        course = Course(UUID.randomUUID(), company, "Programación"),
        trainerIds = setOf(trainer),
    )
    private var saved = initial
    private val coursePath = "/api/v1/companies/$company/courses/${initial.course.id}"
    private val catalogPath = "/api/v1/catalog/courses"
    private val mapper = ObjectMapper()
    private val config = AppConfig.fromEnv(emptyMap())
    private val verifier = AccessTokenVerifier { token ->
        val userId = when (token) {
            "trainer" -> trainer
            "admin" -> admin
            "candidate" -> candidate
            else -> null
        }
        if (userId == null) TokenVerificationResult.Invalid(TokenRejectionReason.INVALID_SIGNATURE)
        else TokenVerificationResult.Valid(AuthenticatedPrincipal(
            userId, "https://auth.example.test", "authenticated",
            expiresAt = Instant.parse("2030-01-01T00:00:00Z"),
        ))
    }
    private val repository = object : DraftCourseManagementRepository, CoursePublicationRepository {
        override suspend fun updateDraft(
            principal: AuthenticatedPrincipal,
            companyId: UUID,
            courseId: UUID,
            change: DraftCourseChange,
            update: (DraftCourseManagementContext) -> DraftCourseDetails?,
        ): DraftCourseDetails? {
            if (saved.course.companyId != companyId || saved.course.id != courseId) return null
            val updated = update(DraftCourseManagementContext(saved, access(principal), true, true)) ?: return null
            saved = updated
            return updated
        }

        override suspend fun transition(
            principal: AuthenticatedPrincipal,
            companyId: UUID,
            courseId: UUID,
            update: (CoursePublicationContext) -> DraftCourseDetails?,
        ): DraftCourseDetails? {
            if (saved.course.companyId != companyId || saved.course.id != courseId) return null
            val updated = update(CoursePublicationContext(saved, access(principal), true, true)) ?: return null
            saved = updated
            return updated
        }

        private fun access(principal: AuthenticatedPrincipal) = DraftCourseEditAccess(
            CompanyStatus.ACTIVE,
            if (principal.userId == admin) CompanyRole.COMPANY_ADMIN else CompanyRole.TRAINER,
            MembershipStatus.ACTIVE,
            principal.userId in saved.trainerIds,
        )
    }

    private val catalog = ListPublicCourses {
        val course = saved.course
        listOf(CatalogCourseCandidate(
            PublicCatalogCourse(
                course.id, company, course.title, saved.categoryId, saved.topicIds,
                course.priceMinor, course.currency, "Company A",
            ),
            course.status, course.visibility, CompanyStatus.ACTIVE,
        ))
    }

    @Test
    fun `admin manages trainers and assigned trainer can classify publish and archive`() = testApplication {
        application {
            nexoraSaasModule(
                config, accessTokenVerifier = verifier,
                manageDraftCourse = ManageDraftCourse(repository),
                changeCoursePublication = ChangeCoursePublication(repository),
                listPublicCourses = catalog,
                readCourseTaxonomy = { CourseTaxonomy(
                    listOf(CourseTaxonomyEntry(category, "Tech")), listOf(CourseTaxonomyEntry(topic, "Code")),
                ) },
            )
        }

        assertEquals(HttpStatusCode.OK, client.get("/api/v1/catalog/taxonomy").status)
        assertEquals(HttpStatusCode.Unauthorized, client.put("$coursePath/trainers/$candidate").status)
        assertEquals(HttpStatusCode.Forbidden, client.put("$coursePath/trainers/$candidate") { bearerAuth("trainer") }.status)
        assertEquals(HttpStatusCode.OK, client.put("$coursePath/trainers/$candidate") { bearerAuth("admin") }.status)
        assertEquals(setOf(trainer, candidate), saved.trainerIds)
        assertEquals(HttpStatusCode.OK, client.delete("$coursePath/trainers/$candidate") { bearerAuth("admin") }.status)
        assertEquals(setOf(trainer), saved.trainerIds)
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
        assertEquals(HttpStatusCode.OK, client.put("$coursePath/primary-trainer/$trainer") { bearerAuth("admin") }.status)
        assertEquals(HttpStatusCode.OK, client.post("$coursePath/publish") {
            bearerAuth("trainer")
            contentType(ContentType.Application.Json)
            setBody("""{"visibility":"public","priceMinor":1250,"currency":"EUR"}""")
        }.status)

        val filtered = "$catalogPath?companyId=$company&categoryId=$category&topicId=$topic&minPriceMinor=1000&currency=EUR"
        val response = client.get(filtered)
        assertEquals(HttpStatusCode.OK, response.status)
        val listed = mapper.readTree(response.bodyAsText())["items"].single()
        assertEquals(initial.course.id.toString(), listed["id"].asText())
        assertEquals(1250, listed["priceMinor"].asInt())
        assertFalse(listed.has("trainerIds"))
        assertFalse(listed.has("primaryTrainerId"))
        assertEquals(HttpStatusCode.OK, client.post("$coursePath/archive") { bearerAuth("trainer") }.status)
        assertEquals(0, mapper.readTree(client.get(filtered).bodyAsText())["items"].size())
    }

    @Test
    fun `invalid filters and publication payloads are rejected`() = testApplication {
        application {
            nexoraSaasModule(
                config, accessTokenVerifier = verifier,
                changeCoursePublication = ChangeCoursePublication(repository),
                listPublicCourses = catalog,
            )
        }

        for (query in listOf("limit=0", "offset=-1", "minPriceMinor=1", "currency=ZZZ", "categoryId=bad")) {
            assertEquals(HttpStatusCode.BadRequest, client.get("$catalogPath?$query").status)
        }
        for (body in listOf("""{"visibility":"unknown"}""", """{"visibility":"public","priceMinor":-1}""")) {
            val response = client.post("$coursePath/publish") {
                bearerAuth("trainer")
                contentType(ContentType.Application.Json)
                setBody(body)
            }
            assertEquals(HttpStatusCode.BadRequest, response.status)
        }
        assertEquals(initial, saved)
    }
}
