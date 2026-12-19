package com.nova.agent.core

/** Runs cleanup code whose failure doesn't matter (releasing audio, closing pipes, etc.). */
inline fun quietly(block: () -> Unit) {
    try {
        block()
    } catch (_: Exception) {
        // Best-effort cleanup: nothing useful to do if it fails.
    }
}
