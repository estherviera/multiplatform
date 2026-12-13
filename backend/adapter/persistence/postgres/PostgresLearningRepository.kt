package com.nexora.backend.adapter.persistence.postgres

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.nexora.backend.application.learning.AuthoringContext
import com.nexora.backend.application.learning.LearnerContext
import com.nexora.backend.application.learning.LearningRepository
import com.nexora.backend.application.multitenant.DomainConflictException
import com.nexora.backend.application.multitenant.ForbiddenOperationException
import com.nexora.backend.application.persistence.TransactionalSession
import com.nexora.backend.domain.courses.CourseStatus
import com.nexora.backend.domain.learning.CourseModule
import com.nexora.backend.domain.learning.CourseRevision
import com.nexora.backend.domain.learning.ExerciseAttempt
import com.nexora.backend.domain.learning.ExerciseQuestion
import com.nexora.backend.domain.learning.ExerciseRules
import com.nexora.backend.domain.learning.Lesson
import com.nexora.backend.domain.learning.LessonCompletion
import com.nexora.backend.domain.learning.LessonKind
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Timestamp
import java.sql.Types
import java.time.Instant
import java.util.Locale
import java.util.UUID

/**
 * Phase 5 persistence (V14). Writes go through RLS as `app_runtime`; triggers re-check prerequisites,
 * exercise completion, attempt sequence and recompute the score, so the stored grade is the database's.
 */
class PostgresLearningRepository : LearningRepository {
    override fun lockAuthoringContext(session: TransactionalSession, companyId: UUID, courseId: UUID): AuthoringContext? =
        query(session, "SELECT * FROM nexora.lock_course_authoring(?, ?)", {
            setObject(1, companyId)
            setObject(2, courseId)
        }) { rows ->
            AuthoringContext(
                courseId = courseId,
                companyId = companyId,
                status = CourseStatus.valueOf(rows.getString("course_status").uppercase(Locale.ROOT)),
                actorIsAssignedActiveTrainer = rows.getBoolean("assigned_active_trainer"),
                latestRevisionNumber = rows.getInt("latest_revision").takeUnless { rows.wasNull() },
            )
        }.firstOrNull()

    override fun insertRevision(
        session: TransactionalSession,
        revisionId: UUID,
        courseId: UUID,
        number: Int,
        modules: List<CourseModule>,
        publishedAt: Instant,
    ): CourseRevision = translating {
        val publishedBy = query(session, INSERT_REVISION, {
            setObject(1, revisionId)
            setObject(2, courseId)
            setInt(3, number)
            setTimestamp(4, Timestamp.from(publishedAt))
        }) { it.getObject("published_by", UUID::class.java) }.single()

        session.connection.prepareStatement(INSERT_MODULE).use { statement ->
            for (module in modules) {
                statement.setObject(1, module.id)
                statement.setObject(2, revisionId)
                statement.setInt(3, module.position)
                statement.setString(4, module.title)
                statement.addBatch()
            }
            statement.executeBatch()
        }
        // Lessons are inserted in position order so each prerequisite already exists (self foreign key).
        session.connection.prepareStatement(INSERT_LESSON).use { statement ->
            for (module in modules) for (lesson in module.lessons) {
                statement.setObject(1, lesson.id)
                statement.setObject(2, revisionId)
                statement.setObject(3, module.id)
                statement.setString(4, lesson.activityKey)
                statement.setInt(5, lesson.position)
                statement.setString(6, lesson.title)
                statement.setString(7, lesson.kind.name.lowercase(Locale.ROOT))
                statement.setString(8, lesson.body)
                statement.setString(9, lesson.resourceUrl)
                statement.setString(10, lesson.prerequisiteKey)
                if (lesson.exercise == null) statement.setNull(11, Types.OTHER)
                else statement.setString(11, mapper.writeValueAsString(lesson.exercise))
                statement.executeUpdate()
            }
        }
        CourseRevision(revisionId, courseId, number, modules, publishedBy, publishedAt)
    }

    override fun findRevision(session: TransactionalSession, revisionId: UUID): CourseRevision? =
        query(session, "$SELECT_REVISION WHERE id = ?", { setObject(1, revisionId) }) { it.revisionHeader() }
            .firstOrNull()?.let { loadRevision(session, it) }

    override fun findLatestRevision(session: TransactionalSession, courseId: UUID): CourseRevision? =
        query(session, "$SELECT_REVISION WHERE course_id = ? ORDER BY number DESC LIMIT 1", { setObject(1, courseId) }) {
            it.revisionHeader()
        }.firstOrNull()?.let { loadRevision(session, it) }

    override fun findRevisionByNumber(session: TransactionalSession, courseId: UUID, number: Int): CourseRevision? =
        query(session, "$SELECT_REVISION WHERE course_id = ? AND number = ?", {
            setObject(1, courseId)
            setInt(2, number)
        }) { it.revisionHeader() }.firstOrNull()?.let { loadRevision(session, it) }

    override fun lockLearnerContext(session: TransactionalSession, courseId: UUID): LearnerContext? =
        query(session, "SELECT * FROM nexora.lock_learner_enrollment(?)", { setObject(1, courseId) }) { rows ->
            LearnerContext(
                enrollmentId = rows.getObject("enrollment_id", UUID::class.java),
                courseId = courseId,
                courseStatus = CourseStatus.valueOf(rows.getString("course_status").uppercase(Locale.ROOT)),
                companyActive = rows.getBoolean("company_active"),
                pinnedRevisionId = rows.getObject("pinned_revision", UUID::class.java),
            )
        }.firstOrNull()

    override fun pinRevision(session: TransactionalSession, enrollmentId: UUID, revisionId: UUID, pinnedAt: Instant) {
        translating {
            session.connection.prepareStatement(PIN_REVISION).use { statement ->
                statement.setObject(1, enrollmentId)
                statement.setObject(2, revisionId)
                statement.setTimestamp(3, Timestamp.from(pinnedAt))
                statement.setObject(4, revisionId)
                check(statement.executeUpdate() == 1) { "Expected to pin one revision" }
            }
        }
    }

    override fun listCompletions(session: TransactionalSession, enrollmentId: UUID): List<LessonCompletion> =
        query(session, "SELECT enrollment_id, lesson_id, completed_at FROM nexora.lesson_completions WHERE enrollment_id = ?", {
            setObject(1, enrollmentId)
        }) { rows ->
            LessonCompletion(
                rows.getObject("enrollment_id", UUID::class.java),
                rows.getObject("lesson_id", UUID::class.java),
                rows.getTimestamp("completed_at").toInstant(),
            )
        }

    override fun insertCompletion(
        session: TransactionalSession,
        enrollmentId: UUID,
        revisionId: UUID,
        lessonId: UUID,
        completedAt: Instant,
    ): LessonCompletion = translating {
        query(session, INSERT_COMPLETION, {
            setObject(1, enrollmentId)
            setObject(2, revisionId)
            setObject(3, lessonId)
            setTimestamp(4, Timestamp.from(completedAt))
        }) { rows -> LessonCompletion(enrollmentId, lessonId, rows.getTimestamp("completed_at").toInstant()) }.single()
    }

    override fun listAttempts(session: TransactionalSession, enrollmentId: UUID): List<ExerciseAttempt> =
        query(session, "$SELECT_ATTEMPT WHERE enrollment_id = ? ORDER BY lesson_id, attempt_number", {
            setObject(1, enrollmentId)
        }, ::attempt)

    override fun insertAttempt(session: TransactionalSession, revisionId: UUID, attempt: ExerciseAttempt): ExerciseAttempt =
        translating {
            // score_percent and passed are recomputed by the trigger; the stored values are returned.
            query(session, INSERT_ATTEMPT, {
                setObject(1, attempt.enrollmentId)
                setObject(2, revisionId)
                setObject(3, attempt.lessonId)
                setInt(4, attempt.number)
                setString(5, mapper.writeValueAsString(attempt.answers))
                setInt(6, attempt.scorePercent)
                setBoolean(7, attempt.passed)
                setTimestamp(8, Timestamp.from(attempt.submittedAt))
            }, ::attempt).single()
        }

    private data class RevisionHeader(val id: UUID, val courseId: UUID, val number: Int, val publishedBy: UUID, val publishedAt: Instant)

    private fun ResultSet.revisionHeader() = RevisionHeader(
        getObject("id", UUID::class.java),
        getObject("course_id", UUID::class.java),
        getInt("number"),
        getObject("published_by", UUID::class.java),
        getTimestamp("published_at").toInstant(),
    )

    private fun loadRevision(session: TransactionalSession, header: RevisionHeader): CourseRevision {
        val lessonsByModule = query(session, SELECT_LESSONS, { setObject(1, header.id) }) { rows ->
            rows.getObject("module_id", UUID::class.java) to Lesson(
                id = rows.getObject("id", UUID::class.java),
                activityKey = rows.getString("activity_key"),
                position = rows.getInt("position"),
                title = rows.getString("title"),
                kind = LessonKind.valueOf(rows.getString("kind").uppercase(Locale.ROOT)),
                body = rows.getString("body"),
                resourceUrl = rows.getString("resource_url"),
                prerequisiteKey = rows.getString("prerequisite_key"),
                exercise = rows.getString("exercise")?.let { exerciseRules(mapper.readTree(it)) },
            )
        }.groupBy({ it.first }, { it.second })
        val modules = query(session, SELECT_MODULES, { setObject(1, header.id) }) { rows ->
            val id = rows.getObject("id", UUID::class.java)
            CourseModule(id, rows.getInt("position"), rows.getString("title"), lessonsByModule[id].orEmpty())
        }
        return CourseRevision(header.id, header.courseId, header.number, modules, header.publishedBy, header.publishedAt)
    }

    private fun exerciseRules(node: JsonNode) = ExerciseRules(
        maxAttempts = node["maxAttempts"].intValue(),
        passingScorePercent = node["passingScorePercent"].intValue(),
        questions = node["questions"].map { question ->
            ExerciseQuestion(
                prompt = question["prompt"].textValue(),
                options = question["options"].map { it.textValue() },
                correctOption = question["correctOption"].intValue(),
            )
        },
    )

    private fun attempt(rows: ResultSet) = ExerciseAttempt(
        enrollmentId = rows.getObject("enrollment_id", UUID::class.java),
        lessonId = rows.getObject("lesson_id", UUID::class.java),
        number = rows.getInt("attempt_number"),
        answers = mapper.readTree(rows.getString("answers")).map { it.intValue() },
        scorePercent = rows.getInt("score_percent"),
        passed = rows.getBoolean("passed"),
        submittedAt = rows.getTimestamp("submitted_at").toInstant(),
    )

    private fun <T> query(
        session: TransactionalSession,
        sql: String,
        bind: PreparedStatement.() -> Unit,
        map: (ResultSet) -> T,
    ): List<T> = session.connection.prepareStatement(sql).use { statement ->
        statement.bind()
        statement.executeQuery().use { rows -> buildList { while (rows.next()) add(map(rows)) } }
    }

    /** Map database invariant violations to stable domain errors instead of a generic 500. */
    private fun <T> translating(block: () -> T): T = try {
        block()
    } catch (error: SQLException) {
        throw when (error.sqlState) {
            "23505" -> DomainConflictException("concurrent_change", "The syllabus or progress changed concurrently; retry")
            "23503", "23514" -> DomainConflictException("learning_rule_violated", "This change breaks a learning rule")
            "42501" -> ForbiddenOperationException("learning_forbidden", "This operation is not allowed for you")
            else -> error
        }
    }

    private companion object {
        val mapper = ObjectMapper()

        const val SELECT_REVISION = "SELECT id, course_id, number, published_by, published_at FROM nexora.course_revisions"
        const val INSERT_REVISION = """
            INSERT INTO nexora.course_revisions (id, course_id, number, published_at) VALUES (?, ?, ?, ?)
            RETURNING published_by
        """
        const val INSERT_MODULE = "INSERT INTO nexora.revision_modules (id, revision_id, position, title) VALUES (?, ?, ?, ?)"
        const val INSERT_LESSON = """
            INSERT INTO nexora.revision_lessons
                (id, revision_id, module_id, activity_key, position, title, kind, body, resource_url, prerequisite_key, exercise)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb)
        """
        const val SELECT_MODULES = "SELECT id, position, title FROM nexora.revision_modules WHERE revision_id = ? ORDER BY position"
        const val SELECT_LESSONS = """
            SELECT id, module_id, activity_key, position, title, kind, body, resource_url, prerequisite_key, exercise::text AS exercise
              FROM nexora.revision_lessons WHERE revision_id = ? ORDER BY position
        """
        const val PIN_REVISION = """
            INSERT INTO nexora.enrollment_revisions (enrollment_id, course_id, revision_id, pinned_at)
            SELECT ?, r.course_id, ?, ? FROM nexora.course_revisions r WHERE r.id = ?
        """
        const val INSERT_COMPLETION = """
            INSERT INTO nexora.lesson_completions (enrollment_id, revision_id, lesson_id, completed_at)
            VALUES (?, ?, ?, ?) RETURNING completed_at
        """
        const val ATTEMPT_COLUMNS = "enrollment_id, lesson_id, attempt_number, answers::text AS answers, score_percent, passed, submitted_at"
        const val SELECT_ATTEMPT = "SELECT $ATTEMPT_COLUMNS FROM nexora.exercise_attempts"
        const val INSERT_ATTEMPT = """
            INSERT INTO nexora.exercise_attempts
                (enrollment_id, revision_id, lesson_id, attempt_number, answers, score_percent, passed, submitted_at)
            VALUES (?, ?, ?, ?, ?::jsonb, ?, ?, ?)
            RETURNING $ATTEMPT_COLUMNS
        """
    }
}
