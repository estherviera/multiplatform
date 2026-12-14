package com.nexora.backend.application.courses

import com.nexora.backend.application.multitenant.DomainConflictException
import com.nexora.backend.application.multitenant.ForbiddenOperationException
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.courses.CourseStatus
import com.nexora.backend.domain.courses.CourseVisibility
import com.nexora.backend.domain.courses.DraftCourseDetails
import com.nexora.backend.domain.multitenant.CompanyRole
import com.nexora.backend.domain.multitenant.CompanyStatus
import com.nexora.backend.domain.multitenant.MembershipStatus
import java.util.Currency
import java.util.UUID

sealed interface CoursePublicationChange {
    data class Publish(
        val visibility: CourseVisibility,
        val priceMinor: Long = 0,
        val currency: Currency = Currency.getInstance("EUR"),
    ) : CoursePublicationChange {
        init {
            require(priceMinor >= 0) { "Price cannot be negative" }
        }
    }
    data object Archive : CoursePublicationChange
}

data class CoursePublicationContext(
    val details: DraftCourseDetails,
    val access: DraftCourseEditAccess,
    val primaryTrainerActive: Boolean,
    /** The latest revision (the one enrollments pin) has at least one lesson. */
    val latestRevisionUsable: Boolean,
)

interface CoursePublicationRepository {
    /** Resolve company-scoped access and save the transition in the same serialized transaction. */
    suspend fun transition(
        principal: AuthenticatedPrincipal,
        companyId: UUID,
        courseId: UUID,
        update: (CoursePublicationContext) -> DraftCourseDetails?,
    ): DraftCourseDetails?
}

/**
 * Publication and archiving inside a company. Two explicit roles may do it:
 * - the company admin (organizer), for any course of the company, without a primary trainer;
 * - the active primary trainer assigned to the course, as before.
 * Publishing always requires a usable latest revision so enrollment never meets an empty syllabus.
 */
class ChangeCoursePublication(private val repository: CoursePublicationRepository) {
    suspend fun execute(
        principal: AuthenticatedPrincipal,
        companyId: UUID,
        courseId: UUID,
        change: CoursePublicationChange,
    ): DraftCourseDetails = repository.transition(principal, companyId, courseId) { context ->
        val (details, access, primaryTrainerActive, latestRevisionUsable) = context
        val course = details.course
        if (course.id != courseId || course.companyId != companyId ||
            access.companyStatus != CompanyStatus.ACTIVE || access.membershipStatus != MembershipStatus.ACTIVE
        ) return@transition null
        val organizer = access.role == CompanyRole.COMPANY_ADMIN
        val trainer = access.role == CompanyRole.TRAINER && access.assignedToCourse && principal.userId in details.trainerIds
        if (!organizer && !trainer) return@transition null

        when (change) {
            is CoursePublicationChange.Publish -> {
                if (course.status != CourseStatus.DRAFT) {
                    throw DomainConflictException("course_not_draft", "Only draft courses can be published")
                }
                if (!organizer) {
                    if (details.primaryTrainerId == null || !primaryTrainerActive) {
                        throw DomainConflictException("active_primary_trainer_required", "Publication requires an active primary trainer")
                    }
                    if (details.primaryTrainerId != principal.userId) return@transition null
                }
                if (!latestRevisionUsable) {
                    throw DomainConflictException(
                        "course_revision_required", "Save a syllabus with at least one lesson before publishing",
                    )
                }
                details.copy(course = course.copy(
                    status = CourseStatus.PUBLISHED,
                    visibility = change.visibility,
                    priceMinor = change.priceMinor,
                    currency = change.currency,
                ))
            }
            CoursePublicationChange.Archive -> {
                if (!organizer && details.primaryTrainerId != principal.userId) return@transition null
                if (course.status != CourseStatus.PUBLISHED) {
                    throw DomainConflictException("course_not_published", "Only published courses can be archived")
                }
                details.copy(course = course.copy(status = CourseStatus.ARCHIVED))
            }
        }
    } ?: throw ForbiddenOperationException(
        code = "course_publication_forbidden",
        message = "Access to manage this course's publication is required",
    )
}
