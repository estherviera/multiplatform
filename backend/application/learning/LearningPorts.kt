package com.nexora.backend.application.learning

import com.nexora.backend.application.persistence.TransactionalSession
import com.nexora.backend.domain.courses.CourseStatus
import com.nexora.backend.domain.learning.CourseModule
import com.nexora.backend.domain.learning.CourseRevision
import com.nexora.backend.domain.learning.ExerciseAttempt
import com.nexora.backend.domain.learning.LessonCompletion
import java.time.Instant
import java.util.UUID

/** Course state seen by an author, locked against concurrent publication changes. */
data class AuthoringContext(
    val courseId: UUID,
    val companyId: UUID,
    val status: CourseStatus,
    val actorIsAssignedActiveTrainer: Boolean,
    val latestRevisionNumber: Int?,
)

/** The caller's active enrollment in a course, locked so attempts and completions are serialized. */
data class LearnerContext(
    val enrollmentId: UUID,
    val courseId: UUID,
    val courseStatus: CourseStatus,
    val companyActive: Boolean,
    val pinnedRevisionId: UUID?,
)

/**
 * Persistence for phase 5. Every method runs in the caller's authenticated transaction; the service
 * applies the rules and the adapter keeps the database invariants (immutability, same-revision links).
 */
interface LearningRepository {
    fun lockAuthoringContext(session: TransactionalSession, companyId: UUID, courseId: UUID): AuthoringContext?

    fun insertRevision(
        session: TransactionalSession,
        revisionId: UUID,
        courseId: UUID,
        number: Int,
        modules: List<CourseModule>,
        publishedAt: Instant,
    ): CourseRevision

    fun findRevision(session: TransactionalSession, revisionId: UUID): CourseRevision?

    fun findLatestRevision(session: TransactionalSession, courseId: UUID): CourseRevision?

    fun findRevisionByNumber(session: TransactionalSession, courseId: UUID, number: Int): CourseRevision?

    fun lockLearnerContext(session: TransactionalSession, courseId: UUID): LearnerContext?

    fun pinRevision(session: TransactionalSession, enrollmentId: UUID, revisionId: UUID, pinnedAt: Instant)

    fun listCompletions(session: TransactionalSession, enrollmentId: UUID): List<LessonCompletion>

    fun insertCompletion(
        session: TransactionalSession,
        enrollmentId: UUID,
        revisionId: UUID,
        lessonId: UUID,
        completedAt: Instant,
    ): LessonCompletion

    fun listAttempts(session: TransactionalSession, enrollmentId: UUID): List<ExerciseAttempt>

    fun insertAttempt(session: TransactionalSession, revisionId: UUID, attempt: ExerciseAttempt): ExerciseAttempt
}
