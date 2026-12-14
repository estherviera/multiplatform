package com.nexora.backend.adapter.persistence.postgres

import com.nexora.backend.application.courses.CoursePublicationContext
import com.nexora.backend.application.courses.CoursePublicationRepository
import com.nexora.backend.application.courses.DraftCourseChange
import com.nexora.backend.application.courses.DraftCourseEditAccess
import com.nexora.backend.application.courses.DraftCourseManagementContext
import com.nexora.backend.application.courses.DraftCourseManagementRepository
import com.nexora.backend.application.persistence.TransactionManager
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.courses.Course
import com.nexora.backend.domain.courses.CourseStatus
import com.nexora.backend.domain.courses.CourseVisibility
import com.nexora.backend.domain.courses.DraftCourseDetails
import com.nexora.backend.domain.multitenant.CompanyRole
import com.nexora.backend.domain.multitenant.CompanyStatus
import com.nexora.backend.domain.multitenant.MembershipStatus
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.util.Currency
import java.util.Locale
import java.util.UUID

class PostgresCourseManagementRepository(
    private val transactionManager: TransactionManager,
) : DraftCourseManagementRepository, CoursePublicationRepository {
    override suspend fun updateDraft(
        principal: AuthenticatedPrincipal,
        companyId: UUID,
        courseId: UUID,
        change: DraftCourseChange,
        update: (DraftCourseManagementContext) -> DraftCourseDetails?,
    ): DraftCourseDetails? = transactionManager.inAuthenticatedTransaction(principal) { session ->
        val operation = when (change) {
            is DraftCourseChange.Classify -> Operation("classify", category = change.categoryId, topics = change.topicIds)
            is DraftCourseChange.AssignTrainer -> Operation("assign", target = change.userId)
            is DraftCourseChange.RemoveTrainer -> Operation("remove", target = change.userId)
            is DraftCourseChange.SetPrimaryTrainer -> Operation("primary", target = change.userId)
        }
        val connection = session.connection
        val current = load(connection, companyId, courseId, operation) ?: return@inAuthenticatedTransaction null
        val updated = update(
            DraftCourseManagementContext(current.details, current.access, current.referencesAvailable, current.targetActive),
        ) ?: return@inAuthenticatedTransaction null

        if (apply(connection, companyId, courseId, operation, updated.course)) updated else null
    }

    override suspend fun transition(
        principal: AuthenticatedPrincipal,
        companyId: UUID,
        courseId: UUID,
        update: (CoursePublicationContext) -> DraftCourseDetails?,
    ): DraftCourseDetails? = transactionManager.inAuthenticatedTransaction(principal) { session ->
        val connection = session.connection
        val current = load(connection, companyId, courseId, Operation("publish")) ?: return@inAuthenticatedTransaction null
        val updated = update(
            CoursePublicationContext(current.details, current.access, current.primaryActive, current.latestRevisionUsable),
        ) ?: return@inAuthenticatedTransaction null
        val operation = when (updated.course.status) {
            CourseStatus.PUBLISHED -> Operation("publish")
            CourseStatus.ARCHIVED -> Operation("archive")
            CourseStatus.DRAFT -> error("Publication cannot return a draft")
        }
        if (apply(connection, companyId, courseId, operation, updated.course)) updated else null
    }

    private fun load(connection: Connection, companyId: UUID, courseId: UUID, operation: Operation): LockedCourse? =
        connection.prepareStatement(LOAD).use { statement ->
            val topics = connection.createArrayOf("uuid", operation.topics.toTypedArray())
            try {
                statement.bindOperation(companyId, courseId, operation, topics)
                statement.executeQuery().use { rows ->
                    if (!rows.next()) return null
                    val course = Course(
                        id = courseId,
                        companyId = companyId,
                        title = rows.getString("title"),
                        status = CourseStatus.valueOf(rows.getString("course_status").uppercase(Locale.ROOT)),
                        visibility = CourseVisibility.valueOf(rows.getString("course_visibility").uppercase(Locale.ROOT)),
                        priceMinor = rows.getLong("price_minor"),
                        currency = Currency.getInstance(rows.getString("currency")),
                    )
                    LockedCourse(
                        details = DraftCourseDetails(
                            course = course,
                            categoryId = rows.getObject("category_id", UUID::class.java),
                            topicIds = rows.uuidSet("topic_ids"),
                            trainerIds = rows.uuidSet("trainer_ids"),
                            primaryTrainerId = rows.getObject("primary_trainer_id", UUID::class.java),
                        ),
                        access = DraftCourseEditAccess(
                            CompanyStatus.ACTIVE, CompanyRole.fromDb(rows.getString("actor_role")),
                            MembershipStatus.ACTIVE, rows.getBoolean("actor_assigned"),
                        ),
                        referencesAvailable = rows.getBoolean("references_available"),
                        targetActive = rows.getBoolean("target_active"),
                        primaryActive = rows.getBoolean("primary_active"),
                        latestRevisionUsable = rows.getBoolean("latest_revision_usable"),
                    )
                }
            } finally {
                topics.free()
            }
        }

    private fun apply(
        connection: Connection,
        companyId: UUID,
        courseId: UUID,
        operation: Operation,
        course: Course,
    ): Boolean = connection.prepareStatement(APPLY).use { statement ->
        val topics = connection.createArrayOf("uuid", operation.topics.toTypedArray())
        try {
            statement.bindOperation(companyId, courseId, operation, topics)
            statement.setString(7, course.visibility.name.lowercase(Locale.ROOT))
            statement.setLong(8, course.priceMinor)
            statement.setString(9, course.currency.currencyCode)
            statement.executeQuery().use { rows -> rows.next() && rows.getBoolean(1) }
        } finally {
            topics.free()
        }
    }

    private fun PreparedStatement.bindOperation(
        companyId: UUID, courseId: UUID, operation: Operation, topics: java.sql.Array,
    ) {
        setObject(1, companyId)
        setObject(2, courseId)
        setString(3, operation.name)
        setObject(4, operation.target)
        setObject(5, operation.category)
        setArray(6, topics)
    }

    private data class Operation(
        val name: String,
        val target: UUID? = null,
        val category: UUID? = null,
        val topics: Set<UUID> = emptySet(),
    )

    private data class LockedCourse(
        val details: DraftCourseDetails,
        val access: DraftCourseEditAccess,
        val referencesAvailable: Boolean,
        val targetActive: Boolean,
        val primaryActive: Boolean,
        val latestRevisionUsable: Boolean,
    )

    private companion object {
        const val LOAD = "SELECT * FROM nexora.lock_course_change(?, ?, ?, ?::uuid, ?::uuid, ?)"
        const val APPLY = "SELECT nexora.apply_course_change(?, ?, ?, ?::uuid, ?::uuid, ?, ?, ?, ?)"
    }
}

internal fun ResultSet.uuidSet(column: String): Set<UUID> {
    val values = getArray(column)
    return try {
        (values.array as Array<*>).map { UUID.fromString(it.toString()) }.toSet()
    } finally {
        values.free()
    }
}
