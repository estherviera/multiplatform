package com.nexora.backend

import com.nexora.backend.application.community.CommunityService
import com.nexora.backend.application.multitenant.DomainConflictException
import com.nexora.backend.application.multitenant.DomainValidationException
import com.nexora.backend.application.multitenant.ForbiddenOperationException
import com.nexora.backend.application.multitenant.ResourceNotFoundException
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.community.ItemStatus
import com.nexora.backend.domain.community.ReactionKind
import com.nexora.backend.domain.community.ReportReason
import com.nexora.backend.domain.community.ReportResolution
import com.nexora.backend.domain.community.ReportStatus
import com.nexora.backend.domain.courses.CourseStatus
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class CommunityServiceTest {
    private val course = UUID.randomUUID()
    private val trainer = principal()
    private val student = principal()
    private val classmate = principal()
    private val outsider = principal()
    private val store = InMemoryCommunityStore().apply {
        courses[course] = InMemoryCommunityStore.CourseState(CourseStatus.PUBLISHED)
        moderators += course to trainer.userId
        students += course to student.userId
        students += course to classmate.userId
    }
    private val service = CommunityService(store.transactions, store)

    @Test
    fun `students and trainers post and comment, and the feed counts comments`() = runBlocking<Unit> {
        val post = service.createPost(student, course, " Duda sobre el módulo 1 ", " ¿Cómo empiezo? ", listOf("https://example.org/ayuda"))
        assertEquals("Duda sobre el módulo 1", post.item.title)
        service.addComment(trainer, post.item.id, "Empieza por la lección 1", emptyList())
        service.addComment(classmate, post.item.id, "+1", emptyList())

        val feed = service.listPosts(classmate, course, null, 20).posts
        assertEquals(1, feed.size)
        assertEquals(2, feed.single().commentCount)
        assertEquals(2, service.getThread(student, post.item.id).comments.size)
    }

    @Test
    fun `outsiders cannot see the community and see the same error as a missing course`() = runBlocking<Unit> {
        val post = service.createPost(student, course, "Hola", "Mundo", emptyList())
        assertFailsWith<ResourceNotFoundException> { service.listPosts(outsider, course, null, 20) }
        assertFailsWith<ResourceNotFoundException> { service.createPost(outsider, course, "Hola", "Mundo", emptyList()) }
        assertFailsWith<ResourceNotFoundException> { service.getThread(outsider, post.item.id) }
        assertFailsWith<ResourceNotFoundException> { service.addComment(outsider, post.item.id, "hola", emptyList()) }
    }

    @Test
    fun `content is validated and links must be https without credentials`() {
        val failure = assertFailsWith<DomainValidationException> {
            runBlocking {
                service.createPost(student, course, "", "x".repeat(10_001), List(6) { "http://example.org" })
            }
        }
        assertTrue(failure.violations.map { it.field }.containsAll(listOf("title", "body", "links")))
        assertFailsWith<DomainValidationException> {
            runBlocking { service.createPost(student, course, "t", "b", listOf("https://user:pass@example.org")) }
        }
        assertFailsWith<DomainValidationException> { runBlocking { service.listPosts(student, course, null, 0) } }
        assertTrue(store.items.isEmpty())
    }

    @Test
    fun `reactions are idempotent, counted per kind and private per person`() = runBlocking<Unit> {
        val post = service.createPost(student, course, "Hola", "Mundo", emptyList())
        service.setReaction(classmate, post.item.id, ReactionKind.LIKE, present = true)
        service.setReaction(classmate, post.item.id, ReactionKind.LIKE, present = true)
        val afterTrainer = service.setReaction(trainer, post.item.id, ReactionKind.USEFUL, present = true)
        assertEquals(mapOf(ReactionKind.LIKE to 1, ReactionKind.USEFUL to 1), afterTrainer.counts)
        assertEquals(setOf(ReactionKind.USEFUL), afterTrainer.mine)

        val afterRemoval = service.setReaction(classmate, post.item.id, ReactionKind.LIKE, present = false)
        assertEquals(mapOf(ReactionKind.USEFUL to 1), afterRemoval.counts)
        assertTrue(afterRemoval.mine.isEmpty())
    }

    @Test
    fun `authors and moderators remove content, other students cannot, and removed content is frozen`() = runBlocking<Unit> {
        val post = service.createPost(student, course, "Hola", "Mundo", emptyList())
        assertFailsWith<ForbiddenOperationException> { service.removeItem(classmate, post.item.id) }

        service.removeItem(trainer, post.item.id)
        assertEquals(ItemStatus.REMOVED, store.items.getValue(post.item.id).status)
        service.removeItem(trainer, post.item.id)

        assertFailsWith<DomainConflictException> { service.addComment(classmate, post.item.id, "hola", emptyList()) }
        assertFailsWith<DomainConflictException> { service.setReaction(classmate, post.item.id, ReactionKind.LIKE, present = true) }
        assertFailsWith<DomainConflictException> { service.report(classmate, post.item.id, ReportReason.SPAM, null) }

        val own = service.createPost(classmate, course, "Mío", "Texto", emptyList())
        service.removeItem(classmate, own.item.id)
        assertEquals(ItemStatus.REMOVED, store.items.getValue(own.item.id).status)
    }

    @Test
    fun `reports are limited to other people's content and resolved only by trainers`() = runBlocking<Unit> {
        val post = service.createPost(student, course, "Oferta", "Compra ya", emptyList())
        assertFailsWith<DomainConflictException> { service.report(student, post.item.id, ReportReason.SPAM, null) }

        val report = service.report(classmate, post.item.id, ReportReason.SPAM, " parece publicidad ")
        assertEquals("parece publicidad", report.details)
        assertFailsWith<DomainConflictException> { service.report(classmate, post.item.id, ReportReason.ABUSE, null) }
        assertFailsWith<ForbiddenOperationException> { service.listReports(classmate, course) }
        assertFailsWith<ForbiddenOperationException> { service.resolveReport(classmate, report.id, ReportResolution.DISMISS) }

        assertEquals(listOf(report.id), service.listReports(trainer, course).map { it.id })
        val resolved = service.resolveReport(trainer, report.id, ReportResolution.REMOVE_CONTENT)
        assertEquals(ReportStatus.ACTIONED, resolved.status)
        assertEquals(ItemStatus.REMOVED, store.items.getValue(post.item.id).status)
        assertTrue(service.listReports(trainer, course).isEmpty())
        assertFailsWith<DomainConflictException> { service.resolveReport(trainer, report.id, ReportResolution.DISMISS) }
    }

    @Test
    fun `dismissing a report keeps the content visible`() = runBlocking<Unit> {
        val post = service.createPost(student, course, "Hola", "Mundo", emptyList())
        val report = service.report(classmate, post.item.id, ReportReason.OFF_TOPIC, null)
        assertEquals(ReportStatus.DISMISSED, service.resolveReport(trainer, report.id, ReportResolution.DISMISS).status)
        assertEquals(ItemStatus.VISIBLE, store.items.getValue(post.item.id).status)
    }

    @Test
    fun `an archived course stays readable but accepts no new activity, while moderation still works`() = runBlocking<Unit> {
        val post = service.createPost(student, course, "Hola", "Mundo", emptyList())
        store.courses.getValue(course).status = CourseStatus.ARCHIVED

        assertEquals(1, service.listPosts(student, course, null, 20).posts.size)
        assertFailsWith<DomainConflictException> { service.createPost(student, course, "Otro", "Texto", emptyList()) }
        assertFailsWith<DomainConflictException> { service.addComment(trainer, post.item.id, "hola", emptyList()) }
        assertFailsWith<DomainConflictException> { service.setReaction(student, post.item.id, ReactionKind.LIKE, present = true) }
        assertFailsWith<DomainConflictException> { service.report(classmate, post.item.id, ReportReason.SPAM, null) }

        service.removeItem(trainer, post.item.id)
        assertEquals(ItemStatus.REMOVED, store.items.getValue(post.item.id).status)
    }

    @Test
    fun `a suspended company freezes writes and a trainer who leaves loses moderation`() = runBlocking<Unit> {
        service.createPost(student, course, "Hola", "Mundo", emptyList())
        store.courses.getValue(course).companyActive = false
        assertFailsWith<DomainConflictException> { service.createPost(student, course, "Otro", "Texto", emptyList()) }

        store.courses.getValue(course).companyActive = true
        store.moderators -= course to trainer.userId
        assertFailsWith<ResourceNotFoundException> { service.listReports(trainer, course) }
    }

    @Test
    fun `the feed pages through timestamp ties without duplicates`() = runBlocking<Unit> {
        val clocked = CommunityService(store.transactions, store, java.time.Clock.fixed(Instant.EPOCH, java.time.ZoneOffset.UTC))
        val created = List(3) { index -> clocked.createPost(student, course, "Post $index", "Texto", emptyList()).item }
        val ordered = created.sortedByDescending { it.id.toString() }.map { it.id }
        val first = service.listPosts(student, course, null, 1)
        clocked.createPost(student, course, "Newer", "Texto", emptyList()).item.let { newer ->
            store.items[newer.id] = newer.copy(createdAt = Instant.EPOCH.plusSeconds(1))
        }
        val second = service.listPosts(student, course, requireNotNull(first.nextCursor), 1)
        val third = service.listPosts(student, course, requireNotNull(second.nextCursor), 1)
        assertEquals(ordered, listOf(first, second, third).map { it.posts.single().item.id })
        assertEquals(null, third.nextCursor)
        val last = third.posts.single().item
        val terminal = service.listPosts(student, course, com.nexora.backend.application.community.CommunityPostCursor(last.createdAt, last.id), 1)
        assertEquals(emptyList(), terminal.posts)
    }

    private fun principal() = AuthenticatedPrincipal(
        userId = UUID.randomUUID(),
        issuer = "https://auth.example.test",
        audience = "authenticated",
        expiresAt = Instant.parse("2030-01-01T00:00:00Z"),
    )
}
