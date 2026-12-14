package com.nexora.backend.adapter.persistence.postgres

import com.nexora.backend.application.courses.DraftCourseRepository
import com.nexora.backend.application.persistence.TransactionManager
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.courses.Course
import com.nexora.backend.domain.multitenant.CompanyRole
import com.nexora.backend.domain.multitenant.CompanyStatus
import com.nexora.backend.domain.multitenant.MembershipStatus

class PostgresDraftCourseRepository(
    private val transactionManager: TransactionManager,
) : DraftCourseRepository {

    override suspend fun saveIfAuthorized(
        draft: Course,
        principal: AuthenticatedPrincipal,
        authorize: (CompanyStatus, CompanyRole, MembershipStatus) -> Boolean,
    ): Boolean = transactionManager.inAuthenticatedTransaction(principal) { session ->
        val connection = session.connection
        val role = connection.prepareStatement(SELECT_MEMBERSHIP).use { statement ->
            statement.setObject(1, draft.companyId)
            statement.setObject(2, principal.userId)
            statement.executeQuery().use { result ->
                if (!result.next()) return@use null
                val role = CompanyRole.fromDb(result.getString("role"))
                role.takeIf {
                    authorize(
                        CompanyStatus.fromDb(result.getString("company_status")),
                        it,
                        MembershipStatus.fromDb(result.getString("membership_status")),
                    )
                }
            }
        } ?: return@inAuthenticatedTransaction false

        connection.prepareStatement(INSERT_DRAFT).use { statement ->
            statement.setObject(1, draft.id)
            statement.setObject(2, draft.companyId)
            statement.setString(3, draft.title)
            check(statement.executeUpdate() == 1) { "Expected to insert one draft course" }
        }
        // Only a trainer creator becomes the course's first trainer; an organizer is not a tutor.
        if (role == CompanyRole.TRAINER) connection.prepareStatement(INSERT_TRAINER).use { statement ->
            statement.setObject(1, draft.id)
            statement.setObject(2, draft.companyId)
            statement.setObject(3, principal.userId)
            check(statement.executeUpdate() == 1) { "Expected to insert one trainer assignment" }
        }
        true
    }

    private companion object {
        const val SELECT_MEMBERSHIP = """
            SELECT c.status AS company_status, m.role, m.status AS membership_status
              FROM nexora.companies AS c
              JOIN nexora.company_memberships AS m ON m.company_id = c.id
             WHERE c.id = ? AND m.user_id = ?
        """
        const val INSERT_DRAFT = """
            INSERT INTO nexora.courses (id, company_id, title) VALUES (?, ?, ?)
        """
        const val INSERT_TRAINER = """
            INSERT INTO nexora.course_trainers (course_id, company_id, user_id) VALUES (?, ?, ?)
        """
    }
}
