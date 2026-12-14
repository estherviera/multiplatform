package com.nexora.backend.adapter.http.ktor

import com.nexora.backend.application.auth.AccountAdminScope
import com.nexora.backend.application.auth.AccountAdministration
import com.nexora.backend.application.auth.AccountAdministrationRepository
import com.nexora.backend.application.auth.AccountDirectoryUnavailable
import com.nexora.backend.application.auth.AccountFilter
import com.nexora.backend.application.auth.GlobalAdminAuthorizer
import com.nexora.backend.application.platform.PlatformRateLimiter
import com.nexora.backend.domain.auth.GlobalAdminAuthorizationResult
import com.nexora.backend.domain.multitenant.PageRequest
import com.nexora.backend.domain.multitenant.PagedResult
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.plugins.callid.callId
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import java.time.Duration
import java.util.UUID

data class AccountAdminAccess(val companyAvailable: Boolean, val platformAvailable: Boolean)

fun Route.registerAccountAdministrationRoutes(
    repository: AccountAdministrationRepository?,
    accounts: AccountAdministration?,
    authorizer: GlobalAdminAuthorizer,
    globalId: UUID?,
    ipResolver: ClientIpResolver,
) {
    val globalRate = PlatformRateLimiter(maxRequestsPerCaller = 60, maxGlobalRequests = 240, window = Duration.ofMinutes(1))
    val candidateRate = PlatformRateLimiter(maxRequestsPerCaller = 30, maxGlobalRequests = 300, window = Duration.ofMinutes(1))
    val platformScope: suspend (ApplicationCall) -> AccountAdminScope? = scope@{ call ->
        call.privateResponse()
        if (!call.allow(globalRate, call.accountCaller(ipResolver))) return@scope null
        val headers = call.request.headers.getAll(HttpHeaders.Authorization).orEmpty()
        when (val result = authorizer.authorize(extractPlatformBearerToken(headers.singleOrNull()), call.callId, "platform.users")) {
            is GlobalAdminAuthorizationResult.Authorized -> AccountAdminScope.Platform(result.principal)
            is GlobalAdminAuthorizationResult.Denied -> {
                respondGlobalAdminDenial(call, result.reason, "present".takeIf { headers.isNotEmpty() })
                null
            }
            is GlobalAdminAuthorizationResult.Unavailable -> throw ServiceUnavailableApiException("auth_verifier_unavailable", "Authentication verification temporarily unavailable")
        }
    }

    authenticate(NEXORA_JWT_AUTH) {
        get("/api/v1/me/user-administration") {
            val principal = call.requireVerifiedPrincipal()
            call.privateResponse()
            call.respond(AccountAdminAccess(repository?.canAdminister(principal) == true, accounts != null && principal.userId == globalId))
        }
        post("/api/v1/me/profile/initialize") {
            call.privateResponse()
            (repository ?: throw persistenceUnavailable()).initializeProfile(call.requireVerifiedPrincipal())
            call.respond(HttpStatusCode.NoContent)
        }
        get("/api/v1/companies/{companyId}/user-administration/candidates") {
            call.privateResponse()
            val principal = call.requireVerifiedPrincipal()
            if (!call.allow(candidateRate, principal.userId.toString())) return@get
            val company = call.parseCanonicalUuidParam("companyId")
            val email = call.request.queryParameters["email"].validatedEmail()
            call.directory {
                val service = accounts.required()
                service.requireCompany(AccountAdminScope.Company(principal), company)
                val candidate = service.repository.candidate(principal, company, email, call.callId)
                // Exact match only: zero or one item, never a directory listing. The email echoed back is the
                // normalized address the administrator typed, which is the one the account uses.
                call.respond(mapOf("items" to listOfNotNull(candidate?.let {
                    mapOf(
                        "id" to it.userId,
                        "email" to email.trim().lowercase(java.util.Locale.ROOT),
                        "displayName" to it.displayName,
                        "member" to it.alreadyMember,
                    )
                })))
            }
        }
        route("/api/v1/companies/{companyId}/user-administration") {
            companyAccountRoutes(accounts) { AccountAdminScope.Company(it.requireVerifiedPrincipal()) }
        }
    }
    route("/api/v1/platform/companies/{companyId}/user-administration") {
        companyAccountRoutes(accounts, platformScope)
    }
    route("/api/v1/platform/users") {
        get {
            call.privateResponse()
            platformScope(call) ?: return@get
            val page = call.parsePageRequest()
            val search = call.request.queryParameters["q"]?.trim()?.takeIf(String::isNotEmpty)
            if (search != null && search.length > 100) throw BadRequestApiException("invalid_search", "Search is limited to 100 characters")
            val company = call.request.queryParameters["companyId"]?.let { it.canonicalUuid("invalid_company_id") }
            val role = call.request.queryParameters["role"]?.validatedRole()
            val status = call.request.queryParameters["status"]?.also {
                if (it !in setOf("active", "disabled", "unconfirmed")) throw BadRequestApiException("invalid_status", "Invalid account status")
            }
            call.directory { call.respondPage(accounts.required().repository.accounts(null, AccountFilter(search, company, role, status), page)) }
        }
        get("/companies") {
            call.privateResponse()
            platformScope(call) ?: return@get
            call.directory { call.respondPage(accounts.required().repository.companies(call.parsePageRequest())) }
        }
        get("/{userId}") {
            call.privateResponse()
            platformScope(call) ?: return@get
            call.directory {
                val target = call.parseCanonicalUuidParam("userId", "invalid_user_id", "Invalid user identifier")
                val row = accounts.required().repository.accounts(target, AccountFilter(null, null, null, null), PageRequest(1)).items.singleOrNull()
                    ?: throw NotFoundApiException("user_not_found", "Account not found")
                call.respond(row)
            }
        }
        post("/{userId}/{action}") {
            call.privateResponse()
            val scope = platformScope(call) as? AccountAdminScope.Platform ?: return@post
            val disabled = when (call.parameters["action"]) {
                "suspend" -> true
                "reactivate" -> false
                else -> throw NotFoundApiException("action_not_found", "Account action not found")
            }
            val target = call.parseCanonicalUuidParam("userId", "invalid_user_id", "Invalid user identifier")
            call.directory {
                val result = accounts.required().repository.setDisabled(scope.principal.userId, target, disabled, call.callId)
                when (result) {
                    "ok" -> call.respond(HttpStatusCode.NoContent)
                    "user_not_found" -> throw NotFoundApiException(result, "Account not found")
                    else -> throw ConflictApiException(result, "Account status cannot be changed")
                }
            }
        }
    }
}

private fun Route.companyAccountRoutes(
    accounts: AccountAdministration?,
    getScope: suspend (ApplicationCall) -> AccountAdminScope?,
) {
    get("/{collection}") {
        call.privateResponse()
        val scope = getScope(call) ?: return@get
        val invitations = when (call.parameters["collection"]) {
            "members" -> false
            "invitations" -> true
            else -> throw NotFoundApiException("collection_not_found", "Collection not found")
        }
        val company = call.parseCanonicalUuidParam("companyId")
        call.directory {
            val service = accounts.required()
            service.requireCompany(scope, company)
            call.respondPage(service.repository.companyRows(scope, company, invitations, call.parsePageRequest()))
        }
    }
    post("/invitations/{invitationId}/revoke") {
        call.privateResponse()
        val scope = getScope(call) ?: return@post
        val company = call.parseCanonicalUuidParam("companyId")
        val invitation = call.parseCanonicalUuidParam("invitationId", "invalid_invitation_id", "Invalid invitation identifier")
        call.directory {
            call.respond(accounts.required().revokeInvitation(scope, company, invitation, call.callId))
        }
    }
}

private val EMAIL = Regex("""[^\s@]+@[^\s@]+\.[^\s@]+""")
private fun String?.validatedEmail(): String = this?.trim()?.lowercase().orEmpty().also {
    if (it.length > 254 || !EMAIL.matches(it)) throw BadRequestApiException("invalid_email", "Invalid email address")
}
private fun String?.validatedRole(): String = takeIf { it in setOf("company_admin", "trainer", "member") }
    ?: throw BadRequestApiException("invalid_role", "Invalid company role")
private fun String.canonicalUuid(code: String): UUID = runCatching { UUID.fromString(this) }.getOrNull()
    ?.takeIf { it.toString().equals(this, ignoreCase = true) } ?: throw BadRequestApiException(code, "Invalid identifier")
private fun ApplicationCall.privateResponse() = response.header(HttpHeaders.CacheControl, "no-store")
private fun ApplicationCall.accountCaller(resolver: ClientIpResolver) = resolver.resolve(
    request.local.remoteAddress, request.headers.getAll(HttpHeaders.XForwardedFor).orEmpty(), request.headers.getAll(HttpHeaders.Forwarded).orEmpty(),
)
private suspend fun ApplicationCall.allow(limiter: PlatformRateLimiter, caller: String): Boolean {
    val result = limiter.tryAcquire(caller)
    if (result.allowed) return true
    response.header(HttpHeaders.RetryAfter, result.retryAfterSeconds.toString())
    respond(HttpStatusCode.TooManyRequests, ApiErrorResponse(ErrorDetail("rate_limit_exceeded", "Try again later", callId)))
    return false
}
private suspend fun <T> ApplicationCall.respondPage(page: PagedResult<T>) = respond(PagedResponse(page.items, page.limit, page.offset, page.hasMore))
private fun AccountAdministration?.required() = this ?: throw persistenceUnavailable()
private suspend fun ApplicationCall.directory(action: suspend () -> Unit) {
    try {
        action()
    } catch (_: AccountDirectoryUnavailable) {
        throw ServiceUnavailableApiException("account_directory_unavailable", "Account directory unavailable")
    }
}
