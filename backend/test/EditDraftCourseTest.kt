package com.nexora.backend

import com.nexora.backend.application.courses.DraftCourseEditAccess
import com.nexora.backend.application.courses.DraftCourseEditor
import com.nexora.backend.application.courses.EditDraftCourse
import com.nexora.backend.application.multitenant.DomainValidationException
import com.nexora.backend.application.multitenant.ForbiddenOperationException
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.courses.Course
import com.nexora.backend.domain.multitenant.CompanyRole
import com.nexora.backend.domain.multitenant.CompanyStatus
import com.nexora.backend.domain.multitenant.MembershipStatus
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class EditDraftCourseTest {
    private val draft = Course(UUID.randomUUID(), UUID.randomUUID(), "Original")
    private val trainer = AuthenticatedPrincipal(
        userId = UUID.randomUUID(),
        issuer = "https://auth.example.test",
        audience = "authenticated",
        expiresAt = Instant.parse("2030-01-01T00:00:00Z"),
    )
    private val activeTrainer = DraftCourseEditAccess(
        companyStatus = CompanyStatus.ACTIVE,
        role = CompanyRole.TRAINER,
        membershipStatus = MembershipStatus.ACTIVE,
        assignedToCourse = true,
    )

    @Test
    fun `assigned active trainer can change only the draft title`() = runBlocking {
        val editor = InMemoryEditor(activeTrainer)

        val updated = EditDraftCourse(editor).execute(trainer, draft.companyId, draft.id, "  Kotlin básico  ")

        assertEquals(draft.copy(title = "Kotlin básico"), updated)
        assertEquals(updated, editor.saved)
    }

    @Test
    fun `active company admin edits the draft title without an assignment`() = runBlocking {
        val editor = InMemoryEditor(activeTrainer.copy(role = CompanyRole.COMPANY_ADMIN, assignedToCourse = false))

        val updated = EditDraftCourse(editor).execute(trainer, draft.companyId, draft.id, "Fundamentos UX/UI")

        assertEquals(draft.copy(title = "Fundamentos UX/UI"), updated)
    }

    @Test
    fun `active trainer in the same company without an assignment cannot edit`() = runBlocking {
        val editor = InMemoryEditor(activeTrainer.copy(assignedToCourse = false))

        val error = assertFailsWith<ForbiddenOperationException> {
            EditDraftCourse(editor).execute(trainer, draft.companyId, draft.id, "Blocked")
        }

        assertEquals("course_edit_forbidden", error.code)
        assertEquals(draft, editor.saved)
    }

    @Test
    fun `assignment alone does not permit editing when the role or status changes`() = runBlocking {
        val denied = listOf(
            activeTrainer.copy(role = CompanyRole.MEMBER),
            activeTrainer.copy(role = CompanyRole.COMPANY_ADMIN, membershipStatus = MembershipStatus.SUSPENDED),
            activeTrainer.copy(membershipStatus = MembershipStatus.SUSPENDED),
            activeTrainer.copy(companyStatus = CompanyStatus.SUSPENDED),
        )

        for (access in denied) {
            val editor = InMemoryEditor(access)
            assertFailsWith<ForbiddenOperationException> {
                EditDraftCourse(editor).execute(trainer, draft.companyId, draft.id, "Blocked")
            }
            assertEquals(draft, editor.saved)
        }
    }

    @Test
    fun `course cannot be edited through another company`() = runBlocking {
        val editor = InMemoryEditor(activeTrainer)

        assertFailsWith<ForbiddenOperationException> {
            EditDraftCourse(editor).execute(trainer, UUID.randomUUID(), draft.id, "Blocked")
        }
        assertEquals(draft, editor.saved)
    }

    @Test
    fun `blank titles are rejected before reaching persistence`() = runBlocking {
        val editor = InMemoryEditor(activeTrainer)

        assertFailsWith<DomainValidationException> {
            EditDraftCourse(editor).execute(trainer, draft.companyId, draft.id, "  ")
        }
        assertEquals(0, editor.calls)
        assertEquals(draft, editor.saved)
    }

    private inner class InMemoryEditor(private val access: DraftCourseEditAccess) : DraftCourseEditor {
        var saved = draft
            private set
        var calls = 0
            private set

        override suspend fun editIfAuthorized(
            principal: AuthenticatedPrincipal,
            companyId: UUID,
            courseId: UUID,
            edit: (Course, DraftCourseEditAccess) -> Course?,
        ): Course? {
            calls++
            assertEquals(trainer, principal)
            if (saved.companyId != companyId || saved.id != courseId) return null
            val updated = edit(saved, access) ?: return null
            saved = updated
            return updated
        }
    }
}
