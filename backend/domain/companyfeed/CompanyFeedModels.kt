package com.nexora.backend.domain.companyfeed

import com.nexora.backend.domain.community.ItemKind
import com.nexora.backend.domain.community.ItemStatus
import com.nexora.backend.domain.community.ReportReason
import com.nexora.backend.domain.community.ReportStatus
import java.time.Instant
import java.util.UUID

/**
 * A post or comment on a company wall. Comments hang directly from a post (one level only).
 * A removed item keeps its text for moderation evidence, but clients never receive it.
 */
data class CompanyFeedItem(
    val id: UUID,
    val companyId: UUID,
    val kind: ItemKind,
    val parentId: UUID?,
    val authorId: UUID,
    val title: String?,
    val body: String,
    val links: List<String>,
    val status: ItemStatus,
    val createdAt: Instant,
    val removedBy: UUID? = null,
    val removedAt: Instant? = null,
)

data class CompanyFeedReport(
    val id: UUID,
    val itemId: UUID,
    val companyId: UUID,
    val reporterId: UUID,
    val reason: ReportReason,
    val details: String?,
    val status: ReportStatus,
    val createdAt: Instant,
    val resolvedBy: UUID? = null,
    val resolvedAt: Instant? = null,
)
