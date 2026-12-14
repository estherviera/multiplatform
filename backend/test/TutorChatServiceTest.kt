package com.nexora.backend

import com.nexora.backend.application.chat.TutorChatService
import com.nexora.backend.application.multitenant.DomainConflictException
import com.nexora.backend.application.multitenant.DomainValidationException
import com.nexora.backend.application.multitenant.ResourceNotFoundException
import com.nexora.backend.domain.auth.AuthenticatedPrincipal
import com.nexora.backend.domain.courses.CourseStatus
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TutorChatServiceTest {
    private val course = UUID.randomUUID()
    private val primary = principal()
    private val assistant = principal()
    private val student = principal()
    private val classmate = principal()
    private val outsider = principal()
    private val store = InMemoryChatStore().apply {
        courses[course] = InMemoryChatStore.CourseState(CourseStatus.PUBLISHED, primary.userId)
        tutors += course to primary.userId
        tutors += course to assistant.userId
        enrollments += InMemoryChatStore.EnrollmentState(UUID.randomUUID(), course, student.userId)
        enrollments += InMemoryChatStore.EnrollmentState(UUID.randomUUID(), course, classmate.userId)
    }
    private val service = TutorChatService(store.transactions, store)

    @Test
    fun `the student opens a conversation with the primary trainer by default and reopening returns the same one`() = runBlocking<Unit> {
        val first = service.openConversation(student, course, null)
        assertTrue(first.created)
        assertEquals(primary.userId, first.conversation.tutorId)
        assertEquals(student.userId, first.conversation.studentId)

        val again = service.openConversation(student, course, primary.userId)
        assertFalse(again.created)
        assertEquals(first.conversation.id, again.conversation.id)

        val other = service.openConversation(student, course, assistant.userId)
        assertTrue(other.created)
        assertEquals(2, service.listConversations(student).size)
    }

    @Test
    fun `a course published without a primary trainer has no default tutor but allows choosing an assigned one`() = runBlocking<Unit> {
        store.courses.getValue(course).primaryTutor = null

        val error = assertFailsWith<DomainConflictException> { service.openConversation(student, course, null) }
        assertEquals("tutor_not_available", error.code)
        assertTrue(store.conversations.isEmpty())

        val chosen = service.openConversation(student, course, assistant.userId)
        assertTrue(chosen.created)
        assertEquals(assistant.userId, chosen.conversation.tutorId)
    }

    @Test
    fun `only enrolled students open conversations and only with active trainers of the course`() = runBlocking<Unit> {
        assertFailsWith<ResourceNotFoundException> { service.openConversation(outsider, course, null) }
        assertFailsWith<DomainConflictException> { service.openConversation(student, course, classmate.userId) }
        assertFailsWith<DomainConflictException> { service.openConversation(student, course, student.userId) }
        assertFailsWith<DomainConflictException> { service.openConversation(student, course, UUID.randomUUID()) }
        store.courses.getValue(course).primaryTutor = null
        assertFailsWith<DomainConflictException> { service.openConversation(student, course, null) }
        assertTrue(store.conversations.isEmpty())
    }

    @Test
    fun `messages are numbered, validated and visible only to the two participants`() = runBlocking<Unit> {
        val conversation = service.openConversation(student, course, null).conversation
        val first = service.send(student, conversation.id, " Hola, tengo una duda ")
        val second = service.send(primary, conversation.id, "Dime")
        assertEquals(listOf(1, 2), listOf(first.seq, second.seq))
        assertEquals("Hola, tengo una duda", first.body)

        assertFailsWith<DomainValidationException> { service.send(student, conversation.id, "   ") }
        assertFailsWith<DomainValidationException> { service.send(student, conversation.id, "x".repeat(4_001)) }

        assertFailsWith<ResourceNotFoundException> { service.send(classmate, conversation.id, "intruso") }
        assertFailsWith<ResourceNotFoundException> { service.messages(assistant, conversation.id, 0, 50) }
        assertFailsWith<ResourceNotFoundException> { service.messages(outsider, conversation.id, 0, 50) }
        assertEquals(2, store.messages.size)
    }

    @Test
    fun `clients poll with an after cursor and the page size is bounded`() = runBlocking<Unit> {
        val conversation = service.openConversation(student, course, null).conversation
        repeat(5) { service.send(student, conversation.id, "m$it") }

        assertEquals(listOf(3, 4), service.messages(primary, conversation.id, 2, 2).messages.map { it.seq })
        assertTrue(service.messages(primary, conversation.id, 5, 50).messages.isEmpty())
        assertFailsWith<DomainValidationException> { service.messages(primary, conversation.id, -1, 50) }
        assertFailsWith<DomainValidationException> { service.messages(primary, conversation.id, 0, 1_000) }
    }

    @Test
    fun `unread counters follow the read marker, which only moves forward and never past the last message`() = runBlocking<Unit> {
        val conversation = service.openConversation(student, course, null).conversation
        repeat(3) { service.send(student, conversation.id, "m$it") }
        service.send(primary, conversation.id, "respuesta")

        assertEquals(3, service.listConversations(primary).single().unread)
        assertEquals(1, service.listConversations(student).single().unread)
        assertEquals("tutor", if (service.listConversations(primary).single().callerIsStudent) "student" else "tutor")

        service.markRead(primary, conversation.id, 2)
        assertEquals(1, service.listConversations(primary).single().unread)
        service.markRead(primary, conversation.id, 1)
        assertEquals(1, service.listConversations(primary).single().unread)
        service.markRead(primary, conversation.id, 99)
        assertEquals(0, service.listConversations(primary).single().unread)
        assertEquals(4, service.listConversations(primary).single().lastSeq)
    }

    @Test
    fun `an unassigned tutor loses access at once, while the student keeps the history but cannot write`() = runBlocking<Unit> {
        val conversation = service.openConversation(student, course, assistant.userId).conversation
        service.send(student, conversation.id, "Hola")
        store.tutors -= course to assistant.userId

        assertFailsWith<ResourceNotFoundException> { service.messages(assistant, conversation.id, 0, 50) }
        assertFailsWith<ResourceNotFoundException> { service.send(assistant, conversation.id, "sigo aquí") }
        assertTrue(service.listConversations(assistant).isEmpty())

        val page = service.messages(student, conversation.id, 0, 50)
        assertEquals(1, page.messages.size)
        assertFalse(page.access.canWrite)
        assertFailsWith<DomainConflictException> { service.send(student, conversation.id, "¿hay alguien?") }
    }

    @Test
    fun `an archived course or a suspended company makes conversations read only for everyone`() = runBlocking<Unit> {
        val conversation = service.openConversation(student, course, null).conversation
        service.send(student, conversation.id, "Hola")

        store.courses.getValue(course).status = CourseStatus.ARCHIVED
        assertFailsWith<DomainConflictException> { service.send(primary, conversation.id, "respuesta") }
        assertFailsWith<DomainConflictException> { service.openConversation(classmate, course, null) }
        assertFalse(service.messages(student, conversation.id, 0, 50).access.canWrite)

        store.courses.getValue(course).status = CourseStatus.PUBLISHED
        store.courses.getValue(course).companyActive = false
        assertFailsWith<DomainConflictException> { service.send(student, conversation.id, "otra") }
        assertEquals(1, store.messages.size)
    }

    private fun principal() = AuthenticatedPrincipal(
        userId = UUID.randomUUID(),
        issuer = "https://auth.example.test",
        audience = "authenticated",
        expiresAt = Instant.parse("2030-01-01T00:00:00Z"),
    )
}
