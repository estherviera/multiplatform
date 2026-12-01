package com.nexora.backend.domain.learning

import java.net.URI
import java.time.Instant
import java.util.UUID

enum class LessonKind {
    TEXT,
    EXERCISE,
}

/** Auto-graded multiple-choice question. [correctOption] is never sent to students. */
data class ExerciseQuestion(
    val prompt: String,
    val options: List<String>,
    val correctOption: Int,
) {
    init {
        require(prompt.isNotBlank() && prompt.length <= MAX_PROMPT) { "Question prompt must have 1..$MAX_PROMPT characters" }
        require(options.size in 2..MAX_OPTIONS) { "A question has 2..$MAX_OPTIONS options" }
        require(options.all { it.isNotBlank() && it.length <= MAX_OPTION }) { "Options must have 1..$MAX_OPTION characters" }
        require(correctOption in options.indices) { "The correct option must be one of the options" }
    }

    companion object {
        const val MAX_PROMPT = 1_000
        const val MAX_OPTIONS = 8
        const val MAX_OPTION = 300
    }
}

data class ExerciseRules(
    val maxAttempts: Int,
    val passingScorePercent: Int,
    val questions: List<ExerciseQuestion>,
) {
    init {
        require(maxAttempts in 1..MAX_ATTEMPTS) { "maxAttempts must be 1..$MAX_ATTEMPTS" }
        require(passingScorePercent in 0..100) { "passingScorePercent must be 0..100" }
        require(questions.size in 1..MAX_QUESTIONS) { "An exercise has 1..$MAX_QUESTIONS questions" }
    }

    /** Score in whole percent, rounded down, so passing never depends on rounding up. */
    fun grade(answers: List<Int>): Int {
        require(answers.size == questions.size) { "One answer per question is required" }
        val correct = questions.zip(answers).count { (question, answer) -> question.correctOption == answer }
        return correct * 100 / questions.size
    }

    companion object {
        const val MAX_ATTEMPTS = 20
        const val MAX_QUESTIONS = 50
    }
}

/**
 * A lesson inside an immutable revision. [activityKey] is stable across revisions so progress can be
 * compared or migrated explicitly later; [id] identifies this lesson in this revision only.
 */
data class Lesson(
    val id: UUID,
    val activityKey: String,
    val position: Int,
    val title: String,
    val kind: LessonKind,
    val body: String,
    val resourceUrl: String? = null,
    val prerequisiteKey: String? = null,
    val exercise: ExerciseRules? = null,
) {
    init {
        require(ACTIVITY_KEY.matches(activityKey)) { "activityKey must match ${ACTIVITY_KEY.pattern}" }
        require(title.isNotBlank() && title == title.trim() && title.length <= MAX_TITLE) { "Invalid lesson title" }
        require(body.length <= MAX_BODY) { "Lesson body exceeds $MAX_BODY characters" }
        require((kind == LessonKind.EXERCISE) == (exercise != null)) { "Only exercise lessons carry exercise rules" }
        require(resourceUrl == null || isSafeResourceUrl(resourceUrl)) { "resourceUrl must be an absolute https URL" }
        require(prerequisiteKey == null || prerequisiteKey != activityKey) { "A lesson cannot require itself" }
    }

    companion object {
        val ACTIVITY_KEY = Regex("^[a-z0-9][a-z0-9-]{0,63}$")
        const val MAX_TITLE = 200
        const val MAX_BODY = 50_000

        fun isSafeResourceUrl(value: String): Boolean = value.length <= 2_048 && runCatching {
            val uri = URI(value)
            uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.userInfo == null
        }.getOrDefault(false)
    }
}

data class CourseModule(
    val id: UUID,
    val position: Int,
    val title: String,
    val lessons: List<Lesson>,
) {
    init {
        require(title.isNotBlank() && title == title.trim() && title.length <= Lesson.MAX_TITLE) { "Invalid module title" }
        require(lessons.isNotEmpty()) { "A module has at least one lesson" }
    }
}

/** Published syllabus of a course. Revisions are never edited: corrections create a new revision. */
data class CourseRevision(
    val id: UUID,
    val courseId: UUID,
    val number: Int,
    val modules: List<CourseModule>,
    val publishedBy: UUID,
    val publishedAt: Instant,
) {
    val lessons: List<Lesson> get() = modules.flatMap { it.lessons }

    fun lesson(lessonId: UUID): Lesson? = lessons.firstOrNull { it.id == lessonId }

    fun lessonByKey(key: String): Lesson? = lessons.firstOrNull { it.activityKey == key }
}

data class LessonCompletion(
    val enrollmentId: UUID,
    val lessonId: UUID,
    val completedAt: Instant,
)

data class ExerciseAttempt(
    val enrollmentId: UUID,
    val lessonId: UUID,
    val number: Int,
    val answers: List<Int>,
    val scorePercent: Int,
    val passed: Boolean,
    val submittedAt: Instant,
)

/** Progress computed by the server over the enrollment's pinned revision; clients never send it. */
data class LearningProgress(
    val enrollmentId: UUID,
    val revisionId: UUID,
    val revisionNumber: Int,
    val completedLessonIds: Set<UUID>,
    val totalLessons: Int,
) {
    val percent: Int get() = if (totalLessons == 0) 0 else completedLessonIds.size * 100 / totalLessons
}
