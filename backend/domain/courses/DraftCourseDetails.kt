package com.nexora.backend.domain.courses

import java.util.UUID

data class DraftCourseDetails(
    val course: Course,
    val categoryId: UUID? = null,
    val topicIds: Set<UUID> = emptySet(),
    val trainerIds: Set<UUID> = emptySet(),
    val primaryTrainerId: UUID? = null,
) {
    init {
        require(primaryTrainerId == null || primaryTrainerId in trainerIds) {
            "The primary trainer must be assigned to the course"
        }
    }
}
