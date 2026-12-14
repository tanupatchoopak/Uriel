package com.archangel.assistant.wakeword

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

/** Current state of the offline wake-word model on disk. */
sealed class ModelState {
    data object NotDownloaded : ModelState()
    data class Downloading(val progressPercent: Int) : ModelState()
    data object Ready : ModelState()
    data class Error(val message: String) : ModelState()
}

/**
 * Downloads and unpacks the small offline Vosk English model
 * (used only for wake-word grammar matching, see [WakeWordListener]) into app-private
 * storage on first run. After that, [modelDir] is used entirely offline — this class
 * is the app's only use of the network, and only ever runs once.
 */
class WakeWordModelManager(private val context: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())

    val modelDir: File
        get() = File(context.filesDir, MODEL_DIR_NAME)

    fun isModelReady(): Boolean = File(modelDir, "conf/model.conf").exists()

    fun ensureModel(onState: (ModelState) -> Unit) {
        if (isModelReady()) {
            onState(ModelState.Ready)
            return
        }

        onState(ModelState.NotDownloaded)
        Thread {
            try {
                downloadAndUnzip { percent ->
                    mainHandler.post { onState(ModelState.Downloading(percent)) }
                }
                mainHandler.post { onState(ModelState.Ready) }
            } catch (e: Exception) {
                modelDir.deleteRecursively()
                mainHandler.post { onState(ModelState.Error(e.message ?: "download failed")) }
            }
        }.start()
    }

    private fun downloadAndUnzip(onProgress: (Int) -> Unit) {
        val zipFile = File(context.cacheDir, "$MODEL_DIR_NAME.zip")
        val connection = (URL(MODEL_URL).openConnection() as HttpURLConnection).apply { connect() }
        val totalBytes = connection.contentLength

        connection.inputStream.use { input ->
            FileOutputStream(zipFile).use { output ->
                val buffer = ByteArray(8 * 1024)
                var readBytes = 0
                var count: Int
                while (input.read(buffer).also { count = it } != -1) {
                    output.write(buffer, 0, count)
                    readBytes += count
                    if (totalBytes > 0) onProgress((readBytes * 100 / totalBytes).coerceIn(0, 100))
                }
            }
        }

        unzip(zipFile, context.filesDir)
        zipFile.delete()
    }

    private fun unzip(zipFile: File, targetDir: File) {
        ZipInputStream(zipFile.inputStream()).use { zipInput ->
            var entry: ZipEntry? = zipInput.nextEntry
            while (entry != null) {
                val outFile = File(targetDir, entry.name)
                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    FileOutputStream(outFile).use { output -> zipInput.copyTo(output) }
                }
                zipInput.closeEntry()
                entry = zipInput.nextEntry
            }
        }
    }

    companion object {
        private const val MODEL_DIR_NAME = "vosk-model-small-en-us-0.15"
        private const val MODEL_URL =
            "https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip"
    }
}
