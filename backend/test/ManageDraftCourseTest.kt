package com.nexora.backend

import com.nexora.backend.application.courses.DraftCourseChange
import com.nexora.backend.application.courses.DraftCourseEditAccess
import com.nexora.backend.application.courses.DraftCourseManagementContext
import com.nexora.backend.application.courses.DraftCourseManagementRepository
import com.nexora.backend.application.courses.ManageDraftCourse
import com.nexora.backend.application.multitenant.DomainValidationException
import com.nexora.backend.application.multitenant.ForbiddenOperationException
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.courses.Course
import com.nexora.backend.domain.courses.CourseStatus
import com.nexora.backend.domain.courses.DraftCourseDetails
import com.nexora.backend.domain.multitenant.CompanyRole
import com.nexora.backend.domain.multitenant.CompanyStatus
import com.nexora.backend.domain.multitenant.MembershipStatus
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class ManageDraftCourseTest {
    private val assigned = UUID.randomUUID()
    private val candidate = UUID.randomUUID()
    private val category = UUID.randomUUID()
    private val topic = UUID.randomUUID()
    private val draft = DraftCourseDetails(
        course = Course(UUID.randomUUID(), UUID.randomUUID(), "Curso"),
        trainerIds = setOf(assigned),
    )

    @Test
    fun `assigned trainer can classify the draft with available references`() = runBlocking {
        val repository = InMemoryRepository(CompanyRole.TRAINER)
        val result = manage(repository, DraftCourseChange.Classify(category, setOf(topic)), assigned)

        assertEquals(draft.copy(categoryId = category, topicIds = setOf(topic)), result)
        assertEquals(result, repository.saved)
    }

    @Test
    fun `company admin classifies a draft without an assignment but a member cannot`() = runBlocking {
        val admin = InMemoryRepository(CompanyRole.COMPANY_ADMIN)
        val result = manage(admin, DraftCourseChange.Classify(category, setOf(topic)), candidate)
        assertEquals(draft.copy(categoryId = category, topicIds = setOf(topic)), result)

        val member = InMemoryRepository(CompanyRole.MEMBER)
        assertFailsWith<ForbiddenOperationException> {
            manage(member, DraftCourseChange.Classify(category, setOf(topic)), candidate)
        }
        assertEquals(draft, member.saved)
    }

    @Test
    fun `classification rejects an unassigned trainer and unavailable references`() = runBlocking {
        val repository = InMemoryRepository(CompanyRole.TRAINER)
        assertFailsWith<ForbiddenOperationException> {
            manage(repository, DraftCourseChange.Classify(category, setOf(topic)), candidate)
        }
        assertFailsWith<DomainValidationException> {
            manage(repository, DraftCourseChange.Classify(UUID.randomUUID(), setOf(topic)), assigned)
        }
        assertEquals(draft, repository.saved)
    }

    @Test
    fun `company admin assigns once and can replace and remove the primary trainer`() = runBlocking {
        val repository = InMemoryRepository(CompanyRole.COMPANY_ADMIN)
        val assign = DraftCourseChange.AssignTrainer(candidate)
        assertEquals(setOf(assigned, candidate), manage(repository, assign).trainerIds)
        assertEquals(setOf(assigned, candidate), manage(repository, assign).trainerIds)
        assertEquals(assigned, manage(repository, DraftCourseChange.SetPrimaryTrainer(assigned)).primaryTrainerId)
        assertEquals(candidate, manage(repository, DraftCourseChange.SetPrimaryTrainer(candidate)).primaryTrainerId)

        val result = manage(repository, DraftCourseChange.RemoveTrainer(candidate))
        assertEquals(setOf(assigned), result.trainerIds)
        assertNull(result.primaryTrainerId)
    }

    @Test
    fun `foreign or inactive trainers cannot be assigned and unassigned trainers cannot be primary`() = runBlocking {
        val repository = InMemoryRepository(CompanyRole.COMPANY_ADMIN)
        assertFailsWith<DomainValidationException> {
            manage(repository, DraftCourseChange.AssignTrainer(UUID.randomUUID()))
        }
        assertFailsWith<DomainValidationException> {
            manage(repository, DraftCourseChange.SetPrimaryTrainer(candidate))
        }
        val inactive = InMemoryRepository(CompanyRole.COMPANY_ADMIN, activeTrainers = emptySet())
        assertFailsWith<DomainValidationException> {
            manage(inactive, DraftCourseChange.SetPrimaryTrainer(assigned))
        }
        assertEquals(draft, repository.saved)
        assertEquals(draft, inactive.saved)
    }

    @Test
    fun `trainer cannot administer assignments and admin cannot edit a draft from another company`() = runBlocking {
        val trainer = InMemoryRepository(CompanyRole.TRAINER)
        assertFailsWith<ForbiddenOperationException> {
            manage(trainer, DraftCourseChange.AssignTrainer(candidate), assigned)
        }
        val admin = InMemoryRepository(CompanyRole.COMPANY_ADMIN)
        assertFailsWith<ForbiddenOperationException> {
            manage(admin, DraftCourseChange.AssignTrainer(candidate), companyId = UUID.randomUUID())
        }
        assertEquals(draft, trainer.saved)
        assertEquals(draft, admin.saved)
    }

    private suspend fun manage(
        repository: InMemoryRepository,
        change: DraftCourseChange,
        actor: UUID = UUID.randomUUID(),
        companyId: UUID = draft.course.companyId,
    ): DraftCourseDetails {
        val principal = AuthenticatedPrincipal(
            userId = actor,
            issuer = "https://auth.example.test",
            audience = "authenticated",
            expiresAt = Instant.parse("2030-01-01T00:00:00Z"),
        )
        return ManageDraftCourse(repository).execute(principal, companyId, draft.course.id, change)
    }

    @Test
    fun `company admin replaces the primary trainer of a published course but cannot reclassify it`(): Unit = runBlocking {
        val published = draft.copy(
            course = draft.course.copy(status = CourseStatus.PUBLISHED),
            primaryTrainerId = assigned,
        )
        val admin = InMemoryRepository(CompanyRole.COMPANY_ADMIN, initial = published)
        manage(admin, DraftCourseChange.AssignTrainer(candidate))
        val replaced = manage(admin, DraftCourseChange.SetPrimaryTrainer(candidate))
        assertEquals(candidate, replaced.primaryTrainerId)
        assertEquals(CourseStatus.PUBLISHED, replaced.course.status)

        assertFailsWith<ForbiddenOperationException> {
            manage(admin, DraftCourseChange.RemoveTrainer(assigned))
        }
        val trainer = InMemoryRepository(CompanyRole.TRAINER, initial = published)
        assertFailsWith<ForbiddenOperationException> {
            manage(trainer, DraftCourseChange.Classify(category, setOf(topic)), assigned)
        }
        val archived = InMemoryRepository(
            CompanyRole.COMPANY_ADMIN,
            initial = published.copy(course = published.course.copy(status = CourseStatus.ARCHIVED)),
        )
        assertFailsWith<ForbiddenOperationException> {
            manage(archived, DraftCourseChange.SetPrimaryTrainer(assigned))
        }
    }

    private inner class InMemoryRepository(
        private val role: CompanyRole,
        private val activeTrainers: Set<UUID> = setOf(assigned, candidate),
        initial: DraftCourseDetails = draft,
    ) : DraftCourseManagementRepository {
        var saved = initial
            private set

        override suspend fun updateDraft(
            principal: AuthenticatedPrincipal,
            companyId: UUID,
            courseId: UUID,
            change: DraftCourseChange,
            update: (DraftCourseManagementContext) -> DraftCourseDetails?,
        ): DraftCourseDetails? {
            if (saved.course.companyId != companyId || saved.course.id != courseId) return null
            val target = when (change) {
                is DraftCourseChange.AssignTrainer -> change.userId
                is DraftCourseChange.SetPrimaryTrainer -> change.userId
                else -> null
            }
            val context = DraftCourseManagementContext(
                draft = saved,
                access = DraftCourseEditAccess(
                    CompanyStatus.ACTIVE, role, MembershipStatus.ACTIVE, principal.userId in saved.trainerIds,
                ),
                classificationAvailable = change is DraftCourseChange.Classify &&
                    (change.categoryId == null || change.categoryId == category) &&
                    change.topicIds.all { it == topic },
                targetIsActiveTrainer = target in activeTrainers,
            )
            val updated = update(context) ?: return null
            saved = updated
            return updated
        }
    }
}
