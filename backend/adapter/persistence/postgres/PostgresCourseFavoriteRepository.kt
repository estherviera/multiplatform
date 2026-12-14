package com.nexora.backend.adapter.persistence.postgres

import com.nexora.backend.application.favorites.CourseFavorite
import com.nexora.backend.application.favorites.CourseFavoriteRepository
import com.nexora.backend.application.persistence.TransactionalSession
import com.nexora.backend.domain.multitenant.PageRequest
import com.nexora.backend.domain.multitenant.PagedResult
import java.util.UUID

/** Course favorites (V26) through RLS as `app_runtime`; listing uses a SECURITY DEFINER projection of the course. */
class PostgresCourseFavoriteRepository : CourseFavoriteRepository {
    override fun list(session: TransactionalSession, page: PageRequest): PagedResult<CourseFavorite> {
        val window = session.rows("SELECT * FROM nexora.my_course_favorites(?, ?)", {
            setInt(1, page.limit + 1)
            setInt(2, page.offset)
        }) {
            CourseFavorite(
                courseId = it.getObject("course_id", UUID::class.java),
                createdAt = it.getTimestamp("created_at").toInstant(),
                companyId = it.getObject("company_id", UUID::class.java),
                companyName = it.getString("company_name"),
                title = it.getString("title"),
                available = it.getBoolean("available"),
            )
        }
        return PagedResult(window.take(page.limit), page.limit, page.offset, window.size > page.limit)
    }

    override fun add(session: TransactionalSession, courseId: UUID): CourseFavorite? {
        val allowed = session.rows("SELECT nexora.can_favorite_course(?)", { setObject(1, courseId) }) { it.getBoolean(1) }.single()
        if (!allowed) return null
        translating {
            session.connection.prepareStatement(
                "INSERT INTO nexora.course_favorites (course_id) VALUES (?) ON CONFLICT (user_id, course_id) DO NOTHING",
            ).use { statement ->
                statement.setObject(1, courseId)
                statement.executeUpdate()
            }
        }
        return session.rows("SELECT course_id, created_at FROM nexora.course_favorites WHERE course_id = ? AND user_id = ?", {
            setObject(1, courseId)
            setObject(2, session.principal!!.userId)
        }) { CourseFavorite(it.getObject("course_id", UUID::class.java), it.getTimestamp("created_at").toInstant()) }.single()
    }

    override fun remove(session: TransactionalSession, courseId: UUID) {
        session.connection.prepareStatement("DELETE FROM nexora.course_favorites WHERE course_id = ? AND user_id = ?").use { statement ->
            statement.setObject(1, courseId)
            statement.setObject(2, session.principal!!.userId)
            statement.executeUpdate()
        }
    }
}
