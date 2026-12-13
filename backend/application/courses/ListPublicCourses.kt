package com.nexora.backend.application.courses

import com.nexora.backend.domain.courses.CourseStatus
import com.nexora.backend.domain.courses.CourseVisibility
import com.nexora.backend.domain.multitenant.CompanyStatus
import com.nexora.backend.domain.multitenant.PageRequest
import com.nexora.backend.domain.multitenant.PagedResult
import com.nexora.backend.domain.multitenant.PublicCompanyBranding
import java.util.Currency
import java.util.UUID

data class PublicCatalogCourse(
    val id: UUID,
    val companyId: UUID,
    val title: String,
    val categoryId: UUID?,
    val topicIds: Set<UUID>,
    val priceMinor: Long,
    val currency: Currency,
    val companyName: String? = null,
    val companyBranding: PublicCompanyBranding? = null,
    val description: String = "",
) {
    init {
        require(priceMinor >= 0) { "Price cannot be negative" }
    }
}

data class CatalogCourseCandidate(
    val summary: PublicCatalogCourse,
    val status: CourseStatus,
    val visibility: CourseVisibility,
    val companyStatus: CompanyStatus,
)

data class CatalogFilters(
    val companyId: UUID? = null,
    val categoryId: UUID? = null,
    val topicId: UUID? = null,
    val currency: Currency? = null,
    val minimumPriceMinor: Long? = null,
    val maximumPriceMinor: Long? = null,
) {
    init {
        require(minimumPriceMinor == null || minimumPriceMinor >= 0)
        require(maximumPriceMinor == null || maximumPriceMinor >= (minimumPriceMinor ?: 0))
        require(currency != null || (minimumPriceMinor == null && maximumPriceMinor == null)) {
            "Currency is required when filtering by price"
        }
    }

    internal fun matches(course: PublicCatalogCourse): Boolean =
        (companyId == null || course.companyId == companyId) &&
            (categoryId == null || course.categoryId == categoryId) &&
            (topicId == null || topicId in course.topicIds) &&
            (currency == null || course.currency == currency) &&
            (minimumPriceMinor == null || course.priceMinor >= minimumPriceMinor) &&
            (maximumPriceMinor == null || course.priceMinor <= maximumPriceMinor)
}

fun interface PublicCourseCatalogSource {
    /** Return a fresh snapshot with only fields needed to decide and project public visibility. */
    suspend fun readCandidates(): List<CatalogCourseCandidate>
}

data class CourseTaxonomyEntry(val id: UUID, val label: String)
data class CourseTaxonomy(val categories: List<CourseTaxonomyEntry>, val topics: List<CourseTaxonomyEntry>)

interface PublicCourseCatalogRepository {
    suspend fun list(filters: CatalogFilters, page: PageRequest): PagedResult<PublicCatalogCourse>
}

class ListPublicCourses(private val repository: PublicCourseCatalogRepository) {
    constructor(source: PublicCourseCatalogSource) : this(object : PublicCourseCatalogRepository {
        override suspend fun list(filters: CatalogFilters, page: PageRequest): PagedResult<PublicCatalogCourse> =
            listInMemory(source, filters, page)
    })

    suspend fun execute(
        filters: CatalogFilters = CatalogFilters(),
        page: PageRequest = PageRequest(),
    ): PagedResult<PublicCatalogCourse> = repository.list(filters, page)
}

private suspend fun listInMemory(
    source: PublicCourseCatalogSource,
    filters: CatalogFilters,
    page: PageRequest,
): PagedResult<PublicCatalogCourse> {
    val window = source.readCandidates().asSequence()
        .filter { it.status == CourseStatus.PUBLISHED && it.visibility == CourseVisibility.PUBLIC }
        .filter { it.companyStatus == CompanyStatus.ACTIVE }
        .map { it.summary }
        .filter(filters::matches)
        .sortedBy { it.id }
        .drop(page.offset)
        .take(page.limit + 1)
        .toList()

    return PagedResult(window.take(page.limit), page.limit, page.offset, window.size > page.limit)
}
