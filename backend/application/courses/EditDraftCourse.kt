package com.nexora.backend.application.courses

import com.nexora.backend.application.multitenant.DomainValidationException
import com.nexora.backend.application.multitenant.ForbiddenOperationException
import com.nexora.backend.application.multitenant.ValidationViolation
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.courses.Course
import com.nexora.backend.domain.courses.CourseStatus
import com.nexora.backend.domain.multitenant.CompanyRole
import com.nexora.backend.domain.multitenant.CompanyStatus
import com.nexora.backend.domain.multitenant.MembershipStatus
import java.util.UUID

data class DraftCourseEditAccess(
    val companyStatus: CompanyStatus,
    val role: CompanyRole,
    val membershipStatus: MembershipStatus,
    val assignedToCourse: Boolean,
)

interface DraftCourseEditor {
    /**
     * Resolve the course and the actor's current access within the requested company, then
     * save the change returned by [edit] in the same transaction. Return null if the
     * course or access does not exist or the edit is denied, without changing any record.
     */
    suspend fun editIfAuthorized(
        principal: AuthenticatedPrincipal,
        companyId: UUID,
        courseId: UUID,
        edit: (Course, DraftCourseEditAccess) -> Course?,
    ): Course?
}

class EditDraftCourse(private val editor: DraftCourseEditor) {
    suspend fun execute(
        principal: AuthenticatedPrincipal,
        companyId: UUID,
        courseId: UUID,
        title: String,
    ): Course {
        val normalizedTitle = title.trim()
        if (normalizedTitle.isEmpty()) {
            throw DomainValidationException(
                violations = listOf(ValidationViolation("title", "must_not_be_blank")),
                message = "Course title must not be blank",
            )
        }

        return editor.editIfAuthorized(principal, companyId, courseId) { course, access ->
            val canEdit = course.id == courseId &&
                course.companyId == companyId &&
                course.status == CourseStatus.DRAFT &&
                access.companyStatus == CompanyStatus.ACTIVE &&
                access.membershipStatus == MembershipStatus.ACTIVE &&
                ((access.role == CompanyRole.TRAINER && access.assignedToCourse) ||
                    access.role == CompanyRole.COMPANY_ADMIN)

            if (canEdit) course.copy(title = normalizedTitle) else null
        } ?: throw ForbiddenOperationException(
            code = "course_edit_forbidden",
            message = "Editing a draft requires an active trainer assignment or company admin role",
        )
    }
}
