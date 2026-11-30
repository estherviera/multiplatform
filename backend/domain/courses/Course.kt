package com.nexora.backend.domain.courses

import java.util.UUID

enum class CourseStatus {
    DRAFT,
}

data class Course(
    val id: UUID,
    val companyId: UUID,
    val title: String,
    val status: CourseStatus = CourseStatus.DRAFT,
) {
    init {
        require(title.isNotBlank() && title == title.trim()) {
            "Course title must be non-blank and trimmed"
        }
    }
}
