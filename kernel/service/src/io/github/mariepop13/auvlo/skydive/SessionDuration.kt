package io.github.mariepop13.auvlo.skydive

internal object SessionDuration {
    const val KEY = "session_duration_minutes"
    val options = listOf(10, 20, 30)
    fun normalize(minutes: Int) = if (minutes in options) minutes else 10
    fun expiryDelayMs(minutes: Int) = normalize(minutes) * 60_000L
    fun warningDelayMs(minutes: Int) = expiryDelayMs(minutes) - 60_000L
}
