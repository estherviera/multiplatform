package com.nexora.backend.adapter.persistence.postgres

import com.nexora.backend.application.courses.DraftCourseEditAccess
import com.nexora.backend.application.courses.DraftCourseEditor
import com.nexora.backend.application.persistence.TransactionManager
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.courses.Course
import com.nexora.backend.domain.multitenant.CompanyRole
import com.nexora.backend.domain.multitenant.CompanyStatus
import com.nexora.backend.domain.multitenant.MembershipStatus
import java.util.UUID

class PostgresDraftCourseEditor(
    private val transactionManager: TransactionManager,
) : DraftCourseEditor {
    override suspend fun editIfAuthorized(
        principal: AuthenticatedPrincipal,
        companyId: UUID,
        courseId: UUID,
        edit: (Course, DraftCourseEditAccess) -> Course?,
    ): Course? = transactionManager.inAuthenticatedTransaction(principal) { session ->
        val connection = session.connection
        val (title, assigned) = connection.prepareStatement(LOCK_AUTHORIZED_DRAFT).use { statement ->
            statement.setObject(1, companyId)
            statement.setObject(2, courseId)
            statement.executeQuery().use { rows ->
                if (rows.next()) rows.getString("title") to rows.getBoolean("assigned") else null
            }
        } ?: return@inAuthenticatedTransaction null

        val draft = Course(courseId, companyId, title)
        // The locking query only returns a row for an assigned trainer or an active company admin.
        val access = DraftCourseEditAccess(
            CompanyStatus.ACTIVE, if (assigned) CompanyRole.TRAINER else CompanyRole.COMPANY_ADMIN,
            MembershipStatus.ACTIVE, assignedToCourse = assigned,
        )
        val updated = edit(draft, access) ?: return@inAuthenticatedTransaction null
        check(updated == draft.copy(title = updated.title)) { "Only the draft title may change" }

        connection.prepareStatement(UPDATE_TITLE).use { statement ->
            statement.setString(1, updated.title)
            statement.setObject(2, companyId)
            statement.setObject(3, courseId)
            if (statement.executeUpdate() == 1) updated else null
        }
    }

    private companion object {
        const val LOCK_AUTHORIZED_DRAFT = """
            SELECT title, nexora.is_assigned_active_course_trainer(company_id, id) AS assigned
              FROM nexora.courses
             WHERE company_id = ? AND id = ? AND status = 'draft'
               AND (nexora.is_assigned_active_course_trainer(company_id, id)
                    OR nexora.is_active_company_admin(company_id))
             FOR UPDATE
        """
        const val UPDATE_TITLE = """
            UPDATE nexora.courses SET title = ?
             WHERE company_id = ? AND id = ? AND status = 'draft'
        """
    }
}
