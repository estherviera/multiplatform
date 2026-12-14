package com.nexora.backend.application.multitenant

import com.nexora.backend.application.persistence.TransactionManager
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.multitenant.CompanyBranding
import com.nexora.backend.domain.multitenant.CompanyRole
import com.nexora.backend.domain.multitenant.PageRequest
import com.nexora.backend.domain.multitenant.PagedResult
import com.nexora.backend.domain.multitenant.PublicCompanyBranding
import com.nexora.backend.domain.multitenant.PublicCompanyDirectoryEntry
import java.util.Locale
import java.util.UUID

/**
 * Manages structured, non-executable company visual branding with strict tenant scoping
 * and public catalog projection for active companies with published public courses.
 */
class CompanyBrandingService(
    private val transactionManager: TransactionManager,
    private val companyQueryRepository: CompanyQueryRepository,
    private val brandingRepository: CompanyBrandingRepository,
) {
    suspend fun getCompanyBranding(
        principal: AuthenticatedPrincipal,
        companyId: UUID,
    ): CompanyBranding = transactionManager.inAuthenticatedTransaction(principal, readOnly = true) { session ->
        requireActiveMembership(session, companyId, principal.userId)
        brandingRepository.findByCompanyId(session, companyId)
            ?: CompanyBranding(companyId = companyId)
    }

    suspend fun upsertCompanyBranding(
        principal: AuthenticatedPrincipal,
        companyId: UUID,
        rawDisplayName: String?,
        rawTagline: String?,
        rawPrimaryColor: String?,
        rawSecondaryColor: String?,
        rawAccentColor: String?,
        rawLogoPath: String?,
        rawBannerPath: String?,
        correlationId: String? = null,
        rawCategory: String? = null,
        rawIcon: String? = null,
    ): CompanyBranding {
        val violations = mutableListOf<ValidationViolation>()

        val displayName = validatePlainText(rawDisplayName, "displayName", MAX_DISPLAY_NAME_LENGTH, violations)
        val tagline = validatePlainText(rawTagline, "tagline", MAX_TAGLINE_LENGTH, violations)
        val primaryColor = validateHexColor(rawPrimaryColor, "primaryColor", violations)
        val secondaryColor = validateHexColor(rawSecondaryColor, "secondaryColor", violations)
        val accentColor = validateHexColor(rawAccentColor, "accentColor", violations)
        val logoPath = validateAssetPath(rawLogoPath, "logoPath", violations)
        val bannerPath = validateAssetPath(rawBannerPath, "bannerPath", violations)
        val category = validatePlainText(rawCategory, "category", MAX_CATEGORY_LENGTH, violations)
        val icon = validateEmojiIcon(rawIcon, violations)

        if (violations.isNotEmpty()) {
            throw DomainValidationException(violations)
        }

        val candidate = CompanyBranding(
            companyId = companyId,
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

        return transactionManager.inAuthenticatedTransaction(principal, readOnly = false) { session ->
            val role = requireActiveMembership(session, companyId, principal.userId)
            if (role != CompanyRole.COMPANY_ADMIN) {
                throw ForbiddenOperationException(
                    code = "company_admin_required",
                    message = "Company administrator privileges are required",
                )
            }
            brandingRepository.setTransactionCorrelationId(session, correlationId)
            brandingRepository.upsert(session, candidate)
        }
    }

    suspend fun getPublicCompanyBranding(companyId: UUID): PublicCompanyBranding =
        transactionManager.inInfrastructureTransaction(readOnly = true) { session ->
            brandingRepository.findPublicBrandingByCompanyId(session, companyId)
                ?: throw ResourceNotFoundException(
                    code = "company_not_found",
                    message = "Company not found",
                )
        }

    suspend fun listPublicDirectory(page: PageRequest): PagedResult<PublicCompanyDirectoryEntry> =
        transactionManager.inInfrastructureTransaction(readOnly = true) { session ->
            brandingRepository.listPublicDirectory(session, page)
        }

    private fun requireActiveMembership(
        session: com.nexora.backend.application.persistence.TransactionalSession,
        companyId: UUID,
        userId: UUID,
    ): CompanyRole {
        companyQueryRepository.findActiveCompanyById(session, companyId)
            ?: throw ResourceNotFoundException(code = "company_not_found", message = "Company not found")
        val membership = companyQueryRepository.findActiveMembership(session, companyId, userId)
            ?: throw ResourceNotFoundException(code = "company_not_found", message = "Company not found")
        return membership.role
    }

    private fun validatePlainText(
        raw: String?,
        field: String,
        maxLength: Int,
        violations: MutableList<ValidationViolation>,
    ): String? {
        if (raw == null) return null
        val trimmed = raw.trim()
        return when {
            trimmed.isEmpty() -> {
                violations.add(ValidationViolation(field, "must not be blank when provided; use null to clear"))
                null
            }
            trimmed.length > maxLength -> {
                violations.add(ValidationViolation(field, "must be at most $maxLength characters"))
                null
            }
            trimmed.any { it == '<' || it == '>' || Character.isISOControl(it) } -> {
                violations.add(ValidationViolation(field, "must be plain text without '<', '>', or control characters"))
                null
            }
            else -> trimmed
        }
    }

    private fun validateHexColor(
        raw: String?,
        field: String,
        violations: MutableList<ValidationViolation>,
    ): String? {
        if (raw == null) return null
        val normalized = raw.trim().uppercase(Locale.ROOT)
        return if (!HEX_COLOR_REGEX.matches(normalized)) {
            violations.add(ValidationViolation(field, "must be a 6-digit hex color formatted as #RRGGBB"))
            null
        } else {
            normalized
        }
    }

    private fun validateAssetPath(
        raw: String?,
        field: String,
        violations: MutableList<ValidationViolation>,
    ): String? {
        if (raw == null) return null
        val trimmed = raw.trim()
        return when {
            trimmed.isEmpty() -> {
                violations.add(ValidationViolation(field, "must not be blank when provided; use null to clear"))
                null
            }
            trimmed.length > MAX_ASSET_PATH_LENGTH -> {
                violations.add(ValidationViolation(field, "must be at most $MAX_ASSET_PATH_LENGTH characters"))
                null
            }
            ".." in trimmed || !ASSET_PATH_REGEX.matches(trimmed) -> {
                violations.add(ValidationViolation(field, "must be a safe relative asset path without traversal or schemes"))
                null
            }
            else -> trimmed
        }
    }

    /**
     * A single short emoji: every code point is a pictographic symbol or one of the joiners and modifiers
     * that build emoji sequences (ZWJ, variation selectors, skin tones, keycaps, tags). No letters or markup.
     */
    private fun validateEmojiIcon(raw: String?, violations: MutableList<ValidationViolation>): String? {
        if (raw == null) return null
        val icon = raw.trim()
        val codePoints = icon.codePoints().toArray()
        val valid = codePoints.size in 1..MAX_ICON_CODE_POINTS &&
            (codePoints.any { Character.getType(it) == Character.OTHER_SYMBOL.toInt() } ||
                (codePoints[0] in KEYCAP_BASES && 0x20E3 in codePoints)) &&
            codePoints.all { cp ->
                Character.getType(cp) == Character.OTHER_SYMBOL.toInt() ||
                    cp == 0x200D || cp == 0xFE0F || cp == 0xFE0E || cp == 0x20E3 ||
                    cp in 0x1F3FB..0x1F3FF || cp in 0xE0020..0xE007F ||
                    (cp in KEYCAP_BASES && 0x20E3 in codePoints)
            }
        if (!valid) {
            violations.add(ValidationViolation("icon", "must be a single emoji"))
            return null
        }
        return icon
    }

    companion object {
        const val MAX_CATEGORY_LENGTH = 60
        const val MAX_ICON_CODE_POINTS = 16
        private val KEYCAP_BASES = ("0123456789#*").map { it.code }.toSet()
        const val MAX_DISPLAY_NAME_LENGTH = 120
        const val MAX_TAGLINE_LENGTH = 160
        const val MAX_ASSET_PATH_LENGTH = 512
        private val HEX_COLOR_REGEX = Regex("^#[0-9A-F]{6}$")
        private val ASSET_PATH_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9._/-]{0,511}$")
    }
}
