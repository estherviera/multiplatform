package com.nexora.backend

import com.nexora.backend.application.courses.CatalogCourseCandidate
import com.nexora.backend.application.courses.CatalogFilters
import com.nexora.backend.application.courses.ChangeCoursePublication
import com.nexora.backend.application.courses.CoursePublicationChange
import com.nexora.backend.application.courses.CoursePublicationContext
import com.nexora.backend.application.courses.CoursePublicationRepository
import com.nexora.backend.application.courses.DraftCourseEditAccess
import com.nexora.backend.application.courses.ListPublicCourses
import com.nexora.backend.application.courses.PublicCatalogCourse
import com.nexora.backend.application.multitenant.DomainConflictException
import com.nexora.backend.application.multitenant.ForbiddenOperationException
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.courses.Course
import com.nexora.backend.domain.courses.CourseStatus
import com.nexora.backend.domain.courses.CourseVisibility
import com.nexora.backend.domain.courses.DraftCourseDetails
import com.nexora.backend.domain.multitenant.CompanyRole
import com.nexora.backend.domain.multitenant.CompanyStatus
import com.nexora.backend.domain.multitenant.MembershipStatus
import com.nexora.backend.domain.multitenant.PageRequest
import java.time.Instant
import java.util.Currency
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CoursePublicationAndCatalogTest {
    private val company = UUID(0, 100)
    private val category = UUID(0, 101)
    private val topic = UUID(0, 102)
    private val trainer = UUID(0, 103)
    private val collaborator = UUID(0, 104)
    private val eur = Currency.getInstance("EUR")
    private val draft = DraftCourseDetails(
        course = Course(UUID(0, 1), company, "Curso"),
        trainerIds = setOf(trainer, collaborator),
        primaryTrainerId = trainer,
    )

    @Test
    fun `publishing and archiving immediately change public catalog visibility`() = runBlocking {
        val repository = InMemoryPublicationRepository(draft)
        val catalog = ListPublicCourses {
            val current = repository.saved
            listOf(candidate(1, status = current.course.status, visibility = current.course.visibility))
        }

        assertTrue(catalog.execute().items.isEmpty())
        val published = change(repository, CoursePublicationChange.Publish(CourseVisibility.PUBLIC))
        assertEquals(CourseStatus.PUBLISHED, published.course.status)
        assertEquals(listOf(draft.course.id), catalog.execute().items.map { it.id })

        val archived = change(repository, CoursePublicationChange.Archive)
        assertEquals(CourseStatus.ARCHIVED, archived.course.status)
        assertTrue(catalog.execute().items.isEmpty())
        assertFailsWith<DomainConflictException> {
            change(repository, CoursePublicationChange.Publish(CourseVisibility.PUBLIC))
        }
        assertEquals(archived, repository.saved)
    }

    @Test
    fun `publication requires a designated and active primary trainer`() = runBlocking {
        val missing = InMemoryPublicationRepository(draft.copy(primaryTrainerId = null))
        val inactive = InMemoryPublicationRepository(draft, primaryActive = false)
        for (repository in listOf(missing, inactive)) {
            val before = repository.saved
            val error = assertFailsWith<DomainConflictException> {
                change(repository, CoursePublicationChange.Publish(CourseVisibility.PUBLIC))
            }
            assertEquals("active_primary_trainer_required", error.code)
            assertEquals(before, repository.saved)
        }
    }

    @Test
    fun `the company admin publishes and archives without a primary trainer`() = runBlocking {
        val organizer = UUID(0, 105)
        val withoutTutor = draft.copy(trainerIds = emptySet(), primaryTrainerId = null)
        val repository = InMemoryPublicationRepository(
            withoutTutor, primaryActive = false, roles = mapOf(organizer to CompanyRole.COMPANY_ADMIN),
        )
        val published = change(repository, CoursePublicationChange.Publish(CourseVisibility.PUBLIC), actor = organizer)
        assertEquals(CourseStatus.PUBLISHED, published.course.status)
        assertEquals(null, published.primaryTrainerId)
        assertTrue(published.trainerIds.isEmpty())
        val archived = change(repository, CoursePublicationChange.Archive, actor = organizer)
        assertEquals(CourseStatus.ARCHIVED, archived.course.status)
    }

    @Test
    fun `members and organizers of another company cannot publish`() = runBlocking {
        val organizer = UUID(0, 105)
        val client = UUID(0, 106)
        val repository = InMemoryPublicationRepository(
            draft, roles = mapOf(organizer to CompanyRole.COMPANY_ADMIN, client to CompanyRole.MEMBER),
        )
        assertFailsWith<ForbiddenOperationException> {
            change(repository, CoursePublicationChange.Publish(CourseVisibility.PUBLIC), actor = client)
        }
        assertFailsWith<ForbiddenOperationException> {
            change(repository, CoursePublicationChange.Publish(CourseVisibility.PUBLIC), actor = organizer, companyId = UUID(0, 999))
        }
        assertEquals(draft, repository.saved)
    }

    @Test
    fun `publishing requires a usable latest revision for organizers and trainers`() = runBlocking {
        val organizer = UUID(0, 105)
        val repository = InMemoryPublicationRepository(
            draft, revisionUsable = false, roles = mapOf(organizer to CompanyRole.COMPANY_ADMIN),
        )
        for (actor in listOf(organizer, trainer)) {
            val error = assertFailsWith<DomainConflictException> {
                change(repository, CoursePublicationChange.Publish(CourseVisibility.PUBLIC), actor = actor)
            }
            assertEquals("course_revision_required", error.code)
        }
        assertEquals(draft, repository.saved)
    }

    @Test
    fun `collaborators and another company's requests cannot publish`() = runBlocking {
        val repository = InMemoryPublicationRepository(draft)
        assertFailsWith<ForbiddenOperationException> {
            change(repository, CoursePublicationChange.Publish(CourseVisibility.PUBLIC), actor = collaborator)
        }
        assertFailsWith<ForbiddenOperationException> {
            change(repository, CoursePublicationChange.Publish(CourseVisibility.PUBLIC), companyId = UUID(0, 999))
        }
        assertEquals(draft, repository.saved)
    }

    @Test
    fun `only published public courses from active companies appear`() = runBlocking {
        val catalog = ListPublicCourses {
            listOf(
                candidate(1),
                candidate(2, status = CourseStatus.DRAFT),
                candidate(3, status = CourseStatus.ARCHIVED),
                candidate(4, visibility = CourseVisibility.PRIVATE),
                candidate(5, visibility = CourseVisibility.UNLISTED),
                candidate(6, companyStatus = CompanyStatus.SUSPENDED),
            )
        }

        assertEquals(listOf(UUID(0, 1)), catalog.execute().items.map { it.id })
    }

    @Test
    fun `combined filters run before deterministic pagination and exclude other currencies`() = runBlocking {
        val catalog = ListPublicCourses {
            listOf(
                candidate(9, price = 100),
                candidate(1, price = 100),
                candidate(2, companyId = UUID(0, 999)),
                candidate(3, categoryId = null),
                candidate(4, topicIds = emptySet()),
                candidate(5, price = 201),
                candidate(6, currency = Currency.getInstance("USD")),
                candidate(7, price = 99),
                candidate(8, price = 200),
            )
        }
        val filters = CatalogFilters(company, category, topic, eur, 100, 200)
        val first = catalog.execute(filters, PageRequest(limit = 2))
        val next = catalog.execute(filters, PageRequest(limit = 2, offset = 2))

        assertEquals(listOf(UUID(0, 1), UUID(0, 8)), first.items.map { it.id })
        assertTrue(first.hasMore)
        assertEquals(listOf(UUID(0, 9)), next.items.map { it.id })
        assertFalse(next.hasMore)
        assertTrue(catalog.execute(filters, PageRequest(limit = 2, offset = 3)).items.isEmpty())
        assertFailsWith<IllegalArgumentException> { CatalogFilters(minimumPriceMinor = 100) }
        assertFailsWith<IllegalArgumentException> {
            CatalogFilters(currency = eur, minimumPriceMinor = 200, maximumPriceMinor = 100)
        }
        Unit
    }

    private fun candidate(
        id: Long,
        status: CourseStatus = CourseStatus.PUBLISHED,
        visibility: CourseVisibility = CourseVisibility.PUBLIC,
        companyStatus: CompanyStatus = CompanyStatus.ACTIVE,
        companyId: UUID = company,
        categoryId: UUID? = category,
        topicIds: Set<UUID> = setOf(topic),
        price: Long = 100,
        currency: Currency = eur,
    ) = CatalogCourseCandidate(
        PublicCatalogCourse(UUID(0, id), companyId, "Curso $id", categoryId, topicIds, price, currency),
        status, visibility, companyStatus,
    )

    private suspend fun change(
        repository: InMemoryPublicationRepository,
        change: CoursePublicationChange,
        actor: UUID = trainer,
        companyId: UUID = company,
    ): DraftCourseDetails {
        val principal = AuthenticatedPrincipal(
            userId = actor,
            issuer = "https://auth.example.test",
            audience = "authenticated",
            expiresAt = Instant.parse("2030-01-01T00:00:00Z"),
        )
        return ChangeCoursePublication(repository).execute(principal, companyId, draft.course.id, change)
    }

    private class InMemoryPublicationRepository(
        initial: DraftCourseDetails,
        private val primaryActive: Boolean = true,
        private val revisionUsable: Boolean = true,
        private val roles: Map<UUID, CompanyRole> = emptyMap(),
    ) : CoursePublicationRepository {
        var saved = initial
            private set

        override suspend fun transition(
            principal: AuthenticatedPrincipal,
            companyId: UUID,
            courseId: UUID,
            update: (CoursePublicationContext) -> DraftCourseDetails?,
        ): DraftCourseDetails? {
            if (saved.course.companyId != companyId || saved.course.id != courseId) return null
            val access = DraftCourseEditAccess(
                CompanyStatus.ACTIVE, roles[principal.userId] ?: CompanyRole.TRAINER, MembershipStatus.ACTIVE,
                principal.userId in saved.trainerIds,
            )
            val updated = update(CoursePublicationContext(saved, access, primaryActive, revisionUsable)) ?: return null
            saved = updated
            return updated
        }
    }
}
