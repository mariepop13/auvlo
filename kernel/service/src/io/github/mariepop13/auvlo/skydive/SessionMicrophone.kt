package io.github.mariepop13.auvlo.skydive

import io.github.mariepop13.auvlo.R

/** Starts with recording disabled. Connection and user actions are ordered on the main thread. */
internal class SessionMicrophone(
    private val record: (Boolean, () -> Unit) -> Unit,
    private val status: (Int) -> Unit,
    private val indicatorsChanged: () -> Unit = {}
) {
    @Volatile var muted = false
        private set
    enum class Indicator { OFF, STARTING, ACTIVE, MUTING, MUTED }
    private var connected = false
    private var recording = false
    private var requested = 0L
    private var applied = 0L

    val indicator: Indicator
        get() = when {
            !connected -> if (muted) Indicator.MUTED else Indicator.OFF
            muted && (recording || applied != requested) -> Indicator.MUTING
            muted -> Indicator.MUTED
            !recording || applied != requested -> Indicator.STARTING
            else -> Indicator.ACTIVE
        }

    fun connect() {
        if (connected) return
        connected = true
        if (muted) {
            status(R.string.microphone_muted)
            indicatorsChanged()
        } else applyMute(false)
    }

    fun mute(value: Boolean) {
        if (muted == value) return
        muted = value
        if (connected) applyMute(value)
        else {
            status(if (value) R.string.connecting_muted else R.string.connecting)
            indicatorsChanged()
        }
    }

    private fun applyMute(value: Boolean) {
        val request = ++requested
        indicatorsChanged()
        record(!value) {
            if (request > applied) {
                applied = request
                recording = !value
                if (request == requested)
                    status(if (value) R.string.microphone_muted else R.string.listening)
                indicatorsChanged()
            }
        }
    }
}
