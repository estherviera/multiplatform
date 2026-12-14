package com.nexora.backend.adapter.http.ktor

import com.nexora.backend.application.favorites.CourseFavorite
import com.nexora.backend.application.favorites.CourseFavoriteService
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.put

/** Server-side course favorites of the caller (V26). PUT and DELETE are idempotent. */
internal fun Route.registerFavoriteRoutes(favorites: CourseFavoriteService?) {
    authenticate(NEXORA_JWT_AUTH) {
        get("/api/v1/me/favorites") {
            val service = favorites ?: throw persistenceUnavailable()
            val page = service.list(call.requireVerifiedPrincipal(), call.parsePageRequest())
            call.response.header(HttpHeaders.CacheControl, "no-store")
            call.respond(PagedResponse(page.items.map(::favoriteBody), page.limit, page.offset, page.hasMore))
        }

        put("/api/v1/me/favorites/{courseId}") {
            val service = favorites ?: throw persistenceUnavailable()
            val courseId = call.parseCanonicalUuidParam("courseId", "invalid_course_id", "Invalid course identifier")
            val favorite = service.add(call.requireVerifiedPrincipal(), courseId)
            call.response.header(HttpHeaders.CacheControl, "no-store")
            call.respond(HttpStatusCode.OK, favoriteBody(favorite))
        }

        delete("/api/v1/me/favorites/{courseId}") {
            val service = favorites ?: throw persistenceUnavailable()
            val courseId = call.parseCanonicalUuidParam("courseId", "invalid_course_id", "Invalid course identifier")
            service.remove(call.requireVerifiedPrincipal(), courseId)
            call.respond(HttpStatusCode.NoContent)
        }
    }
}

private fun favoriteBody(favorite: CourseFavorite): Map<String, Any?> = mapOf(
    "courseId" to favorite.courseId,
    "createdAt" to favorite.createdAt,
    "companyId" to favorite.companyId,
    "companyName" to favorite.companyName,
    "title" to favorite.title,
    "available" to favorite.available,
)
