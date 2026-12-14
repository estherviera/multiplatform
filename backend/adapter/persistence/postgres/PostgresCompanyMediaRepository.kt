package com.nexora.backend.adapter.persistence.postgres

import com.nexora.backend.application.companymedia.CompanyMediaAccess
import com.nexora.backend.application.companymedia.CompanyMediaRepository
import com.nexora.backend.application.companymedia.CompanyResource
import com.nexora.backend.application.companymedia.CompanyVideo
import com.nexora.backend.application.companymedia.ResourceChange
import com.nexora.backend.application.companymedia.ResourceKind
import com.nexora.backend.application.companymedia.StorageUsage
import com.nexora.backend.application.companymedia.VideoDeletion
import com.nexora.backend.application.companymedia.VideoStatus
import com.nexora.backend.application.companymedia.VideoUploadStart
import com.nexora.backend.application.persistence.TransactionalSession
import com.nexora.backend.domain.multitenant.PageRequest
import com.nexora.backend.domain.multitenant.PagedResult
import java.sql.ResultSet
import java.sql.Types
import java.util.Locale
import java.util.UUID

/**
 * Company videos and resources (V28). Reads go through RLS as `app_runtime`; every write uses a SECURITY
 * DEFINER function that re-checks the caller's role, serializes quota and upload keys, and audits.
 */
class PostgresCompanyMediaRepository : CompanyMediaRepository {
    override fun setCorrelationId(session: TransactionalSession, correlationId: String?) = session.setCorrelationId(correlationId)

    override fun access(session: TransactionalSession, companyId: UUID): CompanyMediaAccess =
        session.rows("SELECT nexora.is_active_company_member(?) AS member, nexora.can_manage_company_media(?) AS manage", {
            setObject(1, companyId)
            setObject(2, companyId)
        }) { CompanyMediaAccess(it.getBoolean("member"), it.getBoolean("manage")) }.single()

    override fun usage(session: TransactionalSession, companyId: UUID): StorageUsage? =
        session.rows("SELECT * FROM nexora.company_storage_usage(?)", { setObject(1, companyId) }) {
            StorageUsage(it.getLong("company_bytes"), it.getLong("project_bytes"))
        }.firstOrNull()

    override fun beginVideoUpload(
        session: TransactionalSession, companyId: UUID, newId: UUID, uploadKey: UUID, title: String, description: String?,
        sizeBytes: Long, leaseSeconds: Int, quotaBytes: Long,
    ): VideoUploadStart = translating {
        session.rows("SELECT * FROM nexora.begin_company_video_upload(?, ?, ?, ?, ?, ?, ?, ?)", {
            setObject(1, companyId)
            setObject(2, newId)
            setObject(3, uploadKey)
            setString(4, title)
            setString(5, description)
            setLong(6, sizeBytes)
            setInt(7, leaseSeconds)
            setLong(8, quotaBytes)
        }) {
            VideoUploadStart(
                it.getString("outcome"), it.getObject("video_id", UUID::class.java),
                it.getObject("attempt") as Int?, it.getString("previous_path"),
            )
        }.single()
    }

    override fun advanceVideoUpload(
        session: TransactionalSession, videoId: UUID, attempt: Int, status: VideoStatus, storagePath: String?,
        failureReason: String?, leaseSeconds: Int,
    ): Boolean = session.rows("SELECT nexora.advance_company_video_upload(?, ?, ?, ?, ?, ?)", {
        setObject(1, videoId)
        setInt(2, attempt)
        setString(3, status.name.lowercase(Locale.ROOT))
        setString(4, storagePath)
        setString(5, failureReason)
        setInt(6, leaseSeconds)
    }) { it.getBoolean(1) }.single()

    override fun findVideo(session: TransactionalSession, companyId: UUID, videoId: UUID): CompanyVideo? =
        session.rows("$SELECT_VIDEO WHERE company_id = ? AND id = ?", {
            setObject(1, companyId)
            setObject(2, videoId)
        }, ::video).firstOrNull()

    override fun publishedVideoPath(session: TransactionalSession, companyId: UUID, videoId: UUID): String? =
        session.rows(
            "SELECT storage_path FROM nexora.company_videos WHERE company_id = ? AND id = ? AND status = 'published'",
            {
                setObject(1, companyId)
                setObject(2, videoId)
            },
        ) { it.getString(1) }.firstOrNull()

    override fun listVideos(session: TransactionalSession, companyId: UUID, page: PageRequest): PagedResult<CompanyVideo> {
        val window = session.rows("$SELECT_VIDEO WHERE company_id = ? ORDER BY created_at DESC, id LIMIT ? OFFSET ?", {
            setObject(1, companyId)
            setInt(2, page.limit + 1)
            setInt(3, page.offset)
        }, ::video)
        return PagedResult(window.take(page.limit), page.limit, page.offset, window.size > page.limit)
    }

    override fun deleteVideo(session: TransactionalSession, companyId: UUID, videoId: UUID): VideoDeletion =
        session.rows("SELECT * FROM nexora.delete_company_video(?, ?)", {
            setObject(1, companyId)
            setObject(2, videoId)
        }) { VideoDeletion(it.getString("outcome"), it.getString("storage_path")) }.single()

    override fun createResource(
        session: TransactionalSession, companyId: UUID, id: UUID, title: String, kind: ResourceKind, url: String?,
        mediaId: UUID?, contentType: String?, sizeBytes: Int?, quotaBytes: Long,
    ): String = translating {
        session.rows("SELECT nexora.create_company_resource(?, ?, ?, ?, ?, ?, ?, ?, ?)", {
            setObject(1, companyId)
            setObject(2, id)
            setString(3, title)
            setString(4, kind.name.lowercase(Locale.ROOT))
            setString(5, url)
            setObject(6, mediaId)
            setString(7, contentType)
            if (sizeBytes == null) setNull(8, Types.INTEGER) else setInt(8, sizeBytes)
            setLong(9, quotaBytes)
        }) { it.getString(1) }.single()
    }

    override fun changeResource(
        session: TransactionalSession, companyId: UUID, id: UUID, delete: Boolean, title: String?, url: String?,
    ): ResourceChange = translating {
        session.rows("SELECT * FROM nexora.change_company_resource(?, ?, ?, ?, ?)", {
            setObject(1, companyId)
            setObject(2, id)
            setString(3, if (delete) "delete" else "update")
            setString(4, title)
            setString(5, url)
        }) { ResourceChange(it.getString("outcome"), it.getObject("media_id", UUID::class.java)) }.single()
    }

    override fun findResource(session: TransactionalSession, companyId: UUID, id: UUID): CompanyResource? =
        session.rows("$SELECT_RESOURCE WHERE company_id = ? AND id = ?", {
            setObject(1, companyId)
            setObject(2, id)
        }, ::resource).firstOrNull()

    override fun listResources(session: TransactionalSession, companyId: UUID, page: PageRequest): PagedResult<CompanyResource> {
        val window = session.rows("$SELECT_RESOURCE WHERE company_id = ? ORDER BY created_at DESC, id LIMIT ? OFFSET ?", {
            setObject(1, companyId)
            setInt(2, page.limit + 1)
            setInt(3, page.offset)
        }, ::resource)
        return PagedResult(window.take(page.limit), page.limit, page.offset, window.size > page.limit)
    }

    private fun video(rows: ResultSet) = CompanyVideo(
        id = rows.getObject("id", UUID::class.java),
        companyId = rows.getObject("company_id", UUID::class.java),
        authorId = rows.getObject("author_id", UUID::class.java),
        uploadKey = rows.getObject("upload_key", UUID::class.java),
        title = rows.getString("title"),
        description = rows.getString("description"),
        sizeBytes = rows.getLong("size_bytes"),
        status = VideoStatus.valueOf(rows.getString("status").uppercase(Locale.ROOT)),
        createdAt = rows.getTimestamp("created_at").toInstant(),
        publishedAt = rows.getTimestamp("published_at")?.toInstant(),
        failureReason = rows.getString("failure_reason"),
    )

    private fun resource(rows: ResultSet) = CompanyResource(
        id = rows.getObject("id", UUID::class.java),
        companyId = rows.getObject("company_id", UUID::class.java),
        authorId = rows.getObject("author_id", UUID::class.java),
        title = rows.getString("title"),
        kind = ResourceKind.valueOf(rows.getString("kind").uppercase(Locale.ROOT)),
        url = rows.getString("url"),
        mediaId = rows.getObject("media_id", UUID::class.java),
        contentType = rows.getString("content_type"),
        sizeBytes = rows.getObject("size_bytes") as Int?,
        createdAt = rows.getTimestamp("created_at").toInstant(),
        updatedAt = rows.getTimestamp("updated_at").toInstant(),
    )

    private companion object {
        const val SELECT_VIDEO = """
            SELECT id, company_id, author_id, upload_key, title, description, size_bytes, status, created_at,
                   published_at, failure_reason
            FROM nexora.company_videos
        """
        const val SELECT_RESOURCE = """
            SELECT id, company_id, author_id, title, kind, url, media_id, content_type, size_bytes, created_at, updated_at
            FROM nexora.company_resources
        """
    }
}
