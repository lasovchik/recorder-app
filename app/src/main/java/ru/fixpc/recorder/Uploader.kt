package ru.fixpc.recorder

import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class Uploader(private val cacheDir: File, scope: CoroutineScope) {

    companion object {
        private const val TAG = "Uploader"
        private const val FIELD_NAME = "file"
        private const val RETRIES = 3
        private const val CONNECT_TIMEOUT_MS = 30_000
        private const val READ_TIMEOUT_MS = 120_000
        private const val BACKOFF_MS = 2_000L
        private const val RETRY_LATER_MS = 60_000L
        private const val DIR_NAME = "recordings"
    }

    private val queue = Channel<File>(Channel.UNLIMITED)
    private val pending = ConcurrentHashMap.newKeySet<String>()
    private val uploadUrl = BuildConfig.UPLOAD_URL

    init {
        if (uploadUrl.isBlank()) {
            Log.w(TAG, "Upload endpoint is not configured; recordings stay on device")
        } else {
            scope.launch(Dispatchers.IO) {
                for (file in queue) {
                    try {
                        process(file)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e(TAG, "Upload worker error", e)
                    }
                }
            }
        }
    }

    fun enqueue(file: File) {
        if (uploadUrl.isBlank() || !file.exists() || file.length() == 0L) return
        if (pending.add(file.absolutePath)) queue.trySend(file)
    }

    fun scan() {
        File(cacheDir, DIR_NAME).listFiles()
            ?.filter { it.isFile && it.name.endsWith(".m4a") }
            ?.forEach { enqueue(it) }
    }

    private suspend fun process(file: File) {
        try {
            while (currentCoroutineContext().isActive) {
                var attempt = 0
                while (attempt <= RETRIES) {
                    if (!file.exists()) return
                    if (upload(file)) {
                        Log.i(TAG, "Uploaded ${file.name}")
                        file.delete()
                        return
                    }
                    attempt++
                    if (attempt <= RETRIES) {
                        val wait = BACKOFF_MS * (1L shl (attempt - 1))
                        Log.w(TAG, "Retry $attempt/$RETRIES for ${file.name} in ${wait} ms")
                        delay(wait)
                    }
                }
                Log.w(TAG, "Upload failed, will retry later: ${file.name}")
                delay(RETRY_LATER_MS)
            }
        } finally {
            pending.remove(file.absolutePath)
        }
    }

    private fun upload(file: File): Boolean {
        val boundary = "----Recorder${UUID.randomUUID().toString().replace("-", "")}"
        val head = (
            "--$boundary\r\n" +
                "Content-Disposition: form-data; name=\"$FIELD_NAME\"; filename=\"${file.name}\"\r\n" +
                "Content-Type: audio/mp4\r\n\r\n"
            ).toByteArray(Charsets.UTF_8)
        val tail = "\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)
        val total = head.size.toLong() + file.length() + tail.size
        var connection: HttpURLConnection? = null
        return try {
            val uploadUrl = BuildConfig.UPLOAD_URL
            if (uploadUrl.isBlank()) return false
            val c = URL(uploadUrl).openConnection() as HttpURLConnection
            connection = c
            c.requestMethod = "POST"
            c.doOutput = true
            c.useCaches = false
            c.connectTimeout = CONNECT_TIMEOUT_MS
            c.readTimeout = READ_TIMEOUT_MS
            c.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            c.setRequestProperty("Accept", "*/*")
            c.setFixedLengthStreamingMode(total)
            c.outputStream.use { out ->
                out.write(head)
                FileInputStream(file).use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                    }
                }
                out.write(tail)
                out.flush()
            }
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() } ?: ""
            Log.i(TAG, "POST ${file.name} -> $code ${body.take(300)}")
            code in 200..299
        } catch (e: Exception) {
            Log.e(TAG, "Upload failed ${file.name}: ${e.message}")
            false
        } finally {
            connection?.disconnect()
        }
    }
}
