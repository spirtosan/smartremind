package com.smartremind.engine

import kotlinx.serialization.Serializable

@Serializable
enum class RecurrenceAnchor {
    CALENDAR,
    COMPLETION
}
