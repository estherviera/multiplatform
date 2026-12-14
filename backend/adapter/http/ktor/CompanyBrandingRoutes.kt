package com.nexora.backend.adapter.http.ktor

import com.nexora.backend.application.multitenant.CompanyBrandingService
import com.nexora.backend.domain.multitenant.CompanyBranding
import com.nexora.backend.domain.multitenant.PublicCompanyBranding
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.plugins.callid.callId
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import java.time.Instant
import java.util.UUID

data class UpsertCompanyBrandingRequest(
    val displayName: String? = null,
    val tagline: String? = null,
    val primaryColor: String? = null,
    val secondaryColor: String? = null,
    val accentColor: String? = null,
    val logoPath: String? = null,
    val bannerPath: String? = null,
    val category: String? = null,
    val icon: String? = null,
)

data class CompanyBrandingResponse(
    val companyId: UUID,
    val displayName: String? = null,
    val tagline: String? = null,
    val primaryColor: String? = null,
    val secondaryColor: String? = null,
    val accentColor: String? = null,
    val logoPath: String? = null,
    val bannerPath: String? = null,
    val updatedAt: Instant? = null,
    val category: String? = null,
    val icon: String? = null,
)

data class PublicCompanyBrandingResponse(
    val companyId: UUID,
    val companyName: String,
    val displayName: String? = null,
    val tagline: String? = null,
    val primaryColor: String? = null,
    val secondaryColor: String? = null,
    val accentColor: String? = null,
    val logoPath: String? = null,
    val bannerPath: String? = null,
    val category: String? = null,
    val icon: String? = null,
)

data class PublicCompanyDirectoryResponse(
    val companyId: UUID,
    val companyName: String,
    val branding: PublicCompanyBrandingResponse,
    val activeMemberCount: Int,
    val publishedCourseCount: Int,
)

internal fun Route.registerCompanyBrandingRoutes(
    brandingService: CompanyBrandingService?,
) {
    get("/api/v1/catalog/companies") {
        val service = brandingService ?: throw persistenceUnavailable()
        val page = service.listPublicDirectory(call.parsePageRequest())
        call.response.header(HttpHeaders.CacheControl, "no-store")
        call.respond(
            HttpStatusCode.OK,
            PagedResponse(
                items = page.items.map {
                    PublicCompanyDirectoryResponse(
                        companyId = it.branding.companyId,
                        companyName = it.branding.companyName,
                        branding = it.branding.toPublicResponse(),
                        activeMemberCount = it.activeMemberCount,
                        publishedCourseCount = it.publishedCourseCount,
                    )
                },
                limit = page.limit,
                offset = page.offset,
                hasMore = page.hasMore,
            ),
        )
    }

    get("/api/v1/catalog/companies/{companyId}/branding") {
        val companyId = call.parseCanonicalUuidParam("companyId")
        val service = brandingService ?: throw persistenceUnavailable()
        val branding = service.getPublicCompanyBranding(companyId)
        call.response.header(HttpHeaders.CacheControl, "no-store")
        call.respond(HttpStatusCode.OK, branding.toPublicResponse())
    }

    authenticate(NEXORA_JWT_AUTH) {
        get("/api/v1/companies/{companyId}/branding") {
            val principal = call.requireVerifiedPrincipal()
            val companyId = call.parseCanonicalUuidParam("companyId")
            val service = brandingService ?: throw persistenceUnavailable()
            val branding = service.getCompanyBranding(principal, companyId)
            call.response.header(HttpHeaders.CacheControl, "no-store")
            call.respond(HttpStatusCode.OK, branding.toResponse())
        }

        put("/api/v1/companies/{companyId}/branding") {
            val principal = call.requireVerifiedPrincipal()
            val companyId = call.parseCanonicalUuidParam("companyId")
            val request = call.receiveBoundedJson(UpsertCompanyBrandingRequest::class.java)
            val service = brandingService ?: throw persistenceUnavailable()
            val updated = service.upsertCompanyBranding(
                principal = principal,
                companyId = companyId,
                rawDisplayName = request.displayName,
                rawTagline = request.tagline,
                rawPrimaryColor = request.primaryColor,
                rawSecondaryColor = request.secondaryColor,
                rawAccentColor = request.accentColor,
                rawLogoPath = request.logoPath,
                rawBannerPath = request.bannerPath,
                correlationId = call.callId,
                rawCategory = request.category,
                rawIcon = request.icon,
            )
            call.response.header(HttpHeaders.CacheControl, "no-store")
            call.respond(HttpStatusCode.OK, updated.toResponse())
        }
    }
}

internal fun CompanyBranding.toResponse() = CompanyBrandingResponse(
    companyId = companyId,
    displayName = displayName,
    tagline = tagline,
    primaryColor = primaryColor,
    secondaryColor = secondaryColor,
    accentColor = accentColor,
    logoPath = logoPath,
    bannerPath = bannerPath,
    updatedAt = updatedAt,
    category = category,
    icon = icon,
)

internal fun PublicCompanyBranding.toPublicResponse() = PublicCompanyBrandingResponse(
    companyId = companyId,
    companyName = companyName,
    displayName = displayName,
    tagline = tagline,
    primaryColor = primaryColor,
    secondaryColor = secondaryColor,
    accentColor = accentColor,
    logoPath = logoPath,
    bannerPath = bannerPath,
    category = category,
    icon = icon,
)
