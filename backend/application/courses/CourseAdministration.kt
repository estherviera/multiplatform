package com.nexora.backend.application.courses

import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.auth.GlobalAdminPrincipal
import com.nexora.backend.domain.learning.CourseModule
import com.nexora.backend.domain.learning.CourseRevision
import com.nexora.backend.domain.multitenant.PageRequest
import com.nexora.backend.domain.multitenant.PagedResult
import java.util.UUID

data class CourseAdminFilter(val companyId: UUID?, val search: String?)

data class CourseAdminActions(
    val editTitle: Boolean,
    val classify: Boolean,
    val assignTrainers: Boolean,
    val removeTrainers: Boolean,
    val publish: Boolean,
    val archive: Boolean,
    val publishRevision: Boolean,
)

data class CourseAdminItem(
    val id: UUID,
    val companyId: UUID,
    val companyName: String,
    val companyStatus: String,
    val title: String,
    val status: String,
    val visibility: String,
    val categoryId: UUID?,
    val topicIds: Set<UUID>,
    val trainerIds: Set<UUID>,
    val primaryTrainerId: UUID?,
    val primaryTrainerActive: Boolean,
    val priceMinor: Long,
    val currency: String,
    val actions: CourseAdminActions,
)

data class CourseAdminTrainer(val id: UUID, val displayName: String)

sealed interface PlatformCourseChange {
    data class Rename(val title: String) : PlatformCourseChange
    data class Classify(val classification: DraftCourseChange.Classify) : PlatformCourseChange
    data class Revise(val modules: List<CourseModule>) : PlatformCourseChange
    data class Publish(val publication: CoursePublicationChange.Publish) : PlatformCourseChange
    data object Archive : PlatformCourseChange
}

interface StaffCourseAdministration {
    suspend fun list(
        actor: AuthenticatedPrincipal, filter: CourseAdminFilter, page: PageRequest,
    ): PagedResult<CourseAdminItem>

    suspend fun hasStaffAccess(actor: AuthenticatedPrincipal): Boolean

    suspend fun listTrainers(actor: AuthenticatedPrincipal, companyId: UUID, page: PageRequest): PagedResult<CourseAdminTrainer>
}

interface PlatformCourseAdministration {
    suspend fun listGlobal(actor: GlobalAdminPrincipal, filter: CourseAdminFilter, page: PageRequest): PagedResult<CourseAdminItem>

    suspend fun readRevision(actor: GlobalAdminPrincipal, companyId: UUID, courseId: UUID, number: Int?): CourseRevision

    suspend fun changeGlobal(
        actor: GlobalAdminPrincipal, companyId: UUID, courseId: UUID, change: PlatformCourseChange, requestId: String?,
    )
}
