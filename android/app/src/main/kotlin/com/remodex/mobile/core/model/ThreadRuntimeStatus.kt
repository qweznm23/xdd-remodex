package com.remodex.mobile.core.model

/** Live server state. Missing/unknown status and notLoaded are not evidence of completion. */
enum class ThreadRuntimeStatus {
    Active, Idle, SystemError, NotLoaded;

    companion object {
        // Only an active executor can be blocked. History and asynchronous
        // prompts may both contain unanswered questions without stopping work.
        fun waitingForAnswer(value: JSONValue?): Boolean =
            decode(value) == Active && value?.objectValue?.get("activeFlags")?.arrayValue
                ?.any { it.stringValue == "waitingOnUserInput" } == true

        fun decode(value: JSONValue?): ThreadRuntimeStatus? = when (value?.objectValue?.get("type")?.stringValue) {
            "active" -> Active
            "idle" -> Idle
            "systemError" -> SystemError
            "notLoaded" -> NotLoaded
            else -> null
        }
    }
}
