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
/** Existing account found by exact email for an in-app invitation; [alreadyMember] covers active and suspended. */
data class InvitationCandidate(
    val userId: UUID,
    val displayName: String,
    val confirmed: Boolean,
    val membershipRole: String?,
    val membershipStatus: String?,
    val pendingInvitationId: UUID?,
) {
    val alreadyMember: Boolean get() = membershipStatus == "active" || membershipStatus == "suspended"
}
data class InvitationDelivery(val id: UUID, val status: String, val delivery: String)

interface AccountAdministrationRepository {
    suspend fun allowed(userId: UUID, sessionId: UUID?): Boolean
    suspend fun initializeProfile(principal: AuthenticatedPrincipal)
    suspend fun canAdminister(principal: AuthenticatedPrincipal): Boolean
    suspend fun companyAvailable(scope: AccountAdminScope, company: UUID): Boolean
    suspend fun lookup(scope: AccountAdminScope, company: UUID, email: String): Invitee?
    /** Audited exact-email lookup for a company administrator; ensures the account has a profile to invite by UUID. */
    suspend fun candidate(principal: AuthenticatedPrincipal, company: UUID, email: String, requestId: String?): InvitationCandidate?
    suspend fun invitation(scope: AccountAdminScope, command: InviteCommand): InviteChange?
    suspend fun mailAudit(scope: AccountAdminScope, company: UUID?, target: UUID, action: String, ok: Boolean)
    suspend fun companyRows(scope: AccountAdminScope, company: UUID, invitations: Boolean, page: PageRequest): PagedResult<CompanyAccountRow>
    suspend fun accounts(target: UUID?, filter: AccountFilter, page: PageRequest): PagedResult<AccountRow>
    suspend fun companies(page: PageRequest): PagedResult<AccountCompany>
    suspend fun setDisabled(actor: UUID, target: UUID, disabled: Boolean, requestId: String?): String
}

/**
 * Administración de cuentas sin correo: Nexora no envía confirmaciones, recuperaciones ni
 * invitaciones por correo. Las invitaciones a empresas se crean por UUID dentro de la app
 * (POST /companies/{id}/invitations) y se aceptan desde «Mi cuenta → Invitaciones».
 */
class AccountAdministration(val repository: AccountAdministrationRepository) {
    suspend fun revokeInvitation(scope: AccountAdminScope, company: UUID, invitation: UUID, requestId: String?): InvitationDelivery {
        requireCompany(scope, company)
        val change = repository.invitation(scope, InviteCommand(company, null, null, invitation, "revoke", requestId)).requireInvitation()
        if (change.status != "revoked") throw DomainConflictException("invitation_not_pending", "Invitation is no longer pending")
        return InvitationDelivery(requireNotNull(change.id), change.status, "unchanged")
    }

    suspend fun requireCompany(scope: AccountAdminScope, company: UUID) {
        if (!repository.companyAvailable(scope, company)) throw ResourceNotFoundException("company_not_found", "Company not found")
    }
}

class AccountDirectoryUnavailable : RuntimeException()

private fun InviteChange?.requireInvitation(): InviteChange {
    if (this == null) throw ResourceNotFoundException("invitation_not_found", "Invitation not found")
    if (id == null) throw DomainConflictException(status, "Invitation conflicts with existing company access")
    return this
}
