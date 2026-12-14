package com.nexora.backend.adapter.http.ktor

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule
import com.nexora.backend.application.chat.ConversationSummary
import com.nexora.backend.application.chat.TutorChatService
import com.nexora.backend.application.community.CommunityPostCursor
import com.nexora.backend.application.community.CommunityService
import com.nexora.backend.application.community.ItemView
import com.nexora.backend.application.multitenant.ResourceNotFoundException
import com.nexora.backend.application.platform.PlatformRateLimiter
import com.nexora.backend.domain.community.ContentReport
import com.nexora.backend.domain.community.ItemStatus
import com.nexora.backend.domain.community.ReactionKind
import com.nexora.backend.domain.community.ReactionSummary
import com.nexora.backend.domain.community.ReportReason
import com.nexora.backend.domain.community.ReportResolution
import com.nexora.backend.domain.community.TutorConversation
import com.nexora.backend.domain.community.TutorMessage
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.plugins.callid.callId
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondTextWriter
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import java.time.Duration
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore

private const val MAX_COMMUNITY_BYTES = 65_536
private const val DEFAULT_PAGE = 20

private data class PostRequest(val title: String? = null, val body: String? = null, val links: List<String>? = null)
private data class CommentRequest(val body: String? = null, val links: List<String>? = null)
private data class ReportRequest(val reason: String? = null, val details: String? = null)
private data class ResolveRequest(val resolution: String? = null)
private data class OpenConversationRequest(val tutorId: String? = null)
private data class MessageRequest(val body: String? = null)
private data class ReadRequest(val upTo: Int? = null)

/**
 * Phase 6 routes. The community of a course is shared by its enrolled students and its trainers (moderators);
 * tutor conversations are 1:1. Roles, reaction totals and message numbers are always decided by the server.
 */
internal fun Route.registerCommunityRoutes(community: CommunityService?, chat: TutorChatService?) {
    val writes = PlatformRateLimiter(maxRequestsPerCaller = 30, maxGlobalRequests = 600, window = Duration.ofMinutes(1))
    val streams = Semaphore(24)
    val eventMapper = ObjectMapper().registerModule(JavaTimeModule()).disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
    authenticate(NEXORA_JWT_AUTH) {
        get("/api/v1/courses/{courseId}/community/posts") {
            val service = community ?: throw persistenceUnavailable()
            val limit = call.queryInt("limit", DEFAULT_PAGE)
            val page = service.listPosts(call.requireVerifiedPrincipal(), call.communityCourseId(), call.communityPostCursor(), limit)
            call.communityNoStore()
            call.respond(buildMap {
                put("posts", page.posts.map(::itemBody))
                page.nextCursor?.let {
                    put("nextCursor", "${it.createdAt}~${it.id}")
                    put("nextBefore", it.createdAt)
                }
            })
        }

        post("/api/v1/courses/{courseId}/community/posts") {
            val service = community ?: throw persistenceUnavailable()
            if (!call.allowCommunityWrite(writes)) return@post
            val courseId = call.communityCourseId()
            val request = call.receiveBoundedJson(PostRequest::class.java, MAX_COMMUNITY_BYTES)
            val created = service.createPost(
                call.requireVerifiedPrincipal(), courseId,
                request.title ?: throw invalidCommunity("title"), request.body ?: throw invalidCommunity("body"), request.links.orEmpty(),
            )
            call.communityNoStore()
            call.respond(HttpStatusCode.Created, itemBody(created))
        }

        get("/api/v1/community/posts/{postId}") {
            val service = community ?: throw persistenceUnavailable()
            val thread = service.getThread(call.requireVerifiedPrincipal(), call.communityId("postId", "invalid_post_id"))
            call.communityNoStore()
            call.respond(mapOf(
                "post" to itemBody(thread.post),
                "comments" to thread.comments.map(::itemBody),
                "canWrite" to thread.canWrite,
                "isModerator" to thread.isModerator,
            ))
        }

        post("/api/v1/community/posts/{postId}/comments") {
            val service = community ?: throw persistenceUnavailable()
            if (!call.allowCommunityWrite(writes)) return@post
            val postId = call.communityId("postId", "invalid_post_id")
            val request = call.receiveBoundedJson(CommentRequest::class.java, MAX_COMMUNITY_BYTES)
            val created = service.addComment(call.requireVerifiedPrincipal(), postId, request.body ?: throw invalidCommunity("body"), request.links.orEmpty())
            call.communityNoStore()
            call.respond(HttpStatusCode.Created, itemBody(created))
        }

        put("/api/v1/community/items/{itemId}/reactions/{kind}") {
            val service = community ?: throw persistenceUnavailable()
            val summary = service.setReaction(call.requireVerifiedPrincipal(), call.itemId(), call.reactionKind(), present = true)
            call.communityNoStore()
            call.respond(reactionBody(summary))
        }

        delete("/api/v1/community/items/{itemId}/reactions/{kind}") {
            val service = community ?: throw persistenceUnavailable()
            val summary = service.setReaction(call.requireVerifiedPrincipal(), call.itemId(), call.reactionKind(), present = false)
            call.communityNoStore()
            call.respond(reactionBody(summary))
        }

        delete("/api/v1/community/items/{itemId}") {
            val service = community ?: throw persistenceUnavailable()
            service.removeItem(call.requireVerifiedPrincipal(), call.itemId())
            call.respond(HttpStatusCode.NoContent)
        }

        post("/api/v1/community/items/{itemId}/reports") {
            val service = community ?: throw persistenceUnavailable()
            if (!call.allowCommunityWrite(writes)) return@post
            val itemId = call.itemId()
            val request = call.receiveBoundedJson(ReportRequest::class.java, MAX_COMMUNITY_BYTES)
            val reason = ReportReason.entries.firstOrNull { it.name.lowercase(Locale.ROOT) == request.reason }
                ?: throw invalidCommunity("reason")
            val report = service.report(call.requireVerifiedPrincipal(), itemId, reason, request.details)
            call.communityNoStore()
            call.respond(HttpStatusCode.Created, reportBody(report))
        }

        get("/api/v1/courses/{courseId}/community/reports") {
            val service = community ?: throw persistenceUnavailable()
            val reports = service.listReports(call.requireVerifiedPrincipal(), call.communityCourseId())
            call.communityNoStore()
            call.respond(mapOf("reports" to reports.map(::reportBody)))
        }

        post("/api/v1/community/reports/{reportId}/resolve") {
            val service = community ?: throw persistenceUnavailable()
            val reportId = call.communityId("reportId", "invalid_report_id")
            val request = call.receiveBoundedJson(ResolveRequest::class.java, MAX_COMMUNITY_BYTES)
            val resolution = ReportResolution.entries.firstOrNull { it.name.lowercase(Locale.ROOT) == request.resolution }
                ?: throw invalidCommunity("resolution")
            call.communityNoStore()
            call.respond(reportBody(service.resolveReport(call.requireVerifiedPrincipal(), reportId, resolution)))
        }

        post("/api/v1/courses/{courseId}/tutor-conversations") {
            val service = chat ?: throw persistenceUnavailable()
            val courseId = call.communityCourseId()
            val request = call.receiveBoundedJson(OpenConversationRequest::class.java, MAX_COMMUNITY_BYTES)
            val tutorId = request.tutorId?.let { raw ->
                runCatching { UUID.fromString(raw) }.getOrNull()?.takeIf { it.toString().equals(raw, ignoreCase = true) }
                    ?: throw invalidCommunity("tutor_id")
            }
            val opened = service.openConversation(call.requireVerifiedPrincipal(), courseId, tutorId)
            call.communityNoStore()
            call.respond(if (opened.created) HttpStatusCode.Created else HttpStatusCode.OK, conversationBody(opened.conversation))
        }

        get("/api/v1/me/tutor-conversations") {
            val service = chat ?: throw persistenceUnavailable()
            val conversations = service.listConversations(call.requireVerifiedPrincipal())
            call.communityNoStore()
            call.respond(mapOf("conversations" to conversations.map(::summaryBody)))
        }

        get("/api/v1/tutor-conversations/{conversationId}/messages") {
            val service = chat ?: throw persistenceUnavailable()
            val page = service.messages(
                call.requireVerifiedPrincipal(), call.conversationId(), call.queryInt("after", 0), call.queryInt("limit", 50),
            )
            call.communityNoStore()
            call.respond(mapOf(
                "conversation" to conversationBody(page.access.conversation),
                "canWrite" to page.access.canWrite,
                "messages" to page.messages.map(::messageBody),
            ))
        }

        post("/api/v1/tutor-conversations/{conversationId}/messages") {
            val service = chat ?: throw persistenceUnavailable()
            if (!call.allowCommunityWrite(writes)) return@post
            val conversationId = call.conversationId()
            val request = call.receiveBoundedJson(MessageRequest::class.java, MAX_COMMUNITY_BYTES)
            val sent = service.send(call.requireVerifiedPrincipal(), conversationId, request.body ?: throw invalidCommunity("body"))
            call.communityNoStore()
            call.respond(HttpStatusCode.Created, messageBody(sent))
        }

        get("/api/v1/me/tutor-notifications") {
            val service = chat ?: throw persistenceUnavailable()
            val unread = service.listConversations(call.requireVerifiedPrincipal()).filter { it.unread > 0 }
            call.communityNoStore()
            call.respond(mapOf("items" to unread.map {
                mapOf("conversationId" to it.conversation.id, "unread" to it.unread, "lastSeq" to it.lastSeq)
            }))
        }

        get("/api/v1/tutor-conversations/{conversationId}/events") {
            val service = chat ?: throw persistenceUnavailable()
            val actor = call.requireVerifiedPrincipal()
            val conversationId = call.conversationId()
            val lastEvent = call.request.headers["Last-Event-ID"]
            var cursor = if (lastEvent == null) call.queryInt("after", 0)
                else lastEvent.toIntOrNull() ?: throw invalidCommunity("after")
            if (!streams.tryAcquire()) throw ServiceUnavailableApiException("chat_stream_busy", "Too many open chat streams")
            try {
                var page = service.messages(actor, conversationId, cursor, 50)
                call.communityNoStore()
                call.respondTextWriter(ContentType.Text.EventStream) {
                    write("retry: 3000\n\n")
                    repeat(10) { tick ->
                        if (!Instant.now().isBefore(actor.expiresAt)) return@respondTextWriter
                        if (tick > 0) {
                            page = try {
                                service.messages(actor, conversationId, cursor, 50)
                            } catch (_: ResourceNotFoundException) {
                                return@respondTextWriter
                            }
                        }
                        if (page.messages.isEmpty()) write(": heartbeat\n\n")
                        for (message in page.messages) {
                            cursor = message.seq
                            write("id: $cursor\nevent: message\ndata: ${eventMapper.writeValueAsString(messageBody(message))}\n\n")
                        }
                        flush()
                        if (tick < 9 && page.messages.size < 50) delay(1500)
                    }
                }
            } finally {
                streams.release()
            }
        }

        post("/api/v1/tutor-conversations/{conversationId}/read") {
            val service = chat ?: throw persistenceUnavailable()
            val conversationId = call.conversationId()
            val request = call.receiveBoundedJson(ReadRequest::class.java, MAX_COMMUNITY_BYTES)
            service.markRead(call.requireVerifiedPrincipal(), conversationId, request.upTo ?: throw invalidCommunity("up_to"))
            call.respond(HttpStatusCode.NoContent)
        }
    }
}

internal suspend fun ApplicationCall.allowCommunityWrite(limiter: PlatformRateLimiter): Boolean {
    val decision = limiter.tryAcquire(requireVerifiedPrincipal().userId.toString())
    if (decision.allowed) return true
    response.header(HttpHeaders.RetryAfter, decision.retryAfterSeconds.toString())
    communityNoStore()
    respond(HttpStatusCode.TooManyRequests, ApiErrorResponse(
        ErrorDetail("community_rate_limited", "Too many community writes; retry later", callId),
    ))
    return false
}

internal fun ApplicationCall.communityNoStore() = response.header(HttpHeaders.CacheControl, "no-store")

internal fun invalidCommunity(field: String) = BadRequestApiException("invalid_$field", "Invalid $field")

private fun ApplicationCall.communityCourseId(): UUID =
    parseCanonicalUuidParam("courseId", "invalid_course_id", "Invalid course identifier")

internal fun ApplicationCall.communityId(name: String, code: String): UUID = parseCanonicalUuidParam(name, code, "Invalid identifier")

private fun ApplicationCall.itemId(): UUID = communityId("itemId", "invalid_item_id")

private fun ApplicationCall.conversationId(): UUID = communityId("conversationId", "invalid_conversation_id")

internal fun ApplicationCall.reactionKind(): ReactionKind =
    ReactionKind.entries.firstOrNull { it.name.lowercase(Locale.ROOT) == parameters["kind"] } ?: throw invalidCommunity("reaction")

internal fun ApplicationCall.communityPostCursor(): CommunityPostCursor? {
    val cursor = request.queryParameters.getAll("cursor").orEmpty()
    val before = request.queryParameters.getAll("before").orEmpty()
    if (cursor.size > 1 || (cursor.isNotEmpty() && before.isNotEmpty())) throw invalidCommunity("cursor")
    if (before.size > 1) throw invalidCommunity("before")
    cursor.singleOrNull()?.let { raw ->
        if (raw.length > 80) throw invalidCommunity("cursor")
        val parts = raw.split('~', limit = 3)
        if (parts.size != 2) throw invalidCommunity("cursor")
        val id = runCatching { UUID.fromString(parts[1]) }.getOrNull()
            ?.takeIf { it.toString() == parts[1] } ?: throw invalidCommunity("cursor")
        return CommunityPostCursor(parseFeedInstant(parts[0], "cursor"), id)
    }
    return before.singleOrNull()?.let { CommunityPostCursor(parseFeedInstant(it, "before")) }
}

private fun parseFeedInstant(raw: String, field: String): Instant {
    val instant = try { Instant.parse(raw) } catch (_: DateTimeParseException) { throw invalidCommunity(field) }
    // PostgreSQL infinity and values outside the supported .NET/JS date range are not page positions.
    if (instant < Instant.parse("0001-01-01T00:00:00Z") || instant >= Instant.parse("+10000-01-01T00:00:00Z")) {
        throw invalidCommunity(field)
    }
    return instant
}

internal fun ApplicationCall.queryInt(name: String, default: Int): Int {
    val raw = request.queryParameters[name] ?: return default
    return raw.toIntOrNull() ?: throw invalidCommunity(name)
}

private fun itemBody(view: ItemView): Map<String, Any?> {
    val item = view.item
    val common = mapOf(
        "id" to item.id,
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

internal fun reactionBody(summary: ReactionSummary): Map<String, Any?> = mapOf(
    "counts" to ReactionKind.entries.associate { it.name.lowercase(Locale.ROOT) to (summary.counts[it] ?: 0) },
    "mine" to summary.mine.map { it.name.lowercase(Locale.ROOT) }.sorted(),
)

private fun reportBody(report: ContentReport): Map<String, Any?> = mapOf(
    "id" to report.id,
    "itemId" to report.itemId,
    "courseId" to report.courseId,
    "reporterId" to report.reporterId,
    "reason" to report.reason.name.lowercase(Locale.ROOT),
    "details" to report.details,
    "status" to report.status.name.lowercase(Locale.ROOT),
    "createdAt" to report.createdAt,
    "resolvedAt" to report.resolvedAt,
)

private fun conversationBody(conversation: TutorConversation): Map<String, Any?> = mapOf(
    "id" to conversation.id,
    "courseId" to conversation.courseId,
    "studentId" to conversation.studentId,
    "tutorId" to conversation.tutorId,
    "createdAt" to conversation.createdAt,
)

private fun summaryBody(summary: ConversationSummary): Map<String, Any?> = conversationBody(summary.conversation) + mapOf(
    "role" to if (summary.callerIsStudent) "student" else "tutor",
    "lastSeq" to summary.lastSeq,
    "unread" to summary.unread,
    "lastMessageAt" to summary.lastMessageAt,
)

private fun messageBody(message: TutorMessage): Map<String, Any?> = mapOf(
    "seq" to message.seq,
    "senderId" to message.senderId,
    "body" to message.body,
    "createdAt" to message.createdAt,
)
