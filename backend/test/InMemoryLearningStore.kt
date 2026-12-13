package com.nexora.backend

import com.nexora.backend.application.learning.AuthoringContext
import com.nexora.backend.application.learning.LearnerContext
import com.nexora.backend.application.learning.LearningRepository
import com.nexora.backend.application.persistence.TransactionManager
import com.nexora.backend.application.persistence.TransactionalSession
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.courses.CourseStatus
import com.nexora.backend.domain.learning.CourseModule
import com.nexora.backend.domain.learning.CourseRevision
import com.nexora.backend.domain.learning.ExerciseAttempt
import com.nexora.backend.domain.learning.LessonCompletion
import java.sql.Connection
import java.time.Instant
import java.util.UUID

/** Single-threaded learning store whose transactions restore the previous state when the block throws. */
class InMemoryLearningStore : LearningRepository {
    data class CourseState(val companyId: UUID, var status: CourseStatus, var companyActive: Boolean = true)
    data class EnrollmentState(val id: UUID, val courseId: UUID, val userId: UUID)

    val courses = mutableMapOf<UUID, CourseState>()
    val trainers = mutableSetOf<Pair<UUID, UUID>>()
    val enrollments = mutableListOf<EnrollmentState>()
    var revisions = linkedMapOf<UUID, CourseRevision>()
    var pins = linkedMapOf<UUID, UUID>()
    var completions = mutableListOf<LessonCompletion>()
    var attempts = mutableListOf<ExerciseAttempt>()

    val transactions = object : TransactionManager {
        override suspend fun <T> inAuthenticatedTransaction(
            principal: AuthenticatedPrincipal,
            readOnly: Boolean,
            block: (TransactionalSession) -> T,
        ): T {
            val snapshot = listOf(LinkedHashMap(revisions), LinkedHashMap(pins), completions.toMutableList(), attempts.toMutableList())
            return try {
                block(Session(principal))
            } catch (failure: Throwable) {
                @Suppress("UNCHECKED_CAST")
                revisions = snapshot[0] as LinkedHashMap<UUID, CourseRevision>
                @Suppress("UNCHECKED_CAST")
                pins = snapshot[1] as LinkedHashMap<UUID, UUID>
                @Suppress("UNCHECKED_CAST")
                completions = snapshot[2] as MutableList<LessonCompletion>
                @Suppress("UNCHECKED_CAST")
                attempts = snapshot[3] as MutableList<ExerciseAttempt>
                throw failure
            }
        }

        override suspend fun <T> inInfrastructureTransaction(readOnly: Boolean, block: (TransactionalSession) -> T): T =
            error("unused")
    }

    private class Session(override val principal: AuthenticatedPrincipal) : TransactionalSession {
        override val connection: Connection get() = error("in-memory session has no JDBC connection")
    }

    private fun actor(session: TransactionalSession) = session.principal!!.userId

    override fun lockAuthoringContext(session: TransactionalSession, companyId: UUID, courseId: UUID): AuthoringContext? {
        val course = courses[courseId]?.takeIf { it.companyId == companyId } ?: return null
        return AuthoringContext(
            courseId, companyId, course.status, (courseId to actor(session)) in trainers,
            revisions.values.filter { it.courseId == courseId }.maxOfOrNull { it.number },
        )
    }

    override fun insertRevision(
        session: TransactionalSession, revisionId: UUID, courseId: UUID, number: Int, modules: List<CourseModule>,
        publishedAt: Instant,
    ): CourseRevision {
        check(revisions.values.none { it.courseId == courseId && it.number == number }) { "unique revision number" }
        return CourseRevision(revisionId, courseId, number, modules, actor(session), publishedAt).also { revisions[it.id] = it }
    }

    override fun findRevision(session: TransactionalSession, revisionId: UUID) = revisions[revisionId]

    override fun findLatestRevision(session: TransactionalSession, courseId: UUID) =
        revisions.values.filter { it.courseId == courseId }.maxByOrNull { it.number }

    override fun findRevisionByNumber(session: TransactionalSession, courseId: UUID, number: Int) =
        revisions.values.find { it.courseId == courseId && it.number == number }

    override fun lockLearnerContext(session: TransactionalSession, courseId: UUID): LearnerContext? {
        val enrollment = enrollments.firstOrNull { it.courseId == courseId && it.userId == actor(session) } ?: return null
        val course = courses.getValue(courseId)
        return LearnerContext(enrollment.id, courseId, course.status, course.companyActive, pins[enrollment.id])
    }

    override fun pinRevision(session: TransactionalSession, enrollmentId: UUID, revisionId: UUID, pinnedAt: Instant) {
        check(enrollmentId !in pins) { "a revision is pinned once" }
        pins[enrollmentId] = revisionId
    }

    override fun listCompletions(session: TransactionalSession, enrollmentId: UUID) =
        completions.filter { it.enrollmentId == enrollmentId }

    override fun insertCompletion(
        session: TransactionalSession, enrollmentId: UUID, revisionId: UUID, lessonId: UUID, completedAt: Instant,
    ): LessonCompletion {
        check(pins[enrollmentId] == revisionId) { "completions belong to the pinned revision" }
        check(revisions.getValue(revisionId).lesson(lessonId) != null) { "lesson belongs to the revision" }
        check(completions.none { it.enrollmentId == enrollmentId && it.lessonId == lessonId }) { "unique completion" }
        return LessonCompletion(enrollmentId, lessonId, completedAt).also { completions += it }
    }

    override fun listAttempts(session: TransactionalSession, enrollmentId: UUID) =
        attempts.filter { it.enrollmentId == enrollmentId }

    override fun insertAttempt(session: TransactionalSession, revisionId: UUID, attempt: ExerciseAttempt): ExerciseAttempt {
        check(pins[attempt.enrollmentId] == revisionId) { "attempts belong to the pinned revision" }
        check(attempts.none { it.enrollmentId == attempt.enrollmentId && it.lessonId == attempt.lessonId && it.number == attempt.number }) {
            "unique attempt number"
        }
        return attempt.also { attempts += it }
    }
}
