package com.archangel.assistant.llm

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Current state of the on-device LLM model file. */
sealed class LlmModelState {
    data object NotDownloaded : LlmModelState()
    data class Downloading(val downloadedBytes: Long, val totalBytes: Long) : LlmModelState()
    data object Ready : LlmModelState()
    data class Error(val message: String) : LlmModelState()
}

/**
 * Downloads the Gemma model used by [LlmEngine], and reports where it stands.
 *
 * Mirrors [com.archangel.assistant.wakeword.WakeWordModelManager]'s shape — a state
 * type plus `ensureModel(onState)`, background thread, callbacks posted to the main
 * thread — but a 2GB download forces real differences from that 40MB one:
 *
 * - **`Long` counters throughout.** `HttpURLConnection.getContentLength()` returns -1
 *   above 2GB, and `Int` byte math overflows past ~21MB (the wake-word downloader's
 *   progress silently sticks at 0% for its entire second half because of this).
 * - **Resumable.** Downloads into a `.part` file and renames on completion, so the
 *   final name existing *is* the readiness signal — no size constant to keep in sync,
 *   no partial file ever mistaken for a usable model.
 * - **Survives the CDN's signed-URL expiry.** HuggingFace redirects to a URL signed
 *   for about an hour; a slow download outlives that and starts failing mid-stream.
 *   Each retry re-requests the original URL to get a fresh signature and continues
 *   with a `Range` header.
 *
 * Together with the wake-word downloader this is the only networking in the app: both
 * run once, at setup, and nothing is ever sent anywhere.
 */
class LlmModelManager(private val context: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile private var cancelled = false

    /** Kept out of `filesDir` because the app allows backup, and a 2GB file has no
     *  business in a backup set — it is re-downloadable by definition. */
    val modelFile: File
        get() = File(context.noBackupFilesDir, MODEL_FILE_NAME)

    private val partialFile: File
        get() = File(context.noBackupFilesDir, "$MODEL_FILE_NAME.part")

    fun isModelReady(): Boolean = modelFile.exists()

    fun partialBytes(): Long = partialFile.length()

    fun freeSpaceBytes(): Long = context.noBackupFilesDir.usableSpace

    fun hasEnoughFreeSpace(): Boolean =
        freeSpaceBytes() >= (MODEL_BYTES - partialBytes()) + FREE_SPACE_HEADROOM_BYTES

    fun isOnUnmeteredNetwork(): Boolean {
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val capabilities = connectivity.getNetworkCapabilities(connectivity.activeNetwork)
        return capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
    }

    /** Deletes both the model and any partial download, reclaiming ~2GB. */
    fun deleteModel() {
        modelFile.delete()
        partialFile.delete()
    }

    /** Requests cancellation. The partial file is kept so a later call resumes. */
    fun cancel() {
        cancelled = true
    }

    fun ensureModel(onState: (LlmModelState) -> Unit) {
        if (isModelReady()) {
            onState(LlmModelState.Ready)
            return
        }

        cancelled = false
        onState(LlmModelState.Downloading(partialBytes(), MODEL_BYTES))
        Thread {
            try {
                downloadResumable { downloaded, total ->
                    mainHandler.post { onState(LlmModelState.Downloading(downloaded, total)) }
                }
                if (cancelled) {
                    mainHandler.post { onState(LlmModelState.NotDownloaded) }
                } else {
                    partialFile.renameTo(modelFile)
                    mainHandler.post { onState(LlmModelState.Ready) }
                }
            } catch (e: Exception) {
                Log.e(TAG, "download failed", e)
                // The partial file is deliberately left in place so the next attempt
                // resumes rather than re-downloading gigabytes already fetched.
                mainHandler.post { onState(LlmModelState.Error(e.message ?: "download failed")) }
            }
        }.start()
    }

    private fun downloadResumable(onProgress: (Long, Long) -> Unit) {
        var attempt = 0
        while (attempt < MAX_ATTEMPTS) {
            if (cancelled) return
            try {
                downloadOnce(onProgress)
                return
            } catch (e: IOException) {
                attempt++
                if (attempt >= MAX_ATTEMPTS) throw e
                // Most likely the signed CDN URL expired mid-transfer. Re-requesting
                // the original URL yields a fresh signature; the Range header set by
                // the next downloadOnce() picks up where this left off.
                Log.w(TAG, "transfer interrupted at ${partialBytes()} bytes, retrying ($attempt)", e)
                Thread.sleep(RETRY_DELAY_MS)
            }
        }
    }

    private fun downloadOnce(onProgress: (Long, Long) -> Unit) {
        val alreadyHave = partialBytes()
        val connection = (URL(MODEL_URL).openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            if (alreadyHave > 0) setRequestProperty("Range", "bytes=$alreadyHave-")
            connect()
        }

        try {
            // 206 means the server honoured the range and we append. A 200 to a ranged
            // request means it ignored the range and is sending the whole file, so the
            // partial content must be discarded rather than appended to.
            val append = connection.responseCode == HttpURLConnection.HTTP_PARTIAL
            if (alreadyHave > 0 && !append) {
                Log.w(TAG, "server ignored Range (HTTP ${connection.responseCode}); restarting")
                partialFile.delete()
            }
            if (connection.responseCode == HTTP_RANGE_NOT_SATISFIABLE) {
                // The partial file is at least as long as the resource: it is junk.
                partialFile.delete()
                throw IOException("range not satisfiable; partial file discarded")
            }

            val startAt = if (append) alreadyHave else 0L
            val total = connection.contentLengthLong.let { if (it > 0) it + startAt else MODEL_BYTES }

            connection.inputStream.use { input ->
                FileOutputStream(partialFile, append).use { output ->
                    val buffer = ByteArray(BUFFER_BYTES)
                    var downloaded = startAt
                    var lastReportAt = 0L
                    while (true) {
                        if (cancelled) return
                        val count = input.read(buffer)
                        if (count == -1) break
                        output.write(buffer, 0, count)
                        downloaded += count
                        // Throttled: at 2GB an unthrottled callback would post hundreds
                        // of thousands of messages to the main thread.
                        val now = System.currentTimeMillis()
                        if (now - lastReportAt >= PROGRESS_INTERVAL_MS) {
                            lastReportAt = now
                            onProgress(downloaded, total)
                        }
                    }
                    onProgress(downloaded, total)
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    private companion object {
        const val TAG = "LlmModelManager"

        /**
         * The canonical build, which serves both the GPU and CPU backends.
         *
         * The repo also publishes a `-gpu` variant that is ~580MB smaller, and it was
         * tried first for exactly that reason — but it fails to load under
         * litertlm-android 0.16.1: the file carries no `TF_LITE_PREFILL_DECODE`
         * section, so engine creation dies with `NOT_FOUND` on both backends even
         * though the GPU and XNNPACK accelerators register fine. Don't switch to it
         * without re-testing on device.
         */
        const val MODEL_FILE_NAME = "gemma-4-E2B-it.litertlm"
        const val MODEL_URL =
            "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/" +
                "gemma-4-E2B-it.litertlm"

        /** Verified against the served `content-length`; used for progress and the
         *  free-space check before the first byte is fetched. */
        const val MODEL_BYTES = 2_588_147_712L
        const val FREE_SPACE_HEADROOM_BYTES = 300L * 1024 * 1024

        const val HTTP_RANGE_NOT_SATISFIABLE = 416
        const val BUFFER_BYTES = 64 * 1024
        const val PROGRESS_INTERVAL_MS = 500L
        const val MAX_ATTEMPTS = 6
        const val RETRY_DELAY_MS = 2_000L
        const val CONNECT_TIMEOUT_MS = 30_000
        const val READ_TIMEOUT_MS = 60_000
    }
}
