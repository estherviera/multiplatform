package com.nexora.backend.adapter.http.ktor

import com.fasterxml.jackson.databind.JsonNode
import com.nexora.backend.application.courses.CatalogFilters
import com.nexora.backend.application.courses.ChangeCoursePublication
import com.nexora.backend.application.courses.CoursePublicationChange
import com.nexora.backend.application.courses.CourseTaxonomy
import com.nexora.backend.application.courses.DraftCourseChange
import com.nexora.backend.application.courses.ListPublicCourses
import com.nexora.backend.application.courses.ManageDraftCourse
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.courses.CourseVisibility
import com.nexora.backend.domain.courses.DraftCourseDetails
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import java.util.Currency
import java.util.Locale
import java.sql.SQLException
import java.sql.SQLTransientConnectionException
import java.util.UUID

private data class ClassificationRequest(val categoryId: JsonNode? = null, val topicIds: JsonNode? = null)
private data class PublicationRequest(
    val visibility: JsonNode? = null,
    val priceMinor: JsonNode? = null,
    val currency: JsonNode? = null,
)

internal fun Route.registerCoursePublicationRoutes(
    management: ManageDraftCourse?,
    publication: ChangeCoursePublication?,
    catalog: ListPublicCourses?,
    taxonomy: (suspend () -> CourseTaxonomy)?,
) {
    get("/api/v1/catalog/courses") {
        val service = catalog ?: throw persistenceUnavailable()
        val filters = call.catalogFilters()
        val pagination = call.parsePageRequest()
        val page = withCatalogPersistence { service.execute(filters, pagination) }
        call.response.header(HttpHeaders.CacheControl, "no-store")
        call.respond(PagedResponse(
            page.items.map {
                buildMap<String, Any?> {
                    put("id", it.id)
                    put("companyId", it.companyId)
                    put("companyName", it.companyName)
                    put("title", it.title)
                    if (it.description.isNotEmpty()) put("description", it.description)
                    put("categoryId", it.categoryId)
                    put("topicIds", it.topicIds)
                    put("priceMinor", it.priceMinor)
                    put("currency", it.currency.currencyCode)
                    it.companyBranding?.let { branding ->
                        put("companyBranding", branding.toPublicResponse())
                    }
                }
            },
            page.limit, page.offset, page.hasMore,
        ))
    }
    get("/api/v1/catalog/taxonomy") {
        val load = taxonomy ?: throw persistenceUnavailable()
        call.respond(withCatalogPersistence { load() })
    }

    authenticate(NEXORA_JWT_AUTH) {
        route("/api/v1/companies/{companyId}/courses/{courseId}") {
            put("/classification") {
                val scope = call.courseScope()
                call.manage(management, scope, call.receiveCourseClassification())
            }
            put("/trainers/{trainerId}") {
                call.manage(management, call.courseScope(), DraftCourseChange.AssignTrainer(call.trainerId()))
            }
            delete("/trainers/{trainerId}") {
                call.manage(management, call.courseScope(), DraftCourseChange.RemoveTrainer(call.trainerId()))
            }
            put("/primary-trainer/{trainerId}") {
                call.manage(management, call.courseScope(), DraftCourseChange.SetPrimaryTrainer(call.trainerId()))
            }
            post("/publish") {
                val scope = call.courseScope()
                val service = publication ?: throw persistenceUnavailable()
                val change = call.receiveCoursePublication()
                call.respondWithCourseDetails(service.execute(scope.principal, scope.companyId, scope.courseId, change))
            }
            post("/archive") {
                val scope = call.courseScope()
                val service = publication ?: throw persistenceUnavailable()
                call.respondWithCourseDetails(service.execute(
                    scope.principal, scope.companyId, scope.courseId, CoursePublicationChange.Archive,
                ))
            }
        }
    }
}

private data class CourseScope(val principal: AuthenticatedPrincipal, val companyId: UUID, val courseId: UUID)

internal suspend fun ApplicationCall.receiveCourseClassification(): DraftCourseChange.Classify {
    val body = receiveBoundedJson(ClassificationRequest::class.java)
    val category = body.categoryId?.takeUnless { it.isNull }?.let { uuid(it.textValue(), "category_id") }
    val topics = body.topicIds?.takeIf { it.isArray && it.size() <= 100 } ?: throw invalid("topic_ids")
    return DraftCourseChange.Classify(category, topics.map { uuid(it.textValue(), "topic_id") }.toSet())
}

internal suspend fun ApplicationCall.receiveCoursePublication(): CoursePublicationChange.Publish {
    val body = receiveBoundedJson(PublicationRequest::class.java)
    val visibility = CourseVisibility.entries.firstOrNull {
        it.name.lowercase(Locale.ROOT) == body.visibility?.textValue()
    } ?: throw invalid("visibility")
    val price = body.priceMinor?.let {
        if (!it.isIntegralNumber || !it.canConvertToLong() || it.longValue() < 0) throw invalid("price_minor")
        it.longValue()
    } ?: 0L
    val currency = body.currency?.let { currency(it.textValue()) } ?: Currency.getInstance("EUR")
    return CoursePublicationChange.Publish(visibility, price, currency)
}

private fun ApplicationCall.courseScope() = CourseScope(
    requireVerifiedPrincipal(),
    parseCanonicalUuidParam("companyId"),
    parseCanonicalUuidParam("courseId", "invalid_course_id", "Invalid course identifier"),
)

private fun ApplicationCall.trainerId() =
    parseCanonicalUuidParam("trainerId", "invalid_trainer_id", "Invalid trainer identifier")

private suspend fun ApplicationCall.manage(
    management: ManageDraftCourse?,
    scope: CourseScope,
    change: DraftCourseChange,
) {
    val service = management ?: throw persistenceUnavailable()
    respondWithCourseDetails(service.execute(scope.principal, scope.companyId, scope.courseId, change))
}

private suspend fun ApplicationCall.respondWithCourseDetails(details: DraftCourseDetails) {
    val course = details.course
    response.header(HttpHeaders.CacheControl, "no-store")
    respond(HttpStatusCode.OK, mapOf(
        "id" to course.id, "companyId" to course.companyId, "title" to course.title,
        "status" to course.status.name.lowercase(Locale.ROOT),
        "visibility" to course.visibility.name.lowercase(Locale.ROOT),
        "categoryId" to details.categoryId, "topicIds" to details.topicIds,
        "trainerIds" to details.trainerIds, "primaryTrainerId" to details.primaryTrainerId,
        "priceMinor" to course.priceMinor, "currency" to course.currency.currencyCode,
    ))
}

private fun ApplicationCall.catalogFilters(): CatalogFilters {
    val query = request.queryParameters
    return try {
        CatalogFilters(
            companyId = query["companyId"]?.let { uuid(it, "company_id") },
            categoryId = query["categoryId"]?.let { uuid(it, "category_id") },
            topicId = query["topicId"]?.let { uuid(it, "topic_id") },
            currency = query["currency"]?.let(::currency),
            minimumPriceMinor = query["minPriceMinor"]?.let { it.toLongOrNull() ?: throw invalid("min_price_minor") },
            maximumPriceMinor = query["maxPriceMinor"]?.let { it.toLongOrNull() ?: throw invalid("max_price_minor") },
        )
    } catch (_: IllegalArgumentException) {
        throw invalid("price_range")
    }
}

private fun uuid(value: String?, field: String): UUID = runCatching { UUID.fromString(value) }.getOrNull()
    ?.takeIf { it.toString().equals(value, ignoreCase = true) }
    ?: throw invalid(field)

private fun currency(value: String?): Currency {
    if (value == null || !value.matches(Regex("[A-Z]{3}"))) throw invalid("currency")
    return runCatching { Currency.getInstance(value) }.getOrElse { throw invalid("currency") }
}

private fun invalid(field: String) = BadRequestApiException("invalid_$field", "Invalid $field")

private suspend fun <T> withCatalogPersistence(read: suspend () -> T): T = try {
    read()
} catch (error: SQLException) {
    val state = error.sqlState
    if (error is SQLTransientConnectionException || state?.startsWith("08") == true ||
        state in setOf("57P01", "57P02", "57P03")
    ) {
        throw persistenceUnavailable()
    }
    throw error
}
