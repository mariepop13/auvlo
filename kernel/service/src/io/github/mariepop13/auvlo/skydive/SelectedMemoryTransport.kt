package io.github.mariepop13.auvlo.skydive

import android.os.SystemClock
import java.util.UUID

/** No selected content, disk state, or credentials enter the start Intent. */
internal object SelectedMemoryBroker {
    const val EXTRA_REQUIRED = "io.github.mariepop13.auvlo.selected_memory_required"
    const val EXTRA_NONCE = "io.github.mariepop13.auvlo.selected_memory_nonce"
    private data class Armed(val nonce: String, val request: MultiNoteContextSelector.Request, val deadline: Long)
    private var armed: Armed? = null

    @Synchronized fun arm(request: MultiNoteContextSelector.Request): String? {
        if (request.scope.space != MultiNoteStore.GENERAL) return null
        val nonce = UUID.randomUUID().toString()
        armed = Armed(nonce, request.copy(noteIds = request.noteIds.toList(), taskIds = request.taskIds.toList()),
            SystemClock.elapsedRealtime() + 15_000L)
        return nonce
    }

    @Synchronized fun discard(nonce: String) {
        if (armed?.nonce == nonce) armed = null
    }

    @Synchronized fun claim(nonce: String?): MultiNoteContextSelector.Request? {
        val value = armed?.takeIf { it.nonce == nonce } ?: return null
        armed = null
        return value.request.takeIf { SystemClock.elapsedRealtime() <= value.deadline }
    }
}

internal class SelectedMemoryTransport<T : Any>(val nonce: String, private val item: T) {
    private enum class Stage { FRESH, ENQUEUED, CONSUMED, CLOSED }
    private var stage = Stage.FRESH

    @Synchronized fun enqueue(validate: (T) -> Boolean): Boolean {
        if (stage != Stage.FRESH) return false
        stage = if (validate(item)) Stage.ENQUEUED else Stage.CLOSED
        return stage == Stage.ENQUEUED
    }

    @Synchronized fun consume(token: String, resolve: (T) -> String?): String? {
        if (stage != Stage.ENQUEUED || token != nonce) return null
        stage = Stage.CONSUMED
        return resolve(item)
    }

    @Synchronized fun send(token: String, checkedEnqueue: (T) -> Boolean): Boolean {
        if (stage != Stage.CONSUMED || token != nonce) return false
        stage = Stage.CLOSED
        return checkedEnqueue(item)
    }

    @Synchronized fun close() { stage = Stage.CLOSED }
}
