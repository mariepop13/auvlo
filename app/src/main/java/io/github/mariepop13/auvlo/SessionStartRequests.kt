package io.github.mariepop13.auvlo

import android.os.SystemClock
import java.util.UUID

/** A process-local authorization for one reviewed Android capture and service start. */
internal class SessionStartRequests(
    private val now: () -> Long,
    private val newId: () -> String,
) {
    enum class Source { HOME, WIDGET, TILE }
    enum class Step { REVIEW, CONTROLS, MICROPHONE, PROJECTION, HANDOFF, ACTIVE }

    data class Request(val id: String, val source: Source, val expiresAt: Long)
    private data class Current(val request: Request, val step: Step, val expiresAt: Long)
    private var current: Current? = null

    @Synchronized
    fun begin(source: Source): Request? {
        if (pending() != null) return null
        val expiresAt = now() + REQUEST_MS
        return Request(newId(), source, expiresAt).also { current = Current(it, Step.REVIEW, expiresAt) }
    }

    @Synchronized
    fun isAt(id: String?, step: Step): Boolean =
        pending()?.let { it.request.id == id && it.step == step } == true

    @Synchronized
    fun advance(id: String?, from: Step, to: Step): Boolean {
        val request = pending() ?: return false
        if (request.request.id != id || request.step != from) return false
        val allowed = when (from) {
            Step.REVIEW -> to == Step.CONTROLS
            Step.CONTROLS -> to == Step.MICROPHONE || to == Step.PROJECTION
            Step.MICROPHONE -> to == Step.PROJECTION
            Step.PROJECTION -> to == Step.HANDOFF
            Step.HANDOFF -> to == Step.ACTIVE
            Step.ACTIVE -> false
        }
        if (!allowed) return false
        current = request.copy(step = to, expiresAt = if (to == Step.HANDOFF) now() + HANDOFF_MS else request.expiresAt)
        return true
    }

    @Synchronized
    fun claim(id: String?): Request? =
        if (advance(id, Step.HANDOFF, Step.ACTIVE)) current?.request else null

    @Synchronized
    fun cancel(id: String?) {
        val request = pending() ?: return
        if (request.request.id == id && request.step != Step.ACTIVE) current = null
    }

    @Synchronized
    fun finish(id: String?) {
        if (isAt(id, Step.ACTIVE)) current = null
    }

    private fun pending(): Current? {
        val request = current ?: return null
        if (request.step != Step.ACTIVE && now() >= request.expiresAt) {
            current = null
            return null
        }
        return request
    }

    companion object {
        const val EXTRA_REQUEST = "auvlo.session_start_request"
        const val REQUEST_MS = 120_000L
        const val HANDOFF_MS = 10_000L
    }
}

internal val sessionStartRequests = SessionStartRequests(SystemClock::elapsedRealtime) { UUID.randomUUID().toString() }
