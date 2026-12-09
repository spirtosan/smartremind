package com.smartremind.engine

import kotlinx.serialization.Serializable

@Serializable
enum class CompletionAction {
    DONE,
    SKIPPED
}
