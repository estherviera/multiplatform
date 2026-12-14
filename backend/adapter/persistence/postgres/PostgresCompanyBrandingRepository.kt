package com.nexora.backend.adapter.persistence.postgres

import com.nexora.backend.application.multitenant.CompanyBrandingRepository
import com.nexora.backend.application.persistence.TransactionalSession
import com.nexora.backend.domain.multitenant.CompanyBranding
import com.nexora.backend.domain.multitenant.PageRequest
import com.nexora.backend.domain.multitenant.PagedResult
import com.nexora.backend.domain.multitenant.PublicCompanyBranding
import com.nexora.backend.domain.multitenant.PublicCompanyDirectoryEntry
import java.sql.ResultSet
import java.sql.Types
import java.time.OffsetDateTime
import java.util.UUID

class PostgresCompanyBrandingRepository : CompanyBrandingRepository {
    override fun findByCompanyId(
        session: TransactionalSession,
        companyId: UUID,
    ): CompanyBranding? = session.connection.prepareStatement(FIND_BY_COMPANY_SQL).use { stmt ->
        stmt.setString(1, companyId.toString())
        stmt.executeQuery().use { rs ->
            if (rs.next()) mapBranding(rs) else null
        }
    }

    override fun upsert(
        session: TransactionalSession,
        branding: CompanyBranding,
    ): CompanyBranding = session.connection.prepareStatement(UPSERT_SQL).use { stmt ->
        stmt.setString(1, branding.companyId.toString())
        setNullableString(stmt, 2, branding.displayName)
        setNullableString(stmt, 3, branding.tagline)
        setNullableString(stmt, 4, branding.primaryColor)
        setNullableString(stmt, 5, branding.secondaryColor)
        setNullableString(stmt, 6, branding.accentColor)
        setNullableString(stmt, 7, branding.logoPath)
        setNullableString(stmt, 8, branding.bannerPath)
        setNullableString(stmt, 9, branding.category)
        setNullableString(stmt, 10, branding.icon)
        stmt.executeQuery().use { rs ->
            if (!rs.next()) {
                throw IllegalStateException("Company branding upsert returned no row")
            }
            mapBranding(rs)
        }
    }

    override fun setTransactionCorrelationId(
        session: TransactionalSession,
        correlationId: String?,
    ) {
        val sanitized = correlationId?.trim()?.take(64).orEmpty()
        session.connection.prepareStatement(SET_CORRELATION_ID_SQL).use { stmt ->
            stmt.setString(1, sanitized)
            stmt.executeQuery().close()
        }
    }

    override fun findPublicBrandingByCompanyId(
        session: TransactionalSession,
        companyId: UUID,
    ): PublicCompanyBranding? = session.connection.prepareStatement(FIND_PUBLIC_BY_COMPANY_SQL).use { stmt ->
        stmt.setString(1, companyId.toString())
        stmt.executeQuery().use { rs ->
            if (!rs.next()) {
                null
            } else {
                PublicCompanyBranding(
                    companyId = UUID.fromString(rs.getString("company_id")),
                    companyName = rs.getString("company_name"),
                    displayName = rs.getString("display_name"),
                    tagline = rs.getString("tagline"),
                    primaryColor = rs.getString("primary_color"),
                    secondaryColor = rs.getString("secondary_color"),
                    accentColor = rs.getString("accent_color"),
                    logoPath = rs.getString("logo_path"),
                    bannerPath = rs.getString("banner_path"),
                    category = rs.getString("category"),
                    icon = rs.getString("icon"),
                )
            }
        }
    }

    override fun listPublicDirectory(
        session: TransactionalSession,
        page: PageRequest,
    ): PagedResult<PublicCompanyDirectoryEntry> = session.connection.prepareStatement(LIST_DIRECTORY_SQL).use { stmt ->
        stmt.setInt(1, page.limit + 1)
        stmt.setInt(2, page.offset)
        val window = stmt.executeQuery().use { rs ->
            buildList {
                while (rs.next()) {
                    add(
                        PublicCompanyDirectoryEntry(
                            branding = PublicCompanyBranding(
                                companyId = UUID.fromString(rs.getString("company_id")),
                                companyName = rs.getString("company_name"),
                                displayName = rs.getString("display_name"),
                                tagline = rs.getString("tagline"),
                                primaryColor = rs.getString("primary_color"),
                                secondaryColor = rs.getString("secondary_color"),
                                accentColor = rs.getString("accent_color"),
                                logoPath = rs.getString("logo_path"),
                                bannerPath = rs.getString("banner_path"),
                                category = rs.getString("category"),
                                icon = rs.getString("icon"),
                            ),
                            activeMemberCount = rs.getInt("active_member_count"),
                            publishedCourseCount = rs.getInt("published_course_count"),
                        ),
                    )
                }
            }
        }
        PagedResult(window.take(page.limit), page.limit, page.offset, window.size > page.limit)
    }

    private fun setNullableString(stmt: java.sql.PreparedStatement, index: Int, value: String?) {
        if (value == null) {
            stmt.setNull(index, Types.VARCHAR)
        } else {
            stmt.setString(index, value)
        }
    }

    private fun mapBranding(rs: ResultSet): CompanyBranding = CompanyBranding(
        companyId = UUID.fromString(rs.getString("company_id")),
        displayName = rs.getString("display_name"),
        tagline = rs.getString("tagline"),
        primaryColor = rs.getString("primary_color"),
        secondaryColor = rs.getString("secondary_color"),
        accentColor = rs.getString("accent_color"),
        logoPath = rs.getString("logo_path"),
        bannerPath = rs.getString("banner_path"),
        updatedAt = rs.getObject("updated_at", OffsetDateTime::class.java).toInstant(),
        category = rs.getString("category"),
        icon = rs.getString("icon"),
    )

    private companion object {
        const val FIND_BY_COMPANY_SQL = """
            SELECT company_id, display_name, tagline, primary_color, secondary_color, accent_color,
                   logo_path, banner_path, updated_at, category, icon
            FROM nexora.company_branding
            WHERE company_id = ?::uuid
        """

        const val UPSERT_SQL = """
            INSERT INTO nexora.company_branding (
                company_id, display_name, tagline, primary_color, secondary_color, accent_color, logo_path, banner_path,
                category, icon
            )
            VALUES (?::uuid, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (company_id) DO UPDATE
                SET display_name = EXCLUDED.display_name,
                    tagline = EXCLUDED.tagline,
                    primary_color = EXCLUDED.primary_color,
                    secondary_color = EXCLUDED.secondary_color,
                    accent_color = EXCLUDED.accent_color,
                    logo_path = EXCLUDED.logo_path,
                    banner_path = EXCLUDED.banner_path,
                    category = EXCLUDED.category,
                    icon = EXCLUDED.icon,
                    updated_at = GREATEST(now(), nexora.company_branding.created_at)
            RETURNING company_id, display_name, tagline, primary_color, secondary_color, accent_color,
                      logo_path, banner_path, updated_at, category, icon
        """

        const val FIND_PUBLIC_BY_COMPANY_SQL = """
            SELECT company_id, company_name, display_name, tagline, primary_color, secondary_color, accent_color,
                   logo_path, banner_path, category, icon
            FROM nexora.public_company_branding
            WHERE company_id = ?::uuid
        """

        const val LIST_DIRECTORY_SQL = """
            SELECT company_id, company_name, display_name, tagline, primary_color, secondary_color, accent_color,
                   logo_path, banner_path, category, icon, active_member_count, published_course_count
            FROM nexora.public_company_directory
            ORDER BY lower(coalesce(display_name, company_name)), company_id
            LIMIT ? OFFSET ?
        """

        const val SET_CORRELATION_ID_SQL = "SELECT set_config('app.correlation_id', ?, true)"
    }
}
