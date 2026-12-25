package io.github.mariepop13.auvlo.skydive

import android.content.Context
import io.github.mariepop13.auvlo.ChatLogin
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

internal object TaskMemoryAccess {
    const val EXTRA_DEVICE_CONTROLS = "io.github.mariepop13.auvlo.device_controls_for_session"
    const val EXTRA_REVIEWED_ORIGINAL = "io.github.mariepop13.auvlo.reviewed_original_memory"

    fun shouldReadOriginal(reviewed: Boolean, voice: Boolean, suppressed: Boolean,
        requestedOtherMemory: Boolean): Boolean = reviewed && voice && !suppressed && !requestedOtherMemory

    data class Handle(val scope: String, val store: TaskCardStore)
    fun directory(context: Context): Path =
        context.noBackupFilesDir.toPath().resolve("auvlo-task-card-v1")

    fun handle(context: Context): Handle? {
        if (!MemoryAvailability.supported(context)) return null
        val scope = ChatLogin(context).taskMemoryScope() ?: return null
        return Handle(scope, TaskCardStore(directory(context), scope))
    }

    fun erase(context: Context): Boolean {
        if (!MemoryAvailability.supported(context)) return true
        return runCatching {
            val dir = directory(context)
            val erased = TaskCardStore.eraseAll(dir)
            if (Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
                Files.newDirectoryStream(dir, ".task-card-*.tmp").use { entries ->
                    entries.forEach { p ->
                        if (Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) Files.deleteIfExists(p)
                    }
                }
            }
            erased
        }.getOrDefault(false)
    }
}

/** Main-thread gate owned by one explicitly started session. A receipt alone never authorizes actions. */
internal class TaskMemorySession(enabled: Boolean, controlsRequested: Boolean = false,
    private val controlsAllowed: Boolean = true) {
    private var pendingApproval = enabled && controlsRequested
    var controlsLocked = enabled || !controlsAllowed
        private set
    private var receipt = false
    private var captureAllowed = enabled
    private var count = 0
    private var lastAttempt: Long? = null

    val canUnlock get() = controlsAllowed && controlsLocked && receipt
    /** Consume the Start decision once, including on a negative receipt. */
    fun acknowledge(received: Boolean): Boolean {
        val approved = pendingApproval
        pendingApproval = false
        if (controlsLocked) receipt = received
        return approved && canUnlock
    }

    fun unlock(): Boolean {
        if (!canUnlock) return false
        controlsLocked = false
        return true
    }
    fun mayDispatch(method: String) = !controlsLocked || method == "skydive_label" || method == "skydive_ink"
    fun revokeCapture() { captureAllowed = false }
    fun capture(text: String, shown: Boolean, state: TaskCardState?, now: Long, save: (String) -> Boolean): Boolean? {
        if (!captureAllowed || !shown || state?.mode != TaskCardMode.ENABLED || count >= 8) return null
        val card = TaskCardStore.parseAnnotation(text) ?: return null
        if (state.card == card || lastAttempt?.let { now - it < 5_000 } == true) return null
        count++
        lastAttempt = now
        return save(text)
    }
}
