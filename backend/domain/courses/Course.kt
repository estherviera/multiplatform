package com.nexora.backend.domain.courses

import java.util.Currency
import java.util.UUID

enum class CourseStatus {
    DRAFT,
    PUBLISHED,
    ARCHIVED,
}

enum class CourseVisibility {
    PUBLIC,
    UNLISTED,
    PRIVATE,
}

data class Course(
    val id: UUID,
    val companyId: UUID,
    val title: String,
    val status: CourseStatus = CourseStatus.DRAFT,
    val visibility: CourseVisibility = CourseVisibility.PRIVATE,
    val priceMinor: Long = 0,
    val currency: Currency = Currency.getInstance("EUR"),
) {
    init {
        require(priceMinor >= 0) { "Price cannot be negative" }
        require(title.isNotBlank() && title == title.trim()) {
            "Course title must be non-blank and trimmed"
        }
    }
}
