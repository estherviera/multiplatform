package com.nexora.backend.adapter.persistence.postgres

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.nexora.backend.application.auth.AccountAdminScope
import com.nexora.backend.application.auth.AccountAdministrationRepository
import com.nexora.backend.application.auth.AccountCompany
import com.nexora.backend.application.auth.AccountDirectoryUnavailable
import com.nexora.backend.application.auth.AccountFilter
import com.nexora.backend.application.auth.AccountMembership
import com.nexora.backend.application.auth.AccountRow
import com.nexora.backend.application.auth.CompanyAccountRow
import com.nexora.backend.application.auth.InvitationCandidate
import com.nexora.backend.application.auth.InviteChange
import com.nexora.backend.application.auth.InviteCommand
import com.nexora.backend.application.auth.Invitee
import com.nexora.backend.application.persistence.TransactionManager
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.multitenant.PageRequest
import com.nexora.backend.domain.multitenant.PagedResult
import java.sql.Connection
import java.sql.ResultSet
import java.sql.SQLException
import java.time.OffsetDateTime
import java.util.UUID
import kotlinx.coroutines.withContext

class PostgresAccountAdministration(
    private val runtime: TransactionManager,
    private val platform: PostgresPlatformPool?,
) : AccountAdministrationRepository {
    private val mapper = jacksonObjectMapper()

    override suspend fun allowed(userId: UUID, sessionId: UUID?): Boolean =
        runtime.inInfrastructureTransaction(readOnly = true) { session ->
            session.connection.rows("SELECT nexora.account_access_allowed(?, ?)", userId, sessionId) { getBoolean(1) }.single()
        }

    override suspend fun initializeProfile(principal: AuthenticatedPrincipal) {
        runtime.inAuthenticatedTransaction(principal, readOnly = false) { session ->
            session.connection.prepareStatement(
                "INSERT INTO nexora.profiles(id, display_name) VALUES (?, 'Usuario de Nexora') ON CONFLICT (id) DO NOTHING",
            ).use { statement ->
                statement.setObject(1, principal.userId)
                statement.executeUpdate()
            }
        }
    }

    override suspend fun canAdminister(principal: AuthenticatedPrincipal): Boolean =
        runtime.inAuthenticatedTransaction(principal, readOnly = true) { session ->
            session.connection.rows("SELECT nexora.can_administer_users()") { getBoolean(1) }.single()
        }

    override suspend fun companyAvailable(scope: AccountAdminScope, company: UUID): Boolean =
        scoped(scope, readOnly = true) { connection, actor ->
            if (actor == null) connection.rows("SELECT nexora.is_active_company_admin(?)", company) { getBoolean(1) }.single()
            else connection.rows("SELECT nexora_platform.account_company_available(?, ?)", actor, company) { getBoolean(1) }.single()
        }

    override suspend fun lookup(scope: AccountAdminScope, company: UUID, email: String): Invitee? =
        scoped(scope, readOnly = true) { connection, actor ->
            connection.scopeRows(actor, "company_invitee", company, email) {
                Invitee(getObject("id", UUID::class.java), getBoolean("confirmed"))
            }.singleOrNull()
        }

    override suspend fun candidate(principal: AuthenticatedPrincipal, company: UUID, email: String, requestId: String?): InvitationCandidate? =
        checked {
            runtime.inAuthenticatedTransaction(principal, readOnly = false) { session ->
                session.setCorrelationId(requestId)
                session.connection.rows("SELECT * FROM nexora.company_invitation_candidate(?, ?)", company, email) {
                    InvitationCandidate(
                        getObject("user_id", UUID::class.java), getString("display_name"), getBoolean("confirmed"),
                        getString("membership_role"), getString("membership_status"), getObject("pending_invitation_id", UUID::class.java),
                    )
                }.singleOrNull()
            }
        }

    override suspend fun invitation(scope: AccountAdminScope, command: InviteCommand): InviteChange? =
        scoped(scope, readOnly = false) { connection, actor ->
            connection.scopeRows(actor, "company_manage_email_invitation", command.companyId, command.target,
                command.role, command.invitation, command.action, command.requestId) {
                InviteChange(getObject("id", UUID::class.java), getObject("invitee_id", UUID::class.java), getString("email"),
                    getString("role"), getString("status"), getObject("expires_at", OffsetDateTime::class.java)?.toInstant(),
                    getBoolean("confirmed"), getBoolean("notify"))
            }.singleOrNull()
        }

    override suspend fun mailAudit(scope: AccountAdminScope, company: UUID?, target: UUID, action: String, ok: Boolean) {
        scoped(scope, readOnly = false) { connection, actor ->
            if (actor == null) connection.rows("SELECT nexora.company_account_mail_audit(?, ?, ?, ?)", company, target, action, ok) { Unit }
            else connection.rows("SELECT nexora_platform.account_mail_audit(?, ?, ?, ?, ?)", actor, company, target, action, ok) { Unit }
        }
    }

    override suspend fun companyRows(scope: AccountAdminScope, company: UUID, invitations: Boolean, page: PageRequest) =
        scoped(scope, readOnly = true) { connection, actor ->
            connection.scopeRows(actor, "company_user_admin_rows", company, invitations, page.limit + 1, page.offset) {
                CompanyAccountRow(getObject("id", UUID::class.java), getObject("user_id", UUID::class.java), getString("email"),
                    getString("display_name"), getString("role"), getString("status"), getBoolean("disabled"))
            }.page(page)
        }

    override suspend fun accounts(target: UUID?, filter: AccountFilter, page: PageRequest) = platformConnection { connection ->
        connection.rows("SELECT * FROM nexora_platform.account_rows(?, ?, ?, ?, ?, ?, ?)", target, filter.search, filter.companyId,
            filter.role, filter.status, page.limit + 1, page.offset) {
            AccountRow(getObject("id", UUID::class.java), getString("email"), getString("display_name"), getString("status"),
                mapper.readValue<List<AccountMembership>>(getString("memberships")))
        }.page(page)
    }

    override suspend fun companies(page: PageRequest) = platformConnection { connection ->
        connection.rows("SELECT * FROM nexora_platform.account_companies(?, ?)", page.limit + 1, page.offset) {
            AccountCompany(getObject(1, UUID::class.java), getString(2))
        }.page(page)
    }

    override suspend fun setDisabled(actor: UUID, target: UUID, disabled: Boolean, requestId: String?) = platformConnection { connection ->
        connection.rows("SELECT nexora_platform.set_account_disabled(?, ?, ?, ?)", actor, target, disabled, requestId) { getString(1) }.single()
    }

    private suspend fun <T> scoped(scope: AccountAdminScope, readOnly: Boolean, action: (Connection, UUID?) -> T): T = when (scope) {
        is AccountAdminScope.Company -> checked {
            runtime.inAuthenticatedTransaction(scope.principal, readOnly) { action(it.connection, null) }
        }
        is AccountAdminScope.Platform -> platformConnection { action(it, scope.principal.userId) }
    }

    private suspend fun <T> platformConnection(action: (Connection) -> T): T {
        val pool = platform ?: throw AccountDirectoryUnavailable()
        return checked { withContext(pool.ioDispatcher) {
            pool.dataSource.connection.use { connection ->
                try {
                    action(connection).also { connection.commit() }
                } catch (error: Throwable) {
                    runCatching { connection.rollback() }
                    throw error
                }
            }
        } }
    }

    private suspend fun <T> checked(action: suspend () -> T): T = try {
        action()
    } catch (error: SQLException) {
        if (error.sqlState in setOf("42P01", "42883")) throw AccountDirectoryUnavailable()
        throw error
    }

    private fun <T> Connection.scopeRows(actor: UUID?, operation: String, vararg arguments: Any?, map: ResultSet.() -> T): List<T> {
        val schema = if (actor == null) "nexora" else "nexora_platform"
        val args = if (actor == null) arguments.toList() else listOf(actor) + arguments
        val placeholders = args.joinToString(", ") { "?" }
        return rows("SELECT * FROM $schema.$operation($placeholders)", *args.toTypedArray(), map = map)
    }

    private fun <T> Connection.rows(sql: String, vararg args: Any?, map: ResultSet.() -> T): List<T> =
        prepareStatement(sql).use { query ->
            args.forEachIndexed { index, value -> query.setObject(index + 1, value) }
            query.executeQuery().use { rows -> buildList { while (rows.next()) add(rows.map()) } }
        }

    private fun <T> List<T>.page(request: PageRequest) = PagedResult(take(request.limit), request.limit, request.offset, size > request.limit)
}
