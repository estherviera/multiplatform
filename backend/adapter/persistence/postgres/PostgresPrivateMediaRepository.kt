package com.nexora.backend.adapter.persistence.postgres

import com.nexora.backend.application.media.MediaTarget
import com.nexora.backend.application.media.PrivateMedia
import com.nexora.backend.application.media.PrivateMediaRepository
import com.nexora.backend.application.multitenant.DomainConflictException
import com.nexora.backend.application.multitenant.ResourceNotFoundException
import com.nexora.backend.application.persistence.TransactionalSession
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.util.UUID

class PostgresPrivateMediaRepository : PrivateMediaRepository {
    override fun reserve(session: TransactionalSession, target: MediaTarget, media: PrivateMedia) {
        val result = session.connection.prepareStatement("SELECT nexora.reserve_private_media(?, ?, ?, ?, ?, ?)").use {
            it.setObject(1, media.id)
            it.bindTarget(2, target)
            it.setString(5, media.contentType)
            it.setInt(6, media.size)
            it.executeQuery().use { rows -> check(rows.next()); rows.getString(1) }
        }
        when (result) {
            "created" -> Unit
            "quota" -> throw DomainConflictException("media_quota_exceeded", "Attachment quota exceeded")
            "missing" -> throw ResourceNotFoundException("media_target_not_found", "Attachment target not found")
            else -> error("Unknown media reservation result")
        }
    }

    override fun publish(session: TransactionalSession, id: UUID): Boolean =
        session.connection.prepareStatement("SELECT nexora.publish_private_media(?)").use {
            it.setObject(1, id)
            it.executeQuery().use { rows -> rows.next() && rows.getBoolean(1) }
        }

    override fun releaseUnstored(session: TransactionalSession, id: UUID) {
        session.connection.prepareStatement("SELECT nexora.release_unstored_private_media(?)").use {
            it.setObject(1, id)
            it.execute()
        }
    }

    override fun list(session: TransactionalSession, target: MediaTarget): List<PrivateMedia> =
        session.connection.prepareStatement(
            "SELECT id, content_type, size_bytes FROM nexora.private_media WHERE scope = ? AND target_id = ? AND message_seq = ? ORDER BY created_at, id",
        ).use {
            it.bindTarget(1, target)
            it.executeQuery().use { rows -> buildList { while (rows.next()) add(rows.media()) } }
        }

    override fun findVisible(session: TransactionalSession, id: UUID): PrivateMedia? =
        session.connection.prepareStatement("SELECT id, content_type, size_bytes FROM nexora.private_media WHERE id = ?").use {
            it.setObject(1, id)
            it.executeQuery().use { rows -> if (rows.next()) rows.media() else null }
        }

    private fun PreparedStatement.bindTarget(offset: Int, target: MediaTarget) {
        setString(offset, target.scope.wireName)
        setObject(offset + 1, target.id)
        setInt(offset + 2, target.sequence)
    }

    private fun ResultSet.media() = PrivateMedia(getObject("id", UUID::class.java), getString("content_type"), getInt("size_bytes"))
}
