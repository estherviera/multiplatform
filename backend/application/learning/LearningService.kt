package com.nexora.backend.application.learning

import com.nexora.backend.application.multitenant.DomainConflictException
import com.nexora.backend.application.multitenant.DomainValidationException
import com.nexora.backend.application.multitenant.ForbiddenOperationException
import com.nexora.backend.application.multitenant.ResourceNotFoundException
import com.nexora.backend.application.multitenant.ValidationViolation
import com.nexora.backend.application.persistence.TransactionManager
import com.nexora.backend.application.persistence.TransactionalSession
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.courses.CourseStatus
import com.nexora.backend.domain.learning.CourseModule
import com.nexora.backend.domain.learning.CourseRevision
import com.nexora.backend.domain.learning.ExerciseAttempt
import com.nexora.backend.domain.learning.ExerciseQuestion
import com.nexora.backend.domain.learning.ExerciseRules
import com.nexora.backend.domain.learning.LearningProgress
import com.nexora.backend.domain.learning.Lesson
import com.nexora.backend.domain.learning.LessonKind
import java.time.Clock
import java.util.UUID

/** Syllabus sent by an author. Identifiers are assigned by the server when the revision is published. */
data class SyllabusDraft(val modules: List<ModuleDraft>)

data class ModuleDraft(val title: String, val lessons: List<LessonDraft>)

data class LessonDraft(
    val activityKey: String,
    val title: String,
    val kind: LessonKind,
    val body: String = "",
    val resourceUrl: String? = null,
    val prerequisiteKey: String? = null,
    val exercise: ExerciseDraft? = null,
)

data class ExerciseDraft(
    val maxAttempts: Int,
    val passingScorePercent: Int,
    val questions: List<QuestionDraft>,
)

data class QuestionDraft(val prompt: String, val options: List<String>, val correctOption: Int)

/** What a student sees: the pinned revision, their computed progress and their own attempts. */
data class LearnerView(
    val revision: CourseRevision,
    val progress: LearningProgress,
    val attempts: List<ExerciseAttempt>,
    val canProgress: Boolean,
)

data class AttemptResult(val attempt: ExerciseAttempt, val progress: LearningProgress)

/**
 * Phase 5: immutable syllabus revisions and individual learning progress.
 *
 * Each enrollment is pinned to the revision that was current when the student first opened the course,
 * so later corrections never change its denominator or history. Completions, prerequisites and exercise
 * attempts are validated on write against that revision, and the enrollment row is locked so concurrent
 * attempts cannot exceed the limit. The percentage is always computed by the server.
 */
class LearningService(
    private val transactionManager: TransactionManager,
    private val repository: LearningRepository,
    private val clock: Clock = Clock.systemUTC(),
) {
    suspend fun latestAuthorRevision(
        principal: AuthenticatedPrincipal,
        companyId: UUID,
        courseId: UUID,
        number: Int? = null,
    ): CourseRevision = transactionManager.inAuthenticatedTransaction(principal) { session ->
        val context = repository.lockAuthoringContext(session, companyId, courseId)
            ?: throw ResourceNotFoundException("course_not_found", "Course not found")
        if (!context.actorIsAssignedActiveTrainer) {
            throw ResourceNotFoundException("course_not_found", "Course not found")
        }
        val revision = if (number == null) repository.findLatestRevision(session, courseId)
            else repository.findRevisionByNumber(session, courseId, number)
        revision
            ?: throw ResourceNotFoundException("syllabus_not_found", "No syllabus has been published")
    }

    suspend fun publishRevision(
        principal: AuthenticatedPrincipal,
        companyId: UUID,
        courseId: UUID,
        draft: SyllabusDraft,
    ): CourseRevision {
        val modules = buildModules(draft)
        return transactionManager.inAuthenticatedTransaction(principal) { session ->
            val context = repository.lockAuthoringContext(session, companyId, courseId)
                ?: throw ResourceNotFoundException("course_not_found", "Course not found")
            if (!context.actorIsAssignedActiveTrainer) {
                throw ForbiddenOperationException(
                    "syllabus_authoring_forbidden", "Only an active trainer assigned to the course can publish its syllabus",
                )
            }
            if (context.status == CourseStatus.ARCHIVED) {
                throw DomainConflictException("course_archived", "Archived courses keep their last syllabus")
            }
            repository.insertRevision(
                session, UUID.randomUUID(), courseId, (context.latestRevisionNumber ?: 0) + 1, modules, clock.instant(),
            )
        }
    }

    /** Opens the course for its enrolled student, pinning the current revision on first access. */
    suspend fun openCourse(principal: AuthenticatedPrincipal, courseId: UUID): LearnerView =
        transactionManager.inAuthenticatedTransaction(principal) { session ->
            val (context, revision) = learnerRevision(session, courseId)
            LearnerView(
                revision = revision,
                progress = progress(session, context.enrollmentId, revision),
                attempts = repository.listAttempts(session, context.enrollmentId),
                canProgress = context.canProgress,
            )
        }

    suspend fun completeLesson(principal: AuthenticatedPrincipal, courseId: UUID, lessonId: UUID): LearningProgress =
        transactionManager.inAuthenticatedTransaction(principal) { session ->
            val (context, revision) = learnerRevision(session, courseId)
            val lesson = lessonOf(revision, lessonId)
            if (lesson.kind == LessonKind.EXERCISE) {
                throw DomainConflictException("exercise_requires_attempt", "Exercises are completed by passing an attempt")
            }
            val completions = repository.listCompletions(session, context.enrollmentId)
            if (completions.none { it.lessonId == lesson.id }) {
                requireCanProgress(context)
                requirePrerequisite(revision, lesson, completions.map { it.lessonId }.toSet())
                repository.insertCompletion(session, context.enrollmentId, revision.id, lesson.id, clock.instant())
            }
            progress(session, context.enrollmentId, revision)
        }

    suspend fun submitAttempt(
        principal: AuthenticatedPrincipal,
        courseId: UUID,
        lessonId: UUID,
        answers: List<Int>,
    ): AttemptResult = transactionManager.inAuthenticatedTransaction(principal) { session ->
        val (context, revision) = learnerRevision(session, courseId)
        val lesson = lessonOf(revision, lessonId)
        val rules = lesson.exercise
            ?: throw DomainConflictException("lesson_is_not_exercise", "This lesson has no exercise to attempt")
        requireCanProgress(context)
        val completed = repository.listCompletions(session, context.enrollmentId).map { it.lessonId }.toSet()
        requirePrerequisite(revision, lesson, completed)
        if (answers.size != rules.questions.size ||
            answers.zip(rules.questions).any { (answer, question) -> answer !in question.options.indices }
        ) {
            throw DomainValidationException(listOf(ValidationViolation("answers", "one valid option index per question")))
        }

        val previous = repository.listAttempts(session, context.enrollmentId).filter { it.lessonId == lesson.id }
        if (previous.any { it.passed }) {
            throw DomainConflictException("exercise_already_passed", "This exercise was already passed")
        }
        if (previous.size >= rules.maxAttempts) {
            throw DomainConflictException("attempts_exhausted", "No attempts left for this exercise")
        }

        val score = rules.grade(answers)
        val now = clock.instant()
        val attempt = repository.insertAttempt(session, revision.id, ExerciseAttempt(
            enrollmentId = context.enrollmentId,
            lessonId = lesson.id,
            number = previous.size + 1,
            answers = answers,
            scorePercent = score,
            passed = score >= rules.passingScorePercent,
            submittedAt = now,
        ))
        if (attempt.passed && lesson.id !in completed) {
            repository.insertCompletion(session, context.enrollmentId, revision.id, lesson.id, now)
        }
        AttemptResult(attempt, progress(session, context.enrollmentId, revision))
    }

    private val LearnerContext.canProgress: Boolean
        get() = courseStatus == CourseStatus.PUBLISHED && companyActive

    private fun learnerRevision(session: TransactionalSession, courseId: UUID): Pair<LearnerContext, CourseRevision> {
        val context = repository.lockLearnerContext(session, courseId)
            ?: throw ResourceNotFoundException("enrollment_not_found", "You are not enrolled in this course")
        context.pinnedRevisionId?.let { pinned ->
            val revision = repository.findRevision(session, pinned)
                ?: error("Pinned revision $pinned of enrollment ${context.enrollmentId} is missing")
            return context to revision
        }
        val latest = repository.findLatestRevision(session, courseId)
            ?: throw DomainConflictException("syllabus_not_published", "This course has no published syllabus yet")
        repository.pinRevision(session, context.enrollmentId, latest.id, clock.instant())
        return context.copy(pinnedRevisionId = latest.id) to latest
    }

    private fun lessonOf(revision: CourseRevision, lessonId: UUID): Lesson =
        revision.lesson(lessonId) ?: throw ResourceNotFoundException("lesson_not_found", "Lesson not found in your syllabus")

    private fun requireCanProgress(context: LearnerContext) {
        if (!context.canProgress) {
            throw DomainConflictException("course_read_only", "This course no longer accepts new progress")
        }
    }

    private fun requirePrerequisite(revision: CourseRevision, lesson: Lesson, completed: Set<UUID>) {
        val required = lesson.prerequisiteKey?.let(revision::lessonByKey) ?: return
        if (required.id !in completed) {
            throw DomainConflictException("prerequisite_not_completed", "Complete the prerequisite lesson first")
        }
    }

    private fun progress(session: TransactionalSession, enrollmentId: UUID, revision: CourseRevision): LearningProgress {
        val lessonIds = revision.lessons.map { it.id }.toSet()
        val completed = repository.listCompletions(session, enrollmentId).map { it.lessonId }.filter { it in lessonIds }
        return LearningProgress(enrollmentId, revision.id, revision.number, completed.toSet(), lessonIds.size)
    }

    companion object {
        const val MAX_MODULES = 50
        const val MAX_LESSONS = 500
    }
}

internal fun buildModules(draft: SyllabusDraft): List<CourseModule> {
    val violations = mutableListOf<ValidationViolation>()
    if (draft.modules.size !in 1..LearningService.MAX_MODULES) violations += ValidationViolation("modules", "must contain 1..${LearningService.MAX_MODULES} modules")
    val lessonCount = draft.modules.sumOf { it.lessons.size }
    if (lessonCount > LearningService.MAX_LESSONS) violations += ValidationViolation("lessons", "a syllabus has at most ${LearningService.MAX_LESSONS} lessons")
    if (violations.isNotEmpty()) throw DomainValidationException(violations)

    val seenKeys = mutableSetOf<String>()
    var position = 0
    val modules = draft.modules.mapIndexed { moduleIndex, module ->
        val lessons = module.lessons.mapIndexed { lessonIndex, lesson ->
            val field = "modules[$moduleIndex].lessons[$lessonIndex]"
            if (lesson.prerequisiteKey != null && lesson.prerequisiteKey !in seenKeys) {
                violations += ValidationViolation("$field.prerequisiteKey", "must reference an earlier lesson")
            }
            if (!seenKeys.add(lesson.activityKey)) {
                violations += ValidationViolation("$field.activityKey", "must be unique in the syllabus")
            }
            runCatching {
                Lesson(
                    id = UUID.randomUUID(),
                    activityKey = lesson.activityKey,
                    position = position++,
                    title = lesson.title.trim(),
                    kind = lesson.kind,
                    body = lesson.body,
                    resourceUrl = lesson.resourceUrl,
                    prerequisiteKey = lesson.prerequisiteKey,
                    exercise = lesson.exercise?.let { exercise ->
                        ExerciseRules(
                            exercise.maxAttempts,
                            exercise.passingScorePercent,
                            exercise.questions.map { ExerciseQuestion(it.prompt.trim(), it.options.map(String::trim), it.correctOption) },
                        )
                    },
                )
            }.getOrElse { failure ->
                violations += ValidationViolation(field, failure.message ?: "invalid lesson")
                null
            }
        }
        runCatching { CourseModule(UUID.randomUUID(), moduleIndex, module.title.trim(), lessons.filterNotNull()) }
            .getOrElse { failure ->
                violations += ValidationViolation("modules[$moduleIndex]", failure.message ?: "invalid module")
                null
            }
    }
    if (violations.isNotEmpty()) throw DomainValidationException(violations)
    return modules.filterNotNull()
}
