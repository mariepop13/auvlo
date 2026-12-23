package io.github.mariepop13.auvlo.memory

import org.json.JSONArray
import org.json.JSONObject
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.UUID

/** Debug-only, fixture-only local prototype. No service or action interfaces. */
internal class TaskMemoryPrototype(private val directory: Path, fixtureAccount: String) {
    init { require(fixtureAccount.startsWith("fixture_") && ID.matches(fixtureAccount)) }
    private val path = directory.resolve("$fixtureAccount.json")

    enum class Status { ACTIVE, COMPLETED }
    data class Task(val id: String, val status: Status)
    data class VirtualFile(val id: String, val taskId: String, val name: String)
    data class HistoryItem(val id: String, val fileId: String, val body: String)
    data class Change<T>(val upsert: List<T> = emptyList(), val delete: List<String> = emptyList())
    data class Version(val epoch: String, val revision: Long)
    data class Update(val base: Version, val id: String, val tasks: Change<Task> = Change(),
        val files: Change<VirtualFile> = Change(), val items: Change<HistoryItem> = Change())
    data class Snapshot(val version: Version, val tasks: List<Task>, val files: List<VirtualFile>)
    enum class Result { SAVED, REPEATED, REJECTED }
    private data class State(val enabled: Boolean = false,
        val version: Version = Version(UUID.randomUUID().toString(), 0),
        val tasks: List<Task> = emptyList(), val files: List<VirtualFile> = emptyList(),
        val items: List<HistoryItem> = emptyList(), val ids: List<String> = emptyList(),
        val last: String? = null)

    fun configure(enabled: Boolean) = synchronized(lock) {
        val previous = read() ?: State()
        if (previous.enabled != enabled || Files.notExists(path)) {
            write(previous.copy(enabled = enabled, version = Version(UUID.randomUUID().toString(), 0),
                ids = emptyList(), last = null))
        }
    }
    fun clear() = synchronized(lock) { write(State(enabled = read()?.enabled == true)) }
    fun snapshot(): Snapshot? = synchronized(lock) {
        read()?.takeIf(State::enabled)?.let { Snapshot(it.version, it.tasks, it.files) }
    }
    fun history(version: Version, fileId: String, offset: Int, limit: Int): List<HistoryItem>? = synchronized(lock) {
        val state = read() ?: return null
        if (!state.enabled || state.version != version || offset !in 0..CAP || limit !in 1..PAGE_CAP ||
            state.files.none { it.id == fileId }) return null
        state.items.filter { it.fileId == fileId }.sortedBy { it.id }.drop(offset).take(limit)
    }
    fun update(update: Update): Result = synchronized(lock) {
        val state = read() ?: return Result.REJECTED
        if (!state.enabled || !ID.matches(update.id) || update.base.epoch != state.version.epoch ||
            update.base.revision !in 0L until Long.MAX_VALUE || !valid(update.tasks, Task::id) ||
            !valid(update.files, VirtualFile::id) || !valid(update.items, HistoryItem::id) ||
            update.files.upsert.any { !ID.matches(it.taskId) || it.name.isBlank() || it.name.length > 80 } ||
            update.items.upsert.any { !ID.matches(it.fileId) || it.body.isBlank() || it.body.length > 256 }) {
            return Result.REJECTED
        }
        val encoded = encodeUpdate(update).toString()
        if (encoded.toByteArray(Charsets.UTF_8).size > MAX_UPDATE) return Result.REJECTED
        if (update.id in state.ids) return if (state.ids.lastOrNull() == update.id && state.last == encoded) {
            Result.REPEATED
        } else Result.REJECTED
        if (state.version != update.base) return Result.REJECTED
        val next = state.copy(version = update.base.copy(revision = update.base.revision + 1),
            tasks = apply(state.tasks, update.tasks, Task::id), files = apply(state.files, update.files, VirtualFile::id),
            items = apply(state.items, update.items, HistoryItem::id), ids = (state.ids + update.id).takeLast(CAP),
            last = encoded)
        if (!validState(next) || encode(next).toByteArray(Charsets.UTF_8).size > MAX_STATE) return Result.REJECTED
        write(next)
        Result.SAVED
    }

    private fun <T> valid(change: Change<T>, key: (T) -> String): Boolean {
        if (change.upsert.size > CAP || change.delete.size > CAP) return false
        val keys = change.upsert.map(key) + change.delete
        return keys.all(ID::matches) && keys.size == keys.toSet().size
    }
    private fun <T> apply(before: List<T>, change: Change<T>, key: (T) -> String): List<T> {
        val map = before.associateBy(key).toMutableMap()
        change.delete.forEach { map.remove(it) }
        change.upsert.forEach { map[key(it)] = it }
        return map.values.sortedBy(key)
    }
    private fun validState(s: State): Boolean = s.version.revision >= 0 && ID.matches(s.version.epoch) &&
        valid(Change(s.tasks), Task::id) && valid(Change(s.files), VirtualFile::id) &&
        valid(Change(s.items), HistoryItem::id) && s.ids.size <= CAP && s.ids.all(ID::matches) &&
        s.ids.distinct() == s.ids && (s.ids.isEmpty() == (s.last == null)) &&
        s.files.all { f -> f.name.isNotBlank() && f.name.length <= 80 && s.tasks.any { it.id == f.taskId } } &&
        s.items.all { i -> i.body.isNotBlank() && i.body.length <= 256 && s.files.any { it.id == i.fileId } }

    private fun task(t: Task) = JSONObject().put("id", t.id).put("status", t.status.name)
    private fun file(f: VirtualFile) = JSONObject().put("id", f.id).put("task", f.taskId).put("name", f.name)
    private fun item(i: HistoryItem) = JSONObject().put("id", i.id).put("file", i.fileId).put("body", i.body)
    private fun <T> array(list: List<T>, encode: (T) -> JSONObject) = JSONArray(list.map(encode))
    private fun <T> change(c: Change<T>, encode: (T) -> JSONObject) =
        JSONObject().put("upsert", array(c.upsert, encode)).put("delete", JSONArray(c.delete))
    private fun encodeUpdate(u: Update) = JSONObject().put("id", u.id).put("epoch", u.base.epoch)
        .put("revision", u.base.revision).put("tasks", change(u.tasks, ::task)).put("files", change(u.files, ::file))
        .put("items", change(u.items, ::item))
    private fun encode(s: State): String = JSONObject().put("schema", 1).put("enabled", s.enabled)
        .put("epoch", s.version.epoch).put("revision", s.version.revision).put("tasks", array(s.tasks, ::task))
        .put("files", array(s.files, ::file)).put("items", array(s.items, ::item)).put("ids", JSONArray(s.ids))
        .put("last", s.last ?: JSONObject.NULL).toString()
    private fun <T> decode(a: JSONArray, decode: (JSONObject) -> T): List<T> {
        require(a.length() <= CAP)
        return List(a.length()) { decode(a.getJSONObject(it)) }
    }
    private fun read(): State? {
        if (Files.notExists(path)) return State()
        return try {
            val bytes = Files.newInputStream(path).use { it.readNBytes(MAX_STATE + 1) }
            require(bytes.size <= MAX_STATE)
            val j = JSONObject(bytes.toString(Charsets.UTF_8))
            require(j.getInt("schema") == 1)
            val ids = j.getJSONArray("ids")
            require(ids.length() <= CAP)
            val s = State(j.getBoolean("enabled"), Version(j.getString("epoch"), j.getLong("revision")),
                decode(j.getJSONArray("tasks")) { Task(it.getString("id"), Status.valueOf(it.getString("status"))) },
                decode(j.getJSONArray("files")) { VirtualFile(it.getString("id"), it.getString("task"), it.getString("name")) },
                decode(j.getJSONArray("items")) { HistoryItem(it.getString("id"), it.getString("file"), it.getString("body")) },
                List(ids.length()) { ids.getString(it) }, if (j.isNull("last")) null else j.getString("last"))
            require(validState(s))
            s
        } catch (_: Exception) { null }
    }
    private fun write(s: State) {
        val bytes = encode(s).toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_STATE)
        Files.createDirectories(directory)
        val temp = Files.createTempFile(directory, ".task-memory-", ".tmp")
        try {
            FileOutputStream(temp.toFile()).use { it.write(bytes); it.fd.sync() }
            Files.move(temp, path, ATOMIC_MOVE, REPLACE_EXISTING)
        } finally { Files.deleteIfExists(temp) }
    }
    private companion object {
        val ID = Regex("[A-Za-z0-9_-]{1,64}")
        val lock = Any()
        const val CAP = 32
        const val PAGE_CAP = 8
        const val MAX_UPDATE = 8192
        const val MAX_STATE = 32768
    }
}
