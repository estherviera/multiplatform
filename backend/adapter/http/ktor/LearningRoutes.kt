package com.nexora.backend.adapter.http.ktor

import com.nexora.backend.application.learning.ExerciseDraft
import com.nexora.backend.application.learning.LearningService
import com.nexora.backend.application.learning.LessonDraft
import com.nexora.backend.application.learning.ModuleDraft
import com.nexora.backend.application.learning.QuestionDraft
import com.nexora.backend.application.learning.SyllabusDraft
import com.nexora.backend.domain.learning.CourseRevision
import com.nexora.backend.domain.learning.ExerciseAttempt
import com.nexora.backend.domain.learning.LearningProgress
import com.nexora.backend.domain.learning.Lesson
import com.nexora.backend.domain.learning.LessonKind
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import java.util.Locale
import java.util.UUID

private const val MAX_SYLLABUS_BYTES = 1_048_576

private data class SyllabusRequest(val modules: List<ModuleRequest>? = null)
private data class ModuleRequest(val title: String? = null, val lessons: List<LessonRequest>? = null)
private data class LessonRequest(
    val activityKey: String? = null,
    val title: String? = null,
    val kind: String? = null,
    val body: String? = null,
    val resourceUrl: String? = null,
    val prerequisiteKey: String? = null,
    val exercise: ExerciseRequest? = null,
)
private data class ExerciseRequest(
    val maxAttempts: Int? = null,
    val passingScorePercent: Int? = null,
    val questions: List<QuestionRequest>? = null,
)
private data class QuestionRequest(val prompt: String? = null, val options: List<String>? = null, val correctOption: Int? = null)
private data class AttemptRequest(val answers: List<Int>? = null)

/**
 * Phase 5 routes. Authors publish whole syllabus revisions; students read their pinned revision without
 * the correct answers and send only lesson completions and exercise answers. Progress and grades are
 * always computed by the server.
 */
internal fun Route.registerLearningRoutes(service: LearningService?) {
    authenticate(NEXORA_JWT_AUTH) {
        get("/api/v1/companies/{companyId}/courses/{courseId}/revisions/latest") {
            val learning = service ?: throw persistenceUnavailable()
            val revision = learning.latestAuthorRevision(
                call.requireVerifiedPrincipal(), call.parseCanonicalUuidParam("companyId"), call.learningCourseId(),
            )
            call.learningNoStore()
            call.respond(mapOf(
                "id" to revision.id,
                "number" to revision.number,
                "modules" to revision.modules.map { module ->
                    mapOf("id" to module.id, "title" to module.title, "lessons" to
                        module.lessons.map { lesson -> mapOf("id" to lesson.id, "title" to lesson.title) })
                },
            ))
        }

        get("/api/v1/companies/{companyId}/courses/{courseId}/revisions/editor") {
            val learning = service ?: throw persistenceUnavailable()
            val revision = learning.latestAuthorRevision(
                call.requireVerifiedPrincipal(), call.parseCanonicalUuidParam("companyId"), call.learningCourseId(),
                call.requestedRevisionNumber(),
            )
            call.learningNoStore()
            call.respond(revisionBody(revision, includeAnswers = true))
        }

        post("/api/v1/companies/{companyId}/courses/{courseId}/revisions") {
            val learning = service ?: throw persistenceUnavailable()
            val companyId = call.parseCanonicalUuidParam("companyId")
            val courseId = call.learningCourseId()
            val draft = call.receiveSyllabusDraft()
            val revision = learning.publishRevision(call.requireVerifiedPrincipal(), companyId, courseId, draft)
            call.learningNoStore()
            call.respond(HttpStatusCode.Created, revisionBody(revision, includeAnswers = true))
        }

        get("/api/v1/courses/{courseId}/learning") {
            val learning = service ?: throw persistenceUnavailable()
            val view = learning.openCourse(call.requireVerifiedPrincipal(), call.learningCourseId())
            call.learningNoStore()
            call.respond(mapOf(
                "revision" to revisionBody(view.revision, includeAnswers = false),
                "progress" to progressBody(view.progress),
                "attempts" to view.attempts.map(::attemptBody),
                "canProgress" to view.canProgress,
            ))
        }

        post("/api/v1/courses/{courseId}/lessons/{lessonId}/complete") {
            val learning = service ?: throw persistenceUnavailable()
            val progress = learning.completeLesson(call.requireVerifiedPrincipal(), call.learningCourseId(), call.lessonId())
            call.learningNoStore()
            call.respond(progressBody(progress))
        }

        post("/api/v1/courses/{courseId}/lessons/{lessonId}/attempts") {
            val learning = service ?: throw persistenceUnavailable()
            val courseId = call.learningCourseId()
            val lessonId = call.lessonId()
            val answers = call.receiveBoundedJson(AttemptRequest::class.java).answers ?: throw invalidLearning("answers")
            val result = learning.submitAttempt(call.requireVerifiedPrincipal(), courseId, lessonId, answers)
            call.learningNoStore()
            call.respond(HttpStatusCode.Created, mapOf(
                "attempt" to attemptBody(result.attempt),
                "progress" to progressBody(result.progress),
            ))
        }
    }
}

private fun ApplicationCall.learningNoStore() = response.header(HttpHeaders.CacheControl, "no-store")

private fun ApplicationCall.learningCourseId(): UUID =
    parseCanonicalUuidParam("courseId", "invalid_course_id", "Invalid course identifier")

private fun ApplicationCall.lessonId(): UUID =
    parseCanonicalUuidParam("lessonId", "invalid_lesson_id", "Invalid lesson identifier")

private fun invalidLearning(field: String) = BadRequestApiException("invalid_$field", "Invalid $field")

internal suspend fun ApplicationCall.receiveSyllabusDraft(): SyllabusDraft =
    receiveBoundedJson(SyllabusRequest::class.java, MAX_SYLLABUS_BYTES).toDraft()

private fun SyllabusRequest.toDraft() = SyllabusDraft(
    (modules ?: throw invalidLearning("modules")).map { module ->
        ModuleDraft(
            title = module.title ?: throw invalidLearning("module_title"),
            lessons = (module.lessons ?: throw invalidLearning("lessons")).map { lesson ->
                LessonDraft(
                    activityKey = lesson.activityKey ?: throw invalidLearning("activity_key"),
                    title = lesson.title ?: throw invalidLearning("lesson_title"),
                    kind = LessonKind.entries.firstOrNull { it.name.lowercase(Locale.ROOT) == lesson.kind }
                        ?: throw invalidLearning("kind"),
                    body = lesson.body.orEmpty(),
                    resourceUrl = lesson.resourceUrl,
                    prerequisiteKey = lesson.prerequisiteKey,
                    exercise = lesson.exercise?.let { exercise ->
                        ExerciseDraft(
                            maxAttempts = exercise.maxAttempts ?: throw invalidLearning("max_attempts"),
                            passingScorePercent = exercise.passingScorePercent ?: throw invalidLearning("passing_score_percent"),
                            questions = (exercise.questions ?: throw invalidLearning("questions")).map { question ->
                                QuestionDraft(
                                    prompt = question.prompt ?: throw invalidLearning("prompt"),
                                    options = question.options ?: throw invalidLearning("options"),
                                    correctOption = question.correctOption ?: throw invalidLearning("correct_option"),
                                )
                            },
                        )
                    },
                )
            },
        )
    },
)

internal fun ApplicationCall.requestedRevisionNumber(): Int? =
    request.queryParameters["number"]?.let { value ->
        value.toIntOrNull()?.takeIf { it > 0 } ?: throw invalidLearning("revision_number")
    }

internal fun revisionBody(revision: CourseRevision, includeAnswers: Boolean): Map<String, Any?> = mapOf(
    "id" to revision.id,
    "courseId" to revision.courseId,
    "number" to revision.number,
    "publishedAt" to revision.publishedAt,
    "modules" to revision.modules.map { module ->
        mapOf(
            "id" to module.id,
            "title" to module.title,
            "lessons" to module.lessons.map { lessonBody(it, includeAnswers) },
        )
    },
)

private fun lessonBody(lesson: Lesson, includeAnswers: Boolean): Map<String, Any?> = mapOf(
    "id" to lesson.id,
    "activityKey" to lesson.activityKey,
    "title" to lesson.title,
    "kind" to lesson.kind.name.lowercase(Locale.ROOT),
    "body" to lesson.body,
    "resourceUrl" to lesson.resourceUrl,
    "prerequisiteKey" to lesson.prerequisiteKey,
    "exercise" to lesson.exercise?.let { exercise ->
        mapOf(
            "maxAttempts" to exercise.maxAttempts,
            "passingScorePercent" to exercise.passingScorePercent,
            "questions" to exercise.questions.map { question ->
                mapOf("prompt" to question.prompt, "options" to question.options) +
                    if (includeAnswers) mapOf("correctOption" to question.correctOption) else emptyMap()
            },
        )
    },
)

private fun progressBody(progress: LearningProgress): Map<String, Any?> = mapOf(
    "revisionId" to progress.revisionId,
    "revisionNumber" to progress.revisionNumber,
    "completedLessonIds" to progress.completedLessonIds.sorted(),
    "completedLessons" to progress.completedLessonIds.size,
    "totalLessons" to progress.totalLessons,
    "percent" to progress.percent,
)

private fun attemptBody(attempt: ExerciseAttempt): Map<String, Any?> = mapOf(
    "lessonId" to attempt.lessonId,
    "number" to attempt.number,
    "answers" to attempt.answers,
    "scorePercent" to attempt.scorePercent,
    "passed" to attempt.passed,
    "submittedAt" to attempt.submittedAt,
)
