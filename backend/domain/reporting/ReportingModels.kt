package com.nexora.backend.domain.reporting

import java.time.Instant
import java.util.UUID

data class ReportDateRange(
    val from: Instant? = null,
    val to: Instant? = null,
)

data class AuditEventFilter(
    val action: String? = null,
    val outcome: String? = null,
    val from: Instant? = null,
    val to: Instant? = null,
)

data class CourseReportSummary(
    val courseId: UUID,
    val title: String,
    val status: String,
    val visibility: String,
    val enrollmentCount: Long,
    val completedCount: Long,
    val averageProgressPercent: Int,
    val averageExerciseScorePercent: Int?,
)

data class CompanyOverviewReport(
    val companyId: UUID,
    val from: Instant?,
    val to: Instant?,
    val totalCourses: Int,
    val draftCourses: Int,
    val publishedCourses: Int,
    val archivedCourses: Int,
    val totalEnrollments: Long,
    val activeLearners: Long,
    val completedEnrollments: Long,
    val averageProgressPercent: Int,
    val courses: List<CourseReportSummary>,
)

data class LearnerProgressReportEntry(
    val enrollmentId: UUID,
    val userId: UUID,
    val displayName: String,
    val enrollmentSource: String,
    val enrolledAt: Instant,
    val revisionNumber: Int?,
    val completedLessons: Int,
    val totalLessons: Int,
    val progressPercent: Int,
    val exerciseAttemptsCount: Int,
    val passedExercisesCount: Int,
    val bestAverageScorePercent: Int?,
)

data class AuditEventEntry(
    val id: UUID,
    val occurredAt: Instant,
    val actorUserId: UUID?,
    val companyId: UUID?,
    val action: String,
    val targetType: String,
    val targetId: String,
    val outcome: String,
    val correlationId: String?,
    val metadataJson: String,
)
