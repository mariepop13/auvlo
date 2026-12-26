package io.github.mariepop13.auvlo.localimage

import android.content.ContentResolver
import android.net.Uri
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal const val MODEL_NAME = "gemma-4-E2B-it.litertlm"
private const val MODEL_BYTES = 2_481_831_936L
private const val MODEL_SHA = "3bbd6af6e175fec302cf1a0ebbbf13a0dd15a446215e20abec980042d9f27415"

internal suspend fun importVerifiedModel(resolver: ContentResolver, source: Uri, target: File) {
    val staged = File.createTempFile("gemma-import-", ".partial", target.parentFile)
    try {
        val hash = MessageDigest.getInstance("SHA-256")
        var written = 0L
        checkNotNull(resolver.openInputStream(source)).use { input ->
            staged.outputStream().use { output ->
                val buffer = ByteArray(256 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    written += count
                    require(written <= MODEL_BYTES)
                    hash.update(buffer, 0, count)
                    output.write(buffer, 0, count)
                }
                output.fd.sync()
            }
        }
        require(written == MODEL_BYTES)
        require(hash.digest().joinToString("") { "%02x".format(it) } == MODEL_SHA)
        currentCoroutineContext().ensureActive()
        Files.move(staged.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING)
    } finally {
        staged.delete()
    }
}
