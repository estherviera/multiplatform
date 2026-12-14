package com.nexora.backend.application.auth

import com.nexora.backend.application.multitenant.DomainConflictException
import com.nexora.backend.application.multitenant.ResourceNotFoundException
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.auth.GlobalAdminPrincipal
import com.nexora.backend.domain.multitenant.PageRequest
import com.nexora.backend.domain.multitenant.PagedResult
import java.time.Instant
import java.util.UUID

sealed interface AccountAdminScope {
    data class Company(val principal: AuthenticatedPrincipal) : AccountAdminScope
    data class Platform(val principal: GlobalAdminPrincipal) : AccountAdminScope
}

data class AccountFilter(val search: String?, val companyId: UUID?, val role: String?, val status: String?)
data class AccountCompany(val id: UUID, val name: String)
data class AccountMembership(val companyId: UUID, val companyName: String, val role: String, val status: String)
data class AccountRow(val id: UUID, val email: String, val displayName: String?, val status: String, val memberships: List<AccountMembership>)
data class CompanyAccountRow(
    val id: UUID, val userId: UUID, val email: String?, val displayName: String?, val role: String, val status: String, val disabled: Boolean,
)
data class Invitee(val id: UUID, val confirmed: Boolean)
data class InviteCommand(val companyId: UUID, val target: UUID?, val role: String?, val invitation: UUID?, val action: String, val requestId: String?)
data class InviteChange(
    val id: UUID?, val target: UUID, val email: String, val role: String, val status: String,
    val expiresAt: Instant?, val confirmed: Boolean, val notify: Boolean,
)
data class InvitationDelivery(val id: UUID, val status: String, val delivery: String)

interface AccountAdministrationRepository {
    suspend fun allowed(userId: UUID, sessionId: UUID?): Boolean
    suspend fun initializeProfile(principal: AuthenticatedPrincipal)
    suspend fun canAdminister(principal: AuthenticatedPrincipal): Boolean
    suspend fun companyAvailable(scope: AccountAdminScope, company: UUID): Boolean
    suspend fun lookup(scope: AccountAdminScope, company: UUID, email: String): Invitee?
    suspend fun invitation(scope: AccountAdminScope, command: InviteCommand): InviteChange?
    suspend fun mailAudit(scope: AccountAdminScope, company: UUID?, target: UUID, action: String, ok: Boolean)
    suspend fun companyRows(scope: AccountAdminScope, company: UUID, invitations: Boolean, page: PageRequest): PagedResult<CompanyAccountRow>
    suspend fun accounts(target: UUID?, filter: AccountFilter, page: PageRequest): PagedResult<AccountRow>
    suspend fun companies(page: PageRequest): PagedResult<AccountCompany>
    suspend fun setDisabled(actor: UUID, target: UUID, disabled: Boolean, requestId: String?): String
}

interface AccountEmail {
    suspend fun invite(email: String): Boolean
    suspend fun notifyExisting(email: String): Boolean
    suspend fun recover(email: String): Boolean
}

class AccountAdministration(val repository: AccountAdministrationRepository, private val emailer: AccountEmail?) {
    val emailAvailable get() = emailer != null

    suspend fun requestPublicRecovery(email: String) {
        requireNotNull(emailer).recover(email)
    }

    suspend fun createInvitation(scope: AccountAdminScope, company: UUID, email: String, role: String, requestId: String?): InvitationDelivery {
        requireCompany(scope, company)
        val provider = requireNotNull(emailer)
        val existing = repository.lookup(scope, company, email)
        // Supabase enforces unique email identities. Re-resolve even when it reports an error:
        // another request or a failure delivering email can have already created the identity.
        val firstDelivery = if (existing == null) provider.invite(email) else null
        val target = existing ?: repository.lookup(scope, company, email) ?: throw AccountEmailUnavailable()
        val change = repository.invitation(scope, InviteCommand(company, target.id, role, null, "create", requestId)).requireInvitation()
        val delivery = when {
            firstDelivery != null -> auditDelivery(scope, company, target.id, firstDelivery)
            change.notify -> deliver(scope, company, change, provider)
            else -> "unchanged"
        }
        return InvitationDelivery(requireNotNull(change.id), change.status, delivery)
    }

    suspend fun changeInvitation(scope: AccountAdminScope, company: UUID, invitation: UUID, resend: Boolean, requestId: String?): InvitationDelivery {
        requireCompany(scope, company)
        val change = repository.invitation(scope, InviteCommand(company, null, null, invitation, if (resend) "resend" else "revoke", requestId))
            .requireInvitation()
        if (resend && change.status != "pending") throw DomainConflictException("invitation_not_pending", "Invitation is no longer pending")
        if (!resend && change.status != "revoked") throw DomainConflictException("invitation_not_pending", "Invitation is no longer pending")
        val delivery = if (resend && change.notify) deliver(scope, company, change, requireNotNull(emailer)) else "unchanged"
        return InvitationDelivery(requireNotNull(change.id), change.status, delivery)
    }

    suspend fun recover(scope: AccountAdminScope.Platform, target: UUID): Boolean {
        val account = repository.accounts(target, AccountFilter(null, null, null, null), PageRequest(1)).items.singleOrNull()
            ?: throw ResourceNotFoundException("user_not_found", "Account not found")
        if (account.status != "active") throw DomainConflictException("account_unavailable", "Account must be active and confirmed")
        val ok = requireNotNull(emailer).recover(account.email)
        repository.mailAudit(scope, null, target, "account.recovery_email", ok)
        return ok
    }

    suspend fun requireCompany(scope: AccountAdminScope, company: UUID) {
        if (!repository.companyAvailable(scope, company)) throw ResourceNotFoundException("company_not_found", "Company not found")
    }

    private suspend fun deliver(scope: AccountAdminScope, company: UUID, change: InviteChange, provider: AccountEmail): String {
        val ok = if (change.confirmed) provider.notifyExisting(change.email) else provider.invite(change.email)
        return auditDelivery(scope, company, change.target, ok)
    }

    private suspend fun auditDelivery(scope: AccountAdminScope, company: UUID, target: UUID, ok: Boolean): String {
        repository.mailAudit(scope, company, target, "account.invitation_email", ok)
        return if (ok) "sent" else "failed"
    }
}

class AccountEmailUnavailable : RuntimeException()
class AccountDirectoryUnavailable : RuntimeException()

private fun InviteChange?.requireInvitation(): InviteChange {
    if (this == null) throw ResourceNotFoundException("invitation_not_found", "Invitation not found")
    if (id == null) throw DomainConflictException(status, "Invitation conflicts with existing company access")
    return this
}
