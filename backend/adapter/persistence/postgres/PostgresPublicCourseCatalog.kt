package com.nexora.backend.adapter.persistence.postgres

import com.nexora.backend.application.courses.CatalogFilters
import com.nexora.backend.application.courses.CourseTaxonomy
import com.nexora.backend.application.courses.CourseTaxonomyEntry
import com.nexora.backend.application.courses.PublicCatalogCourse
import com.nexora.backend.application.courses.PublicCourseCatalogRepository
import com.nexora.backend.application.persistence.TransactionManager
import com.nexora.backend.domain.multitenant.PageRequest
import com.nexora.backend.domain.multitenant.PagedResult
import java.sql.Connection
import java.util.Currency
import java.util.UUID

class PostgresPublicCourseCatalog(
    private val transactions: TransactionManager,
) : PublicCourseCatalogRepository {
    override suspend fun list(
        filters: CatalogFilters,
        page: PageRequest,
    ): PagedResult<PublicCatalogCourse> = transactions.inInfrastructureTransaction { session ->
        val window = session.connection.prepareStatement(LIST).use { statement ->
            statement.setObject(1, filters.companyId)
            statement.setObject(2, filters.categoryId)
            statement.setObject(3, filters.topicId)
            statement.setString(4, filters.currency?.currencyCode)
            statement.setObject(5, filters.minimumPriceMinor)
            statement.setObject(6, filters.maximumPriceMinor)
            statement.setInt(7, page.limit + 1)
            statement.setInt(8, page.offset)
            statement.executeQuery().use { rows ->
                buildList {
                    while (rows.next()) {
                        add(PublicCatalogCourse(
                            id = rows.getObject("id", UUID::class.java),
                            companyId = rows.getObject("company_id", UUID::class.java),
                            title = rows.getString("title"),
                            categoryId = rows.getObject("category_id", UUID::class.java),
                            topicIds = rows.uuidSet("topic_ids"),
                            priceMinor = rows.getLong("price_minor"),
                            currency = Currency.getInstance(rows.getString("currency")),
                            companyName = rows.getString("company_name"),
                        ))
                    }
                }
            }
        }
        PagedResult(window.take(page.limit), page.limit, page.offset, window.size > page.limit)
    }

    suspend fun taxonomy(): CourseTaxonomy = transactions.inInfrastructureTransaction { session ->
        CourseTaxonomy(
            categories = taxonomyEntries(session.connection, "SELECT id, label FROM nexora.course_categories ORDER BY label, id"),
            topics = taxonomyEntries(session.connection, "SELECT id, label FROM nexora.course_topics ORDER BY label, id"),
        )
    }

    private fun taxonomyEntries(connection: Connection, sql: String): List<CourseTaxonomyEntry> =
        connection.createStatement().use { statement ->
            statement.executeQuery(sql).use { rows ->
                buildList {
                    while (rows.next()) add(CourseTaxonomyEntry(rows.getObject("id", UUID::class.java), rows.getString("label")))
                }
            }
        }

    private companion object {
        const val LIST = """
            WITH filters AS (
                SELECT ?::uuid AS company, ?::uuid AS category, ?::uuid AS topic,
                       ?::text AS currency, ?::bigint AS min_price, ?::bigint AS max_price
            )
            SELECT c.id, c.company_id, c.company_name, c.title, c.category_id, c.topic_ids, c.price_minor, c.currency
            FROM nexora.public_course_catalog c CROSS JOIN filters f
            WHERE (f.company IS NULL OR c.company_id = f.company)
              AND (f.category IS NULL OR c.category_id = f.category)
              AND (f.topic IS NULL OR f.topic = ANY(c.topic_ids))
              AND (f.currency IS NULL OR c.currency = f.currency)
              AND (f.min_price IS NULL OR c.price_minor >= f.min_price)
              AND (f.max_price IS NULL OR c.price_minor <= f.max_price)
            ORDER BY c.id
            LIMIT ? OFFSET ?
        """
    }
}
