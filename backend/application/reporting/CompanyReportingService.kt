package com.nexora.backend.application.reporting

import com.nexora.backend.application.multitenant.CompanyQueryRepository
import com.nexora.backend.application.multitenant.DomainValidationException
import com.nexora.backend.application.multitenant.ForbiddenOperationException
import com.nexora.backend.application.multitenant.ResourceNotFoundException
import com.nexora.backend.application.multitenant.ValidationViolation
import com.nexora.backend.application.persistence.TransactionManager
import com.nexora.backend.application.persistence.TransactionalSession
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.multitenant.CompanyRole
import com.nexora.backend.domain.multitenant.PageRequest
import com.nexora.backend.domain.multitenant.PagedResult
import com.nexora.backend.domain.reporting.AuditEventEntry
import com.nexora.backend.domain.reporting.AuditEventFilter
import com.nexora.backend.domain.reporting.CompanyOverviewReport
import com.nexora.backend.domain.reporting.LearnerProgressReportEntry
import com.nexora.backend.domain.reporting.ReportDateRange
import java.util.UUID

/**
 * Read-only academic reporting and tenant audit query service (Phase 8B · T19).
 * Sensitive report queries open write-enabled transactions because the backing SQL functions
 * atomically insert a durable audit event into `nexora.audit_events`.
 */
class CompanyReportingService(
    private val transactionManager: TransactionManager,
    private val companyQueryRepository: CompanyQueryRepository,
    private val reportingRepository: ReportingRepository,
) {
    suspend fun getCompanyOverview(
        principal: AuthenticatedPrincipal,
        companyId: UUID,
        range: ReportDateRange,
        correlationId: String? = null,
    ): CompanyOverviewReport {
        validateDateRange(range)
        return transactionManager.inAuthenticatedTransaction(principal, readOnly = false) { session ->
            val role = requireActiveMembership(session, companyId, principal.userId)
            if (role != CompanyRole.COMPANY_ADMIN) {
                throw ForbiddenOperationException(
                    code = "company_admin_required",
                    message = "Company administrator privileges are required",
                )
            }
            val courses = reportingRepository.loadCompanyOverviewCourses(session, companyId, range, correlationId)
            val activeLearners = reportingRepository.countCompanyActiveLearners(session, companyId, range)
            val totalEnrollments = courses.sumOf { it.enrollmentCount }
            val completedEnrollments = courses.sumOf { it.completedCount }
            val avgProgress = if (totalEnrollments == 0L) {
                0
            } else {
                (courses.sumOf { it.averageProgressPercent.toLong() * it.enrollmentCount } / totalEnrollments).toInt()
            }
            CompanyOverviewReport(
                companyId = companyId,
                from = range.from,
                to = range.to,
                totalCourses = courses.size,
                draftCourses = courses.count { it.status == "draft" },
                publishedCourses = courses.count { it.status == "published" },
                archivedCourses = courses.count { it.status == "archived" },
                totalEnrollments = totalEnrollments,
                activeLearners = activeLearners,
                completedEnrollments = completedEnrollments,
                averageProgressPercent = avgProgress,
                courses = courses,
            )
        }
    }

    suspend fun getCourseProgressReport(
        principal: AuthenticatedPrincipal,
        companyId: UUID,
        courseId: UUID,
        range: ReportDateRange,
        page: PageRequest,
        correlationId: String? = null,
    ): PagedResult<LearnerProgressReportEntry> {
        validateDateRange(range)
        return transactionManager.inAuthenticatedTransaction(principal, readOnly = false) { session ->
            val role = requireActiveMembership(session, companyId, principal.userId)
            if (!reportingRepository.courseExistsInCompany(session, companyId, courseId)) {
                throw ResourceNotFoundException(code = "course_not_found", message = "Course not found")
            }
            val allowed = role == CompanyRole.COMPANY_ADMIN ||
                (role == CompanyRole.TRAINER && reportingRepository.canReadCourseReport(session, companyId, courseId))
            if (!allowed) {
                throw ForbiddenOperationException(
                    code = "course_report_forbidden",
                    message = "Insufficient permissions to view course progress report",
                )
            }
            reportingRepository.listCourseLearnerProgress(session, companyId, courseId, range, page, correlationId)
        }
    }

    suspend fun listCompanyAuditEvents(
        principal: AuthenticatedPrincipal,
        companyId: UUID,
        rawFilter: AuditEventFilter,
        page: PageRequest,
    ): PagedResult<AuditEventEntry> {
        val filter = validateAuditFilter(rawFilter)
        return transactionManager.inAuthenticatedTransaction(principal, readOnly = true) { session ->
            val role = requireActiveMembership(session, companyId, principal.userId)
            if (role != CompanyRole.COMPANY_ADMIN) {
                throw ForbiddenOperationException(
                    code = "company_admin_required",
                    message = "Company administrator privileges are required",
                )
            }
            reportingRepository.listCompanyAuditEvents(session, companyId, filter, page)
        }
    }

    private fun requireActiveMembership(
        session: TransactionalSession,
        companyId: UUID,
        userId: UUID,
    ): CompanyRole {
        companyQueryRepository.findActiveCompanyById(session, companyId)
            ?: throw ResourceNotFoundException(code = "company_not_found", message = "Company not found")
        val membership = companyQueryRepository.findActiveMembership(session, companyId, userId)
            ?: throw ResourceNotFoundException(code = "company_not_found", message = "Company not found")
        return membership.role
    }

    private fun validateDateRange(range: ReportDateRange) {
        if (range.from != null && range.to != null && range.from.isAfter(range.to)) {
            throw DomainValidationException(
                listOf(ValidationViolation("from", "must not be after 'to'")),
            )
        }
    }

    private fun validateAuditFilter(raw: AuditEventFilter): AuditEventFilter {
        val violations = mutableListOf<ValidationViolation>()
        if (raw.from != null && raw.to != null && raw.from.isAfter(raw.to)) {
            violations.add(ValidationViolation("from", "must not be after 'to'"))
        }
        val action = raw.action?.trim()?.takeIf { it.isNotEmpty() }
        if (action != null && !ACTION_REGEX.matches(action)) {
            violations.add(ValidationViolation("action", "must match [a-z0-9._-]{1,80}"))
        } else if (raw.action != null && action == null) {
            violations.add(ValidationViolation("action", "must not be blank when provided"))
        }
        val outcome = raw.outcome?.trim()?.takeIf { it.isNotEmpty() }
        if (outcome != null && outcome !in ALLOWED_OUTCOMES) {
            violations.add(ValidationViolation("outcome", "must be one of succeeded, denied, failed"))
        } else if (raw.outcome != null && outcome == null) {
            violations.add(ValidationViolation("outcome", "must not be blank when provided"))
        }
        if (violations.isNotEmpty()) {
            throw DomainValidationException(violations)
        }
        return AuditEventFilter(
            action = action,
            outcome = outcome,
            from = raw.from,
            to = raw.to,
        )
    }

    private companion object {
        val ACTION_REGEX = Regex("^[a-z0-9._-]{1,80}$")
        val ALLOWED_OUTCOMES = setOf("succeeded", "denied", "failed")
    }
}
