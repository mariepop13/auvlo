package io.github.mariepop13.auvlo.skydive

/** Main-thread gate. A new display event restarts the settling interval. */
internal class DisplayTransition {
    enum class State { WAIT, READY, STOP }

    private var changedAt: Long? = null
    val pending get() = changedAt != null

    fun begin(now: Long) {
        changedAt = now
    }

    fun check(now: Long, interactive: Boolean, locked: Boolean, projectionActive: Boolean): State {
        if (!interactive || locked || !projectionActive) return State.STOP
        val last = changedAt ?: return State.READY
        if (now - last < STABLE_MS) return State.WAIT
        changedAt = null
        return State.READY
    }

    companion object {
        const val STABLE_MS = 250L
    }
}
