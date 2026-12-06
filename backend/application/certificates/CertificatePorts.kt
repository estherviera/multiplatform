package com.nexora.backend.application.certificates

import com.nexora.backend.application.persistence.TransactionalSession
import com.nexora.backend.domain.certificates.CertificateIssuanceResult
import com.nexora.backend.domain.certificates.CourseCertificate
import com.nexora.backend.domain.multitenant.PageRequest
import com.nexora.backend.domain.multitenant.PagedResult
import java.util.UUID

interface CertificateRepository {
    fun issueForEnrollment(
        session: TransactionalSession,
        enrollmentId: UUID,
        correlationId: String?,
    ): CertificateIssuanceResult?

    fun listMyCertificates(
        session: TransactionalSession,
        userId: UUID,
        page: PageRequest,
    ): PagedResult<CourseCertificate>

    fun findMyCertificateById(
        session: TransactionalSession,
        userId: UUID,
        certificateId: UUID,
    ): CourseCertificate?

    fun listCompanyCertificates(
        session: TransactionalSession,
        companyId: UUID,
        courseId: UUID?,
        page: PageRequest,
    ): PagedResult<CourseCertificate>
}
