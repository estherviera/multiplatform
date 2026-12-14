package com.nexora.backend.application.courses

import com.nexora.backend.application.multitenant.DomainValidationException
import com.nexora.backend.application.multitenant.ForbiddenOperationException
import com.nexora.backend.application.multitenant.ValidationViolation
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.courses.CourseStatus
import com.nexora.backend.domain.courses.DraftCourseDetails
import com.nexora.backend.domain.multitenant.CompanyRole
import com.nexora.backend.domain.multitenant.CompanyStatus
import com.nexora.backend.domain.multitenant.MembershipStatus
import java.util.UUID

sealed interface DraftCourseChange {
    data class Classify(val categoryId: UUID?, val topicIds: Set<UUID>) : DraftCourseChange
    data class AssignTrainer(val userId: UUID) : DraftCourseChange
    data class RemoveTrainer(val userId: UUID) : DraftCourseChange
    data class SetPrimaryTrainer(val userId: UUID) : DraftCourseChange
}

data class DraftCourseManagementContext(
    val draft: DraftCourseDetails,
    val access: DraftCourseEditAccess,
    val classificationAvailable: Boolean = false,
    val targetIsActiveTrainer: Boolean = false,
)

interface DraftCourseManagementRepository {
    /**
     * Resolve the draft, current actor access and the references needed for [change] in the
     * requested company. Validate them and save the update in the same transaction, serializing
     * concurrent changes to the draft. Return null if the draft or access is unavailable or
     * [update] denies the operation.
     */
    suspend fun updateDraft(
        principal: AuthenticatedPrincipal,
        companyId: UUID,
        courseId: UUID,
        change: DraftCourseChange,
        update: (DraftCourseManagementContext) -> DraftCourseDetails?,
    ): DraftCourseDetails?
}

class ManageDraftCourse(private val repository: DraftCourseManagementRepository) {
    suspend fun execute(
        principal: AuthenticatedPrincipal,
        companyId: UUID,
        courseId: UUID,
        change: DraftCourseChange,
    ): DraftCourseDetails = repository.updateDraft(principal, companyId, courseId, change) { context ->
        val (draft, access) = context
        // Classification and removals stay draft-only. Assigning trainers and replacing the primary
        // trainer are also allowed on published courses, so a company admin can recover a course whose
        // primary trainer left; otherwise nobody could archive it.
        val allowedStatuses = when (change) {
            is DraftCourseChange.AssignTrainer, is DraftCourseChange.SetPrimaryTrainer ->
                setOf(CourseStatus.DRAFT, CourseStatus.PUBLISHED)
            else -> setOf(CourseStatus.DRAFT)
        }
        if (draft.course.id != courseId || draft.course.companyId != companyId ||
            draft.course.status !in allowedStatuses || access.companyStatus != CompanyStatus.ACTIVE ||
            access.membershipStatus != MembershipStatus.ACTIVE
        ) return@updateDraft null

        when (change) {
            is DraftCourseChange.Classify -> {
                val organizer = access.role == CompanyRole.COMPANY_ADMIN
                val trainer = access.role == CompanyRole.TRAINER && principal.userId in draft.trainerIds
                if (!organizer && !trainer) return@updateDraft null
                if (!context.classificationAvailable) invalid("classification", "reference_not_available")
                draft.copy(categoryId = change.categoryId, topicIds = change.topicIds.toSet())
            }
            is DraftCourseChange.AssignTrainer -> {
                if (access.role != CompanyRole.COMPANY_ADMIN) return@updateDraft null
                if (!context.targetIsActiveTrainer) invalid("trainerId", "active_trainer_required")
                draft.copy(trainerIds = draft.trainerIds + change.userId)
            }
            is DraftCourseChange.RemoveTrainer -> {
                if (access.role != CompanyRole.COMPANY_ADMIN) return@updateDraft null
                draft.copy(
                    trainerIds = draft.trainerIds - change.userId,
                    primaryTrainerId = draft.primaryTrainerId?.takeUnless { it == change.userId },
                )
            }
            is DraftCourseChange.SetPrimaryTrainer -> {
                if (access.role != CompanyRole.COMPANY_ADMIN) return@updateDraft null
                if (change.userId !in draft.trainerIds || !context.targetIsActiveTrainer) {
                    invalid("trainerId", "active_assigned_trainer_required")
                }
                draft.copy(primaryTrainerId = change.userId)
            }
        }
    } ?: throw ForbiddenOperationException(
        code = "draft_management_forbidden",
        message = "Access to manage this draft is required",
    )

    private fun invalid(field: String, reason: String): Nothing =
        throw DomainValidationException(listOf(ValidationViolation(field, reason)))
}
