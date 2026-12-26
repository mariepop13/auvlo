package io.github.mariepop13.auvlo.localimage

import android.util.Base64
import android.os.SystemClock
import android.os.ParcelFileDescriptor
import android.system.Os
import android.util.Log
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal const val ENGINE_IDLE_MS = 15_000L
private const val MAX_ENGINE_AGE_MS = 60_000L

internal class NativeLocalImage : AutoCloseable {
    private var engine = 0L
    private var modelIdentity: ModelIdentity? = null
    private var openedAt = 0L
    private var finishedAt = 0L

    fun analyze(model: ParcelFileDescriptor, prompt: String, image: ByteArray, profile: Boolean): Inference {
        val stat = Os.fstat(model.fileDescriptor)
        val identity = ModelIdentity(stat.st_dev, stat.st_ino, stat.st_size, stat.st_mtime, stat.st_ctime)
        val startedAt = SystemClock.elapsedRealtime()
        val reused = engine != 0L && modelIdentity == identity &&
            startedAt - openedAt < MAX_ENGINE_AGE_MS && startedAt - finishedAt < ENGINE_IDLE_MS
        val timing = if (profile) LongArray(5) else null
        try {
            if (!reused) {
                close()
                engine = openEngineNative(model.fd, timing)
                check(engine != 0L)
                openedAt = SystemClock.elapsedRealtime()
                modelIdentity = identity
            }
            val response = generate(prompt, image, timing, reused)
            finishedAt = SystemClock.elapsedRealtime()
            if (finishedAt - openedAt >= MAX_ENGINE_AGE_MS) close()
            return Inference(response, reused)
        } catch (failure: Exception) {
            close()
            if (failure is IllegalStateException) {
                throw LocalEngineUnavailable(LocalEngineFailure.fromWire(failure.message.orEmpty()))
            }
            throw failure
        }
    }

    private fun generate(prompt: String, image: ByteArray, timing: LongArray?, reused: Boolean): String {
        val workloadStarted = SystemClock.elapsedRealtime()
        val content = JSONArray()
            .put(JSONObject().put("type", "text").put("text", prompt))
            .put(JSONObject().put("type", "image").put("blob", Base64.encodeToString(image, Base64.NO_WRAP)))
        val message = JSONObject().put("role", "user").put("content", content)
        val input = message.toString()
        val preparedAt = SystemClock.elapsedRealtime()
        val json = analyzeNative(engine, input, timing).decodeToString(throwOnInvalidSequence = true)
        val result = unpackLocalImageResponse(json)
        if (timing != null) {
            Log.i("AuvloLocalTiming", "json_encode_ms=${preparedAt - workloadStarted} " +
                "engine_reused=$reused model_settings_us=${timing[0]} engine_create_us=${timing[1]} " +
                "conversation_create_us=${timing[2]} generate_us=${timing[3]} teardown_us=${timing[4]} " +
                "native_call_and_parse_ms=${SystemClock.elapsedRealtime() - preparedAt}")
        }
        return result
    }

    override fun close() {
        if (engine != 0L) closeEngineNative(engine)
        engine = 0L
        modelIdentity = null
    }

    private external fun openEngineNative(modelFd: Int, timing: LongArray?): Long
    private external fun closeEngineNative(handle: Long)
    private external fun analyzeNative(handle: Long, message: String, timing: LongArray?): ByteArray

    data class Inference(val response: String, val engineReused: Boolean)

    private data class ModelIdentity(
        val device: Long,
        val inode: Long,
        val bytes: Long,
        val modifiedAt: Long,
        val changedAt: Long,
    )

    private companion object {
        init {
            System.loadLibrary("auvlo_local_image")
        }
    }
}

internal fun unpackLocalImageResponse(json: String): String {
    return try {
        val parts = JSONObject(json).getJSONArray("content")
        buildString {
            for (index in 0 until parts.length()) {
                val part = parts.getJSONObject(index)
                if (part.getString("type") != "text") return ""
                val chunk = part.get("text") as? String ?: return ""
                if (chunk.length > 128 - length) return ""
                append(chunk)
            }
        }
    } catch (_: JSONException) {
        ""
    }
}
