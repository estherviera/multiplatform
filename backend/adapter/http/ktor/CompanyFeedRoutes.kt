package com.nexora.backend.adapter.http.ktor

import com.nexora.backend.application.companyfeed.CompanyFeedService
import com.nexora.backend.application.companyfeed.FeedItemView
import com.nexora.backend.application.platform.PlatformRateLimiter
import com.nexora.backend.domain.community.ItemStatus
import com.nexora.backend.domain.community.ReportReason
import com.nexora.backend.domain.community.ReportResolution
import com.nexora.backend.domain.companyfeed.CompanyFeedReport
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.plugins.callid.callId
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import java.time.Duration
import java.util.Locale

private const val MAX_FEED_BYTES = 65_536
private const val DEFAULT_FEED_PAGE = 20

private data class FeedPostRequest(val title: String? = null, val body: String? = null, val links: List<String>? = null)
private data class FeedCommentRequest(val body: String? = null, val links: List<String>? = null)
private data class FeedReportRequest(val reason: String? = null, val details: String? = null)
private data class FeedResolveRequest(val resolution: String? = null)

/**
 * Company wall routes (V27). Active members of the company read and write; company administrators moderate.
 * Non-members receive the same 404 as for an unknown company.
 */
internal fun Route.registerCompanyFeedRoutes(feed: CompanyFeedService?) {
    val writes = PlatformRateLimiter(maxRequestsPerCaller = 30, maxGlobalRequests = 600, window = Duration.ofMinutes(1))
    authenticate(NEXORA_JWT_AUTH) {
        get("/api/v1/companies/{companyId}/feed/posts") {
            val service = feed ?: throw persistenceUnavailable()
            val limit = call.queryInt("limit", DEFAULT_FEED_PAGE)
            val page = service.listPosts(call.requireVerifiedPrincipal(), call.parseCanonicalUuidParam("companyId"), call.communityPostCursor(), limit)
            call.communityNoStore()
            call.respond(buildMap {
                put("posts", page.posts.map(::feedItemBody))
                put("isModerator", page.isModerator)
                page.nextCursor?.let { put("nextCursor", "${it.createdAt}~${it.id}") }
            })
        }

        post("/api/v1/companies/{companyId}/feed/posts") {
            val service = feed ?: throw persistenceUnavailable()
            if (!call.allowCommunityWrite(writes)) return@post
            val companyId = call.parseCanonicalUuidParam("companyId")
            val request = call.receiveBoundedJson(FeedPostRequest::class.java, MAX_FEED_BYTES)
            val created = service.createPost(
                call.requireVerifiedPrincipal(), companyId, request.title,
                request.body ?: throw invalidCommunity("body"), request.links.orEmpty(),
            )
            call.communityNoStore()
            call.respond(HttpStatusCode.Created, feedItemBody(created))
        }

        get("/api/v1/companies/{companyId}/feed/reports") {
            val service = feed ?: throw persistenceUnavailable()
            val reports = service.listReports(call.requireVerifiedPrincipal(), call.parseCanonicalUuidParam("companyId"))
            call.communityNoStore()
            call.respond(mapOf("reports" to reports.map(::feedReportBody)))
        }

        get("/api/v1/feed/items/{itemId}") {
            val service = feed ?: throw persistenceUnavailable()
            val thread = service.getThread(call.requireVerifiedPrincipal(), call.communityId("itemId", "invalid_item_id"))
            call.communityNoStore()
            call.respond(mapOf(
                "post" to feedItemBody(thread.post),
                "comments" to thread.comments.map(::feedItemBody),
                "isModerator" to thread.isModerator,
            ))
        }

        post("/api/v1/feed/items/{itemId}/comments") {
            val service = feed ?: throw persistenceUnavailable()
            if (!call.allowCommunityWrite(writes)) return@post
            val postId = call.communityId("itemId", "invalid_item_id")
            val request = call.receiveBoundedJson(FeedCommentRequest::class.java, MAX_FEED_BYTES)
            val created = service.addComment(call.requireVerifiedPrincipal(), postId, request.body ?: throw invalidCommunity("body"), request.links.orEmpty())
            call.communityNoStore()
            call.respond(HttpStatusCode.Created, feedItemBody(created))
        }

        put("/api/v1/feed/items/{itemId}/reactions/{kind}") {
            val service = feed ?: throw persistenceUnavailable()
            val summary = service.setReaction(call.requireVerifiedPrincipal(), call.communityId("itemId", "invalid_item_id"), call.reactionKind(), true)
            call.communityNoStore()
            call.respond(reactionBody(summary))
        }

        delete("/api/v1/feed/items/{itemId}/reactions/{kind}") {
            val service = feed ?: throw persistenceUnavailable()
            val summary = service.setReaction(call.requireVerifiedPrincipal(), call.communityId("itemId", "invalid_item_id"), call.reactionKind(), false)
            call.communityNoStore()
            call.respond(reactionBody(summary))
        }

        delete("/api/v1/feed/items/{itemId}") {
            val service = feed ?: throw persistenceUnavailable()
            service.removeItem(call.requireVerifiedPrincipal(), call.communityId("itemId", "invalid_item_id"), call.callId)
            call.respond(HttpStatusCode.NoContent)
        }

        post("/api/v1/feed/items/{itemId}/reports") {
            val service = feed ?: throw persistenceUnavailable()
            if (!call.allowCommunityWrite(writes)) return@post
            val itemId = call.communityId("itemId", "invalid_item_id")
            val request = call.receiveBoundedJson(FeedReportRequest::class.java, MAX_FEED_BYTES)
            val reason = ReportReason.entries.firstOrNull { it.name.lowercase(Locale.ROOT) == request.reason } ?: throw invalidCommunity("reason")
            val report = service.report(call.requireVerifiedPrincipal(), itemId, reason, request.details)
            call.communityNoStore()
            call.respond(HttpStatusCode.Created, feedReportBody(report))
        }

        post("/api/v1/feed/reports/{reportId}/resolve") {
            val service = feed ?: throw persistenceUnavailable()
            val reportId = call.communityId("reportId", "invalid_report_id")
            val request = call.receiveBoundedJson(FeedResolveRequest::class.java, MAX_FEED_BYTES)
            val resolution = ReportResolution.entries.firstOrNull { it.name.lowercase(Locale.ROOT) == request.resolution }
                ?: throw invalidCommunity("resolution")
            call.communityNoStore()
            call.respond(feedReportBody(service.resolveReport(call.requireVerifiedPrincipal(), reportId, resolution, call.callId)))
        }
    }
}

private fun feedItemBody(view: FeedItemView): Map<String, Any?> {
    val item = view.item
    val common = mapOf(
        "id" to item.id,
        "companyId" to item.companyId,
        "kind" to item.kind.name.lowercase(Locale.ROOT),
        "parentId" to item.parentId,
        "status" to item.status.name.lowercase(Locale.ROOT),
        "createdAt" to item.createdAt,
    )
    // Removed content keeps its row for moderation, but its text and author never reach clients.
    if (item.status == ItemStatus.REMOVED) return common + mapOf("removedAt" to item.removedAt)
    return common + mapOf(
        "authorId" to item.authorId,
        "title" to item.title,
        "body" to item.body,
        "links" to item.links,
        "reactions" to reactionBody(view.reactions),
        "commentCount" to view.commentCount.takeIf { item.parentId == null },
    )
}

private fun feedReportBody(report: CompanyFeedReport): Map<String, Any?> = mapOf(
    "id" to report.id,
    "itemId" to report.itemId,
    "companyId" to report.companyId,
    "reporterId" to report.reporterId,
    "reason" to report.reason.name.lowercase(Locale.ROOT),
    "details" to report.details,
    "status" to report.status.name.lowercase(Locale.ROOT),
    "createdAt" to report.createdAt,
    "resolvedAt" to report.resolvedAt,
)
