package com.nexora.backend

import com.nexora.backend.application.courses.CreateDraftCourse
import com.nexora.backend.application.courses.DraftCourseRepository
import com.nexora.backend.application.multitenant.DomainValidationException
import com.nexora.backend.application.multitenant.ForbiddenOperationException
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.courses.Course
import com.nexora.backend.domain.courses.CourseStatus
import com.nexora.backend.domain.multitenant.CompanyRole
import com.nexora.backend.domain.multitenant.CompanyStatus
import com.nexora.backend.domain.multitenant.MembershipStatus
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

class CreateDraftCourseTest {
    private val companyA = UUID.randomUUID()
    private val companyB = UUID.randomUUID()
    private val actor = AuthenticatedPrincipal(
        userId = UUID.randomUUID(),
        issuer = "https://auth.example.test",
        audience = "authenticated",
        expiresAt = Instant.parse("2030-01-01T00:00:00Z"),
    )

    @Test
    fun `active trainer creates a draft in their company and is assigned to it`() = runBlocking {
        val repository = repository()

        val draft = CreateDraftCourse(repository).execute(actor, companyA, "  Kotlin básico  ")

        assertEquals(companyA, draft.companyId)
        assertEquals("Kotlin básico", draft.title)
        assertEquals(CourseStatus.DRAFT, draft.status)
        assertEquals(listOf(draft to actor.userId), repository.saved)
    }

    @Test
    fun `active company admin creates a draft in their company`() = runBlocking {
        val repository = repository(role = CompanyRole.COMPANY_ADMIN)

        val draft = CreateDraftCourse(repository).execute(actor, companyA, "Fundamentos")

        assertEquals(CourseStatus.DRAFT, draft.status)
        assertEquals(listOf(draft to actor.userId), repository.saved)
    }

    @Test
    fun `company admin cannot create a draft in another company`() = runBlocking {
        val repository = repository(role = CompanyRole.COMPANY_ADMIN)

        assertFailsWith<ForbiddenOperationException> {
            CreateDraftCourse(repository).execute(actor, companyB, "Kotlin")
        }
        assertTrue(repository.saved.isEmpty())
    }

    @Test
    fun `trainer cannot create a draft in another company`() = runBlocking {
        val repository = repository()

        assertFailsWith<ForbiddenOperationException> {
            CreateDraftCourse(repository).execute(actor, companyB, "Kotlin")
        }
        assertTrue(repository.saved.isEmpty())
    }

    @Test
    fun `other roles and inactive memberships or companies cannot create a draft`() = runBlocking {
        val denied = listOf(
            repository(role = CompanyRole.MEMBER),
            repository(role = CompanyRole.COMPANY_ADMIN, membershipStatus = MembershipStatus.SUSPENDED),
            repository(role = CompanyRole.COMPANY_ADMIN, companyStatus = CompanyStatus.SUSPENDED),
            repository(membershipStatus = MembershipStatus.SUSPENDED),
            repository(membershipStatus = MembershipStatus.INVITED),
            repository(companyStatus = CompanyStatus.SUSPENDED),
        )

        for (repository in denied) {
            assertFailsWith<ForbiddenOperationException> {
                CreateDraftCourse(repository).execute(actor, companyA, "Kotlin")
            }
            assertTrue(repository.saved.isEmpty())
        }
    }

    @Test
    fun `blank titles are rejected before calling the repository`() = runBlocking {
        val repository = repository()

        assertFailsWith<DomainValidationException> {
            CreateDraftCourse(repository).execute(actor, companyA, "  ")
        }
        assertEquals(0, repository.calls)
        assertTrue(repository.saved.isEmpty())
    }

    @Test
    fun `persistence failure is propagated and no successful draft is returned`() = runBlocking {
        val storageError = IllegalStateException("Course persistence unavailable")
        val repository = object : DraftCourseRepository {
            override suspend fun saveIfAuthorized(
                draft: Course,
                principal: AuthenticatedPrincipal,
                authorize: (CompanyStatus, CompanyRole, MembershipStatus) -> Boolean,
            ): Boolean {
                assertTrue(authorize(CompanyStatus.ACTIVE, CompanyRole.TRAINER, MembershipStatus.ACTIVE))
                throw storageError
            }
        }

        val error = assertFailsWith<IllegalStateException> {
            CreateDraftCourse(repository).execute(actor, companyA, "Kotlin")
        }
        assertSame(storageError, error)
    }

    private fun repository(
        role: CompanyRole = CompanyRole.TRAINER,
        membershipStatus: MembershipStatus = MembershipStatus.ACTIVE,
        companyStatus: CompanyStatus = CompanyStatus.ACTIVE,
    ) = InMemoryDraftCourseRepository(companyA, actor.userId, role, membershipStatus, companyStatus)

    private class InMemoryDraftCourseRepository(
        private val companyId: UUID,
        private val userId: UUID,
        private val role: CompanyRole,
        private val membershipStatus: MembershipStatus,
        private val companyStatus: CompanyStatus,
    ) : DraftCourseRepository {
        val saved = mutableListOf<Pair<Course, UUID>>()
        var calls = 0
            private set

        override suspend fun saveIfAuthorized(
            draft: Course,
            principal: AuthenticatedPrincipal,
            authorize: (CompanyStatus, CompanyRole, MembershipStatus) -> Boolean,
        ): Boolean {
            calls++
            if (draft.companyId != companyId || principal.userId != userId ||
                !authorize(companyStatus, role, membershipStatus)
            ) {
                return false
            }

            saved += draft to principal.userId
            return true
        }
    }
}
