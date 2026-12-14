package com.nexora.backend.application.courses

import com.nexora.backend.application.multitenant.DomainValidationException
import com.nexora.backend.application.multitenant.ForbiddenOperationException
import com.nexora.backend.application.multitenant.ValidationViolation
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.courses.Course
import com.nexora.backend.domain.multitenant.CompanyRole
import com.nexora.backend.domain.multitenant.CompanyStatus
import com.nexora.backend.domain.multitenant.MembershipStatus
import java.util.UUID

interface DraftCourseRepository {
    /**
     * In one transaction, resolve the company and the actor's membership in it.
     * If both exist and authorize accepts their state, insert the draft and, when the
     * creator is a trainer, assign them to it. A company admin is not assigned as trainer. On denial or failure, leave both records untouched.
     */
    suspend fun saveIfAuthorized(
        draft: Course,
        principal: AuthenticatedPrincipal,
        authorize: (CompanyStatus, CompanyRole, MembershipStatus) -> Boolean,
    ): Boolean
}

class CreateDraftCourse(private val repository: DraftCourseRepository) {
    suspend fun execute(principal: AuthenticatedPrincipal, companyId: UUID, title: String): Course {
        val normalizedTitle = title.trim()
        if (normalizedTitle.isEmpty()) {
            throw DomainValidationException(
                violations = listOf(ValidationViolation("title", "must_not_be_blank")),
                message = "Course title must not be blank",
            )
        }

        val draft = Course(UUID.randomUUID(), companyId, normalizedTitle)
        val saved = repository.saveIfAuthorized(draft, principal) { companyStatus, role, membershipStatus ->
            companyStatus == CompanyStatus.ACTIVE &&
                (role == CompanyRole.TRAINER || role == CompanyRole.COMPANY_ADMIN) &&
                membershipStatus == MembershipStatus.ACTIVE
        }
        if (!saved) {
            throw ForbiddenOperationException(
                code = "course_creation_forbidden",
                message = "An active trainer or company admin membership is required to create a course",
            )
        }
        return draft
    }
}
