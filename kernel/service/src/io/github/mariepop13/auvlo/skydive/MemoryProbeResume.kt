package io.github.mariepop13.auvlo.skydive

import android.content.Context
import android.content.pm.ApplicationInfo
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** Only synthetic codes, never arbitrary labels, transcripts or actions. */
internal class MemoryProbeNote(private val directory: Path) {
    private val file = directory.resolve("memory-probe-note-v1.txt")
    private data class State(val note: String, val writing: Boolean)

    private fun read(): State? = runCatching {
        val bytes = Files.newInputStream(file).use { it.readNBytes(129) }
        if (bytes.size > 128) return@runCatching null
        val text = bytes.toString(Charsets.UTF_8)
        if (text == NOTE) return@runCatching State(NOTE, false)
        val parts = text.split('\n')
        if (parts.size != 2 || parts[0] !in listOf("WRITE=ON", "WRITE=OFF", "WRITE=ANNOTATIONS") || !isSafe(parts[1])) return@runCatching null
        State(parts[1], parts[0] == "WRITE=ANNOTATIONS")
    }.getOrNull()

    private fun write(state: State): Boolean = runCatching {
        val text = if (!state.writing && state.note == NOTE) NOTE
            else (if (state.writing) "WRITE=ANNOTATIONS\n" else "WRITE=OFF\n") + state.note
        Files.createDirectories(directory)
        val temp = Files.createTempFile(directory, ".memory-probe-", ".tmp")
        try {
            FileOutputStream(temp.toFile()).use { it.write(text.toByteArray(Charsets.UTF_8)); it.fd.sync() }
            Files.move(temp, file, ATOMIC_MOVE, REPLACE_EXISTING)
        } finally { Files.deleteIfExists(temp) }
        true
    }.getOrDefault(false)

    fun savedNote(): String? = synchronized(lock) { read()?.note }
    fun enabled(): Boolean = savedNote() != null
    fun writingEnabled(): Boolean = synchronized(lock) { read()?.writing == true }

    fun setEnabled(enabled: Boolean): Boolean = synchronized(lock) {
        if (enabled) read() != null || write(State(NOTE, false))
        else runCatching { Files.deleteIfExists(file); true }.getOrDefault(false)
    }

    fun setWriting(enabled: Boolean): Boolean = synchronized(lock) {
        val state = read() ?: return@synchronized false
        state.writing == enabled || write(state.copy(writing = enabled))
    }

    fun saveLabel(label: String): Boolean = synchronized(lock) {
        val state = read() ?: return@synchronized false
        if (!state.writing) return@synchronized false
        val note = fromLabel(label) ?: return@synchronized false
        state.note == note || write(state.copy(note = note))
    }

    companion object {
        const val NOTE = "Fictional checkpoint: the sample code is maple 381."
        private const val PREFIX = "Fictional checkpoint: the sample code is "
        private val labelPattern = Regex("MEMORY_PROBE_SAVE:(ORCHID|CEDAR|QUARTZ)-([0-9]{3})")
        private val annotationPattern = Regex("(?:mémoire|memoire|memory):? (orchid|cedar|quartz)[ -]([0-9]{3})[.]?", RegexOption.IGNORE_CASE)
        private val notePattern = Regex("Fictional checkpoint: the sample code is (ORCHID|CEDAR|QUARTZ)-[0-9]{3}\\.")
        private val lock = Any()

        fun fromLabel(text: String): String? {
            if (text.length > 32) return null
            val match = labelPattern.matchEntire(text) ?: annotationPattern.matchEntire(text) ?: return null
            return PREFIX + match.groupValues[1].uppercase(java.util.Locale.ROOT) + "-" + match.groupValues[2] + "."
        }
        fun isSafe(text: String) = text == NOTE || (text.length <= 64 && notePattern.matches(text))
    }
}

internal object MemoryAvailability {
    private fun devBuild(packageName: String, debuggable: Boolean): Boolean =
        packageName == "io.github.mariepop13.auvlo.debug" && debuggable

    fun devBuild(context: Context): Boolean = devBuild(context.packageName,
        context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)

    fun supported(packageName: String, debuggable: Boolean): Boolean =
        (packageName == "io.github.mariepop13.auvlo" && !debuggable) ||
            devBuild(packageName, debuggable) || MemoryProbeResume.eligible(packageName, debuggable)

    fun supported(context: Context): Boolean = supported(context.packageName,
        context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
}

internal object MemoryProbeResume {
    fun eligible(packageName: String, debuggable: Boolean) =
        packageName == "io.github.mariepop13.auvlo.memorypreview" && debuggable

    fun eligible(context: Context) = eligible(context.packageName,
        context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)

    private fun note(context: Context) = MemoryProbeNote(context.noBackupFilesDir.toPath())
    fun savedNote(context: Context) = if (eligible(context)) note(context).savedNote() else null
    fun enabled(context: Context) = savedNote(context) != null
    fun setEnabled(context: Context, enabled: Boolean) =
        eligible(context) && note(context).setEnabled(enabled)
    fun writingEnabled(context: Context) = eligible(context) && note(context).writingEnabled()
    fun setWriting(context: Context, enabled: Boolean) =
        eligible(context) && note(context).setWriting(enabled)
    fun saveLabel(context: Context, label: String) = eligible(context) && note(context).saveLabel(label)
}

/** Owned by one manually started voice session; an uncertain send is still spent. */
internal class MemoryProbeAttempt {
    private var attempted = false

    fun canSend(eligible: Boolean, active: Boolean, ready: Boolean, voice: Boolean) =
        eligible && active && ready && voice && !attempted

    fun send(eligible: Boolean, active: Boolean, ready: Boolean, voice: Boolean,
        transmit: () -> Boolean): Boolean? {
        if (!canSend(eligible, active, ready, voice)) return null
        attempted = true
        return transmit()
    }
}

/** One valid rendered fixture label per voice session; no action or raw text is saved. */
internal class MemoryProbeCapture {
    private var attempted = false

    fun capture(eligible: Boolean, active: Boolean, ready: Boolean, voice: Boolean, shown: Boolean,
        optedIn: Boolean, label: String, save: (String) -> Boolean): Boolean? {
        if (!eligible || !active || !ready || !voice || !shown || !optedIn || attempted ||
            MemoryProbeNote.fromLabel(label) == null) return null
        attempted = true
        return save(label)
    }
}
