package com.nexora.backend.application.reporting

import com.nexora.backend.application.persistence.TransactionalSession
import com.nexora.backend.domain.multitenant.PageRequest
import com.nexora.backend.domain.multitenant.PagedResult
import com.nexora.backend.domain.reporting.AuditEventEntry
import com.nexora.backend.domain.reporting.AuditEventFilter
import com.nexora.backend.domain.reporting.CourseReportSummary
import com.nexora.backend.domain.reporting.LearnerProgressReportEntry
import com.nexora.backend.domain.reporting.ReportDateRange
import java.util.UUID

interface ReportingRepository {
    fun loadCompanyOverviewCourses(
        session: TransactionalSession,
        companyId: UUID,
        range: ReportDateRange,
        correlationId: String?,
    ): List<CourseReportSummary>

    fun countCompanyActiveLearners(
        session: TransactionalSession,
        companyId: UUID,
        range: ReportDateRange,
    ): Long

    fun courseExistsInCompany(
        session: TransactionalSession,
        companyId: UUID,
        courseId: UUID,
    ): Boolean

    fun canReadCourseReport(
        session: TransactionalSession,
        companyId: UUID,
        courseId: UUID,
    ): Boolean

    fun listCourseLearnerProgress(
        session: TransactionalSession,
        companyId: UUID,
        courseId: UUID,
        range: ReportDateRange,
        page: PageRequest,
        correlationId: String?,
    ): PagedResult<LearnerProgressReportEntry>

    fun listCompanyAuditEvents(
        session: TransactionalSession,
        companyId: UUID,
        filter: AuditEventFilter,
        page: PageRequest,
    ): PagedResult<AuditEventEntry>
}
