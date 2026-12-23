package io.github.mariepop13.auvlo.skydive

/** Visual timing only; never used to authorize or schedule input. */
internal class DiscreetCursorIdle(private val enabled: Boolean) {
    companion object {
        const val IDLE_MS = 1500L
        const val PREF_KEY = "discreet_cursor"
    }

    private var idleAt: Long? = null

    fun activity(nowMs: Long, durationMs: Long = 0) {
        if (!enabled) return
        val next = nowMs + durationMs.coerceAtLeast(0) + IDLE_MS
        idleAt = maxOf(idleAt ?: next, next)
    }

    fun reset() { idleAt = null }

    fun remainingMs(nowMs: Long): Long? = idleAt?.let { (it - nowMs).coerceAtLeast(0) }
}
