package com.nexora.backend.adapter.persistence.postgres

import com.nexora.backend.application.courses.CourseAdminActions
import com.nexora.backend.application.courses.CourseAdminFilter
import com.nexora.backend.application.courses.CourseAdminItem
import com.nexora.backend.application.courses.CourseAdminTrainer
import com.nexora.backend.application.courses.StaffCourseAdministration
import com.nexora.backend.application.multitenant.ResourceNotFoundException
import com.nexora.backend.application.persistence.TransactionManager
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.multitenant.PageRequest
import com.nexora.backend.domain.multitenant.PagedResult
import java.sql.Connection
import java.sql.ResultSet
import java.util.UUID

class PostgresStaffCourseAdministration(private val transactions: TransactionManager) : StaffCourseAdministration {
    override suspend fun list(
        actor: AuthenticatedPrincipal, filter: CourseAdminFilter, page: PageRequest,
    ): PagedResult<CourseAdminItem> = transactions.inAuthenticatedTransaction(actor, readOnly = true) { session ->
        session.connection.courseAdminPage(
            "SELECT (s.course).*, s.actor_role FROM nexora.list_staff_courses(?, ?, ?, ?) s",
            filter, page, actor.userId,
        )
    }

    override suspend fun hasStaffAccess(actor: AuthenticatedPrincipal): Boolean =
        transactions.inAuthenticatedTransaction(actor, readOnly = true) { session ->
            session.connection.prepareStatement(
                """
                SELECT EXISTS (
                    SELECT 1 FROM nexora.company_memberships m
                    JOIN nexora.companies c ON c.id = m.company_id
                    WHERE m.user_id = ? AND m.status = 'active'
                      AND m.role IN ('company_admin', 'trainer') AND c.status = 'active'
                )
                """.trimIndent(),
            ).use { statement ->
                statement.setObject(1, actor.userId)
                statement.executeQuery().use { rows -> rows.next() && rows.getBoolean(1) }
            }
        }

    override suspend fun listTrainers(
        actor: AuthenticatedPrincipal, companyId: UUID, page: PageRequest,
    ): PagedResult<CourseAdminTrainer> = transactions.inAuthenticatedTransaction(actor, readOnly = true) { session ->
        val admin = session.connection.prepareStatement("SELECT nexora.is_active_company_admin(?)").use { statement ->
            statement.setObject(1, companyId)
            statement.executeQuery().use { rows -> rows.next() && rows.getBoolean(1) }
        }
        if (!admin) throw ResourceNotFoundException("company_not_found", "Company not found")
        val items = session.connection.prepareStatement("SELECT * FROM nexora.list_course_admin_trainers(?, ?, ?)").use { statement ->
            statement.setObject(1, companyId)
            statement.setInt(2, page.limit + 1)
            statement.setInt(3, page.offset)
            statement.executeQuery().use { rows ->
                buildList {
                    while (rows.next()) add(CourseAdminTrainer(rows.getObject("id", UUID::class.java), rows.getString("display_name")))
                }
            }
        }
        PagedResult(items.take(page.limit), page.limit, page.offset, items.size > page.limit)
    }
}

internal fun Connection.courseAdminPage(
    sql: String, filter: CourseAdminFilter, page: PageRequest, actorId: UUID? = null,
): PagedResult<CourseAdminItem> {
    val items = prepareStatement(sql).use { statement ->
        statement.setObject(1, filter.companyId)
        statement.setString(2, filter.search)
        statement.setInt(3, page.limit + 1)
        statement.setInt(4, page.offset)
        statement.executeQuery().use { rows ->
            buildList {
                while (rows.next()) add(rows.adminCourse(actorId))
            }
        }
    }
    return PagedResult(items.take(page.limit), page.limit, page.offset, items.size > page.limit)
}

private fun ResultSet.adminCourse(actorId: UUID?): CourseAdminItem {
    val active = getString("company_status") == "active"
    val status = getString("status")
    val draft = status == "draft"
    val published = status == "published"
    val role = if (actorId != null) getString("actor_role") else null
    val primary = getObject("primary_trainer_id", UUID::class.java)
    val primaryActive = getBoolean("primary_active")
    val trainer = active && role == "trainer" // SQL only returns courses assigned to this trainer.
    val companyAdmin = active && role == "company_admin"
    val platform = actorId == null
    val platformAdmin = active && platform
    // The company admin publishes and archives without a primary trainer; a trainer only as active primary.
    val controlsPublication = companyAdmin || (primaryActive && (platformAdmin || (trainer && primary == actorId)))
    val authors = trainer || companyAdmin || platformAdmin
    // V31: the platform admin edits published courses too and archives whatever the company or trainer state.
    val editable = draft || (published && platformAdmin)
    return CourseAdminItem(
        id = getObject("id", UUID::class.java),
        companyId = getObject("company_id", UUID::class.java),
        companyName = getString("company_name"),
        companyStatus = getString("company_status"),
        title = getString("title"),
        status = status,
        visibility = getString("visibility"),
        categoryId = getObject("category_id", UUID::class.java),
        topicIds = uuidSet("topic_ids"),
        trainerIds = if (companyAdmin) uuidSet("trainer_ids") else emptySet(),
        primaryTrainerId = if (companyAdmin) primary else null,
        primaryTrainerActive = primaryActive,
        priceMinor = getLong("price_minor"),
        currency = getString("currency"),
        actions = CourseAdminActions(
            editTitle = editable && authors,
            classify = editable && authors,
            assignTrainers = companyAdmin && (draft || published),
            removeTrainers = companyAdmin && draft,
            publish = draft && controlsPublication,
            archive = published && (controlsPublication || platform),
            publishRevision = authors && (draft || published),
        ),
    )
}
