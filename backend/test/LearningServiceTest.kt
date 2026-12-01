package com.nexora.backend

import com.nexora.backend.application.learning.ExerciseDraft
import com.nexora.backend.application.learning.LearningService
import com.nexora.backend.application.learning.LessonDraft
import com.nexora.backend.application.learning.ModuleDraft
import com.nexora.backend.application.learning.QuestionDraft
import com.nexora.backend.application.learning.SyllabusDraft
import com.nexora.backend.application.multitenant.DomainConflictException
import com.nexora.backend.application.multitenant.DomainValidationException
import com.nexora.backend.application.multitenant.ForbiddenOperationException
import com.nexora.backend.application.multitenant.ResourceNotFoundException
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.courses.CourseStatus
import com.nexora.backend.domain.learning.LessonKind
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LearningServiceTest {
    private val company = UUID.randomUUID()
    private val course = UUID.randomUUID()
    private val otherCourse = UUID.randomUUID()
    private val trainer = UUID.randomUUID()
    private val student = UUID.randomUUID()
    private val classmate = UUID.randomUUID()
    private val store = InMemoryLearningStore().apply {
        courses[course] = InMemoryLearningStore.CourseState(company, CourseStatus.PUBLISHED)
        courses[otherCourse] = InMemoryLearningStore.CourseState(company, CourseStatus.PUBLISHED)
        trainers += course to trainer
        trainers += otherCourse to trainer
        enrollments += InMemoryLearningStore.EnrollmentState(UUID.randomUUID(), course, student)
        enrollments += InMemoryLearningStore.EnrollmentState(UUID.randomUUID(), course, classmate)
    }
    private val service = LearningService(store.transactions, store)

    private val syllabus = SyllabusDraft(listOf(
        ModuleDraft("Fundamentos", listOf(
            LessonDraft("intro", "Introducción", LessonKind.TEXT, body = "Hola", resourceUrl = "https://example.org/guia.pdf"),
            LessonDraft(
                "quiz-1", "Comprobación", LessonKind.EXERCISE, prerequisiteKey = "intro",
                exercise = ExerciseDraft(maxAttempts = 2, passingScorePercent = 50, questions = listOf(
                    QuestionDraft("2+2", listOf("3", "4"), correctOption = 1),
                    QuestionDraft("Kotlin es", listOf("un lenguaje", "un editor"), correctOption = 0),
                )),
            ),
        )),
        ModuleDraft("Cierre", listOf(LessonDraft("final", "Final", LessonKind.TEXT, prerequisiteKey = "quiz-1"))),
    ))

    @Test
    fun `assigned trainer publishes immutable numbered revisions with server ids`(): Unit = runBlocking {
        val first = service.publishRevision(principal(trainer), company, course, syllabus)
        val second = service.publishRevision(principal(trainer), company, course, syllabus)

        assertEquals(1, first.number)
        assertEquals(2, second.number)
        assertEquals(first.lessons.map { it.activityKey }, second.lessons.map { it.activityKey })
        assertTrue(first.lessons.map { it.id }.intersect(second.lessons.map { it.id }.toSet()).isEmpty())
        assertEquals(listOf(0, 1, 2), first.lessons.map { it.position })
    }

    @Test
    fun `only assigned trainers publish, archived courses keep their syllabus and invalid syllabi are rejected`(): Unit = runBlocking {
        assertFailsWith<ForbiddenOperationException> { service.publishRevision(principal(student), company, course, syllabus) }
        assertFailsWith<ResourceNotFoundException> { service.publishRevision(principal(trainer), UUID.randomUUID(), course, syllabus) }

        val duplicated = SyllabusDraft(listOf(ModuleDraft("M", listOf(
            LessonDraft("a", "A", LessonKind.TEXT), LessonDraft("a", "B", LessonKind.TEXT),
        ))))
        val forwardPrerequisite = SyllabusDraft(listOf(ModuleDraft("M", listOf(
            LessonDraft("a", "A", LessonKind.TEXT, prerequisiteKey = "b"), LessonDraft("b", "B", LessonKind.TEXT),
        ))))
        val unsafeUrl = SyllabusDraft(listOf(ModuleDraft("M", listOf(
            LessonDraft("a", "A", LessonKind.TEXT, resourceUrl = "javascript:alert(1)"),
        ))))
        val badExercise = SyllabusDraft(listOf(ModuleDraft("M", listOf(
            LessonDraft("a", "A", LessonKind.EXERCISE, exercise = ExerciseDraft(1, 50, listOf(QuestionDraft("Q", listOf("x", "y"), 5)))),
        ))))
        for (invalid in listOf(SyllabusDraft(emptyList()), duplicated, forwardPrerequisite, unsafeUrl, badExercise)) {
            assertFailsWith<DomainValidationException> { service.publishRevision(principal(trainer), company, course, invalid) }
        }

        store.courses.getValue(course).status = CourseStatus.ARCHIVED
        assertEquals("course_archived", assertFailsWith<DomainConflictException> {
            service.publishRevision(principal(trainer), company, course, syllabus)
        }.code)
        assertTrue(store.revisions.isEmpty())
    }

    @Test
    fun `students need an enrollment and a published syllabus, and see the revision pinned on first access`(): Unit = runBlocking {
        assertFailsWith<ResourceNotFoundException> { service.openCourse(principal(UUID.randomUUID()), course) }
        assertEquals("syllabus_not_published", assertFailsWith<DomainConflictException> {
            service.openCourse(principal(student), course)
        }.code)

        val first = service.publishRevision(principal(trainer), company, course, syllabus)
        assertEquals(first.id, service.openCourse(principal(student), course).revision.id)

        val correction = service.publishRevision(principal(trainer), company, course, syllabus)
        assertEquals(first.id, service.openCourse(principal(student), course).revision.id, "existing students keep their revision")
        assertEquals(correction.id, service.openCourse(principal(classmate), course).revision.id, "first access pins the latest")
    }

    @Test
    fun `lessons complete in prerequisite order, idempotently, with server computed progress`(): Unit = runBlocking {
        val revision = service.publishRevision(principal(trainer), company, course, syllabus)
        val (intro, quiz, final) = revision.lessons

        assertEquals("prerequisite_not_completed", assertFailsWith<DomainConflictException> {
            service.completeLesson(principal(student), course, final.id)
        }.code)
        assertEquals(33, service.completeLesson(principal(student), course, intro.id).percent)
        assertEquals(33, service.completeLesson(principal(student), course, intro.id).percent)
        assertEquals(1, store.completions.size)

        assertEquals("exercise_requires_attempt", assertFailsWith<DomainConflictException> {
            service.completeLesson(principal(student), course, quiz.id)
        }.code)
        assertFailsWith<ResourceNotFoundException> { service.completeLesson(principal(student), course, UUID.randomUUID()) }
        assertEquals(0, service.openCourse(principal(classmate), course).progress.percent, "progress is per enrollment")
    }

    @Test
    fun `lessons from another course or revision are rejected`(): Unit = runBlocking {
        val mine = service.publishRevision(principal(trainer), company, course, syllabus)
        service.openCourse(principal(student), course)
        val foreign = service.publishRevision(principal(trainer), company, otherCourse, syllabus)
        val newer = service.publishRevision(principal(trainer), company, course, syllabus)

        assertFailsWith<ResourceNotFoundException> { service.completeLesson(principal(student), course, foreign.lessons.first().id) }
        assertFailsWith<ResourceNotFoundException> { service.completeLesson(principal(student), course, newer.lessons.first().id) }
        assertEquals(33, service.completeLesson(principal(student), course, mine.lessons.first().id).percent)
    }

    @Test
    fun `exercise attempts are graded by the server, limited and complete the lesson when passed`(): Unit = runBlocking {
        val revision = service.publishRevision(principal(trainer), company, course, syllabus)
        val (intro, quiz, final) = revision.lessons
        assertEquals("prerequisite_not_completed", assertFailsWith<DomainConflictException> {
            service.submitAttempt(principal(student), course, quiz.id, listOf(1, 0))
        }.code)
        service.completeLesson(principal(student), course, intro.id)

        assertFailsWith<DomainValidationException> { service.submitAttempt(principal(student), course, quiz.id, listOf(1)) }
        assertFailsWith<DomainValidationException> { service.submitAttempt(principal(student), course, quiz.id, listOf(1, 9)) }

        val failed = service.submitAttempt(principal(student), course, quiz.id, listOf(0, 1))
        assertEquals(0, failed.attempt.scorePercent)
        assertFalse(failed.attempt.passed)
        assertEquals(33, failed.progress.percent)

        val passed = service.submitAttempt(principal(student), course, quiz.id, listOf(1, 1))
        assertEquals(2, passed.attempt.number)
        assertEquals(50, passed.attempt.scorePercent)
        assertTrue(passed.attempt.passed)
        assertEquals(66, passed.progress.percent)
        assertEquals("exercise_already_passed", assertFailsWith<DomainConflictException> {
            service.submitAttempt(principal(student), course, quiz.id, listOf(1, 0))
        }.code)
        assertEquals(100, service.completeLesson(principal(student), course, final.id).percent)
    }

    @Test
    fun `attempts stop at the maximum and failed tries are kept`(): Unit = runBlocking {
        val revision = service.publishRevision(principal(trainer), company, course, syllabus)
        service.completeLesson(principal(student), course, revision.lessons[0].id)
        val quiz = revision.lessons[1].id
        repeat(2) { service.submitAttempt(principal(student), course, quiz, listOf(0, 1)) }

        assertEquals("attempts_exhausted", assertFailsWith<DomainConflictException> {
            service.submitAttempt(principal(student), course, quiz, listOf(1, 0))
        }.code)
        assertEquals(listOf(1, 2), store.attempts.map { it.number })
        assertEquals(2, service.openCourse(principal(student), course).attempts.size)
    }

    @Test
    fun `archived courses stay readable with their history but accept no new progress`(): Unit = runBlocking {
        val revision = service.publishRevision(principal(trainer), company, course, syllabus)
        service.completeLesson(principal(student), course, revision.lessons[0].id)
        store.courses.getValue(course).status = CourseStatus.ARCHIVED

        val view = service.openCourse(principal(student), course)
        assertFalse(view.canProgress)
        assertEquals(33, view.progress.percent)
        assertEquals("course_read_only", assertFailsWith<DomainConflictException> {
            service.submitAttempt(principal(student), course, revision.lessons[1].id, listOf(1, 0))
        }.code)
        assertEquals(33, service.completeLesson(principal(student), course, revision.lessons[0].id).percent, "repeat stays idempotent")
    }

    private fun principal(userId: UUID) = AuthenticatedPrincipal(
        userId = userId,
        issuer = "https://auth.example.test",
        audience = "authenticated",
        expiresAt = Instant.parse("2030-01-01T00:00:00Z"),
    )
}
