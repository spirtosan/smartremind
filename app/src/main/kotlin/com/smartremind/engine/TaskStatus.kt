package com.smartremind.engine

import kotlinx.serialization.Serializable

@Serializable
enum class TaskStatus {
    ACTIVE,
    DONE,
    ARCHIVED
}
