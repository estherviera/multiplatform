package com.nexora.backend.adapter.persistence.postgres

import com.nexora.backend.application.multitenant.CompanyBrandingRepository
import com.nexora.backend.application.persistence.TransactionalSession
import com.nexora.backend.domain.multitenant.CompanyBranding
import com.nexora.backend.domain.multitenant.PublicCompanyBranding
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
                )
            }
        }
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
    )

    private companion object {
        const val FIND_BY_COMPANY_SQL = """
            SELECT company_id, display_name, tagline, primary_color, secondary_color, accent_color,
                   logo_path, banner_path, updated_at
            FROM nexora.company_branding
            WHERE company_id = ?::uuid
        """

        const val UPSERT_SQL = """
            INSERT INTO nexora.company_branding (
                company_id, display_name, tagline, primary_color, secondary_color, accent_color, logo_path, banner_path
            )
            VALUES (?::uuid, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (company_id) DO UPDATE
                SET display_name = EXCLUDED.display_name,
                    tagline = EXCLUDED.tagline,
                    primary_color = EXCLUDED.primary_color,
                    secondary_color = EXCLUDED.secondary_color,
                    accent_color = EXCLUDED.accent_color,
                    logo_path = EXCLUDED.logo_path,
                    banner_path = EXCLUDED.banner_path,
                    updated_at = GREATEST(now(), nexora.company_branding.created_at)
            RETURNING company_id, display_name, tagline, primary_color, secondary_color, accent_color,
                      logo_path, banner_path, updated_at
        """

        const val FIND_PUBLIC_BY_COMPANY_SQL = """
            SELECT company_id, company_name, display_name, tagline, primary_color, secondary_color, accent_color,
                   logo_path, banner_path
            FROM nexora.public_company_branding
            WHERE company_id = ?::uuid
        """

        const val SET_CORRELATION_ID_SQL = "SELECT set_config('app.correlation_id', ?, true)"
    }
}
