package com.nexora.backend.application.certificates

import com.nexora.backend.application.multitenant.CompanyQueryRepository
import com.nexora.backend.application.multitenant.ForbiddenOperationException
import com.nexora.backend.application.multitenant.ResourceNotFoundException
import com.nexora.backend.application.persistence.TransactionManager
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.certificates.CertificateIssuanceResult
import com.nexora.backend.domain.certificates.CourseCertificate
import com.nexora.backend.domain.multitenant.CompanyRole
import com.nexora.backend.domain.multitenant.PageRequest
import com.nexora.backend.domain.multitenant.PagedResult
import java.util.UUID

/**
 * Manages immutable revision-bound academic certificates (Phase 8C · T20).
 */
class CertificateService(
    private val transactionManager: TransactionManager,
    private val companyQueryRepository: CompanyQueryRepository,
    private val certificateRepository: CertificateRepository,
) {
    suspend fun issueCertificate(
        principal: AuthenticatedPrincipal,
        enrollmentId: UUID,
        correlationId: String? = null,
    ): CertificateIssuanceResult =
        transactionManager.inAuthenticatedTransaction(principal, readOnly = false) { session ->
            certificateRepository.issueForEnrollment(session, enrollmentId, correlationId)
                ?: throw ResourceNotFoundException(
                    code = "enrollment_not_found",
                    message = "Enrollment not found",
                )
        }

    suspend fun listMyCertificates(
        principal: AuthenticatedPrincipal,
        page: PageRequest,
    ): PagedResult<CourseCertificate> =
        transactionManager.inAuthenticatedTransaction(principal, readOnly = true) { session ->
            certificateRepository.listMyCertificates(session, principal.userId, page)
        }

    suspend fun getMyCertificate(
        principal: AuthenticatedPrincipal,
        certificateId: UUID,
    ): CourseCertificate =
        transactionManager.inAuthenticatedTransaction(principal, readOnly = true) { session ->
            certificateRepository.findMyCertificateById(session, principal.userId, certificateId)
                ?: throw ResourceNotFoundException(
                    code = "certificate_not_found",
                    message = "Certificate not found",
                )
        }

    suspend fun listCompanyCertificates(
        principal: AuthenticatedPrincipal,
        companyId: UUID,
        courseId: UUID?,
        page: PageRequest,
    ): PagedResult<CourseCertificate> =
        transactionManager.inAuthenticatedTransaction(principal, readOnly = true) { session ->
            companyQueryRepository.findActiveCompanyById(session, companyId)
                ?: throw ResourceNotFoundException(code = "company_not_found", message = "Company not found")
            val membership = companyQueryRepository.findActiveMembership(session, companyId, principal.userId)
                ?: throw ResourceNotFoundException(code = "company_not_found", message = "Company not found")
            if (membership.role != CompanyRole.COMPANY_ADMIN) {
                throw ForbiddenOperationException(
                    code = "company_admin_required",
                    message = "Company administrator privileges are required",
                )
            }
            certificateRepository.listCompanyCertificates(session, companyId, courseId, page)
        }
}
