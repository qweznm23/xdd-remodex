package com.remodex.mobile.core.model

data class CommandExecutionDetails(
    var fullCommand: String,
    var cwd: String? = null,
    var exitCode: Int? = null,
    var durationMs: Int? = null,
    var outputTail: String = "",
) {
    fun appendOutput(chunk: String) {
        outputTail += chunk
        trimOutputTail()
    }

    fun trimOutputTail() {
        // A command can also return an entire minified document on one line.
        if (outputTail.length > MAX_OUTPUT_CHARS) outputTail = "…" + outputTail.takeLast(MAX_OUTPUT_CHARS - 1)
        val lines = outputTail.split("\n")
        if (lines.size > MAX_OUTPUT_LINES) {
            outputTail = lines.takeLast(MAX_OUTPUT_LINES).joinToString("\n")
        }
    }

    companion object {
        const val MAX_OUTPUT_LINES = 30
        const val MAX_OUTPUT_CHARS = 16384
    }
}
