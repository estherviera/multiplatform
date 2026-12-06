package com.nexora.backend.domain.certificates

import java.time.Instant
import java.util.UUID

data class CourseCertificate(
    val id: UUID,
    val certificateNumber: String,
    val enrollmentId: UUID,
    val courseId: UUID,
    val companyId: UUID,
    val userId: UUID,
    val revisionId: UUID,
    val revisionNumber: Int,
    val courseTitle: String,
    val companyName: String,
    val learnerName: String,
    val completedLessons: Int,
    val totalLessons: Int,
    val averageExerciseScorePercent: Int?,
    val issuedAt: Instant,
)

data class CertificateIssuanceResult(
    val certificate: CourseCertificate,
    val created: Boolean,
)
