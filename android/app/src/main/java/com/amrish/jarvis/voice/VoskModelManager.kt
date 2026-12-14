package com.amrish.jarvis.voice

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

/**
 * Downloads and unpacks the small Indian-English Vosk model once (about 37 MB) into app storage.
 * After that "Hey Jarvis" is detected fully on the phone, without internet.
 */
object VoskModelManager {
    const val MODEL_URL = "https://alphacephei.com/vosk/models/vosk-model-small-en-in-0.4.zip"
    private const val MODEL_DIR = "vosk-model-small-en-in-0.4"
    private const val MIN_ZIP_BYTES = 20_000_000L

    @Volatile private var downloading = false

    fun modelDir(c: Context): File = File(c.filesDir, "vosk/$MODEL_DIR")
    private fun marker(c: Context) = File(c.filesDir, "vosk/.ready-$MODEL_DIR")

    fun isReady(c: Context): Boolean = marker(c).exists() && File(modelDir(c), "am/final.mdl").exists()
    fun isDownloading(): Boolean = downloading

    /** Runs on a background thread. [onProgress] gets 0..100; [onDone] gets null on success or an error message. */
    fun download(c: Context, onProgress: (Int) -> Unit, onDone: (String?) -> Unit) {
        if (isReady(c)) { onDone(null); return }
        if (downloading) return
        downloading = true
        val app = c.applicationContext
        Thread {
            val error = try { fetchAndUnpack(app, onProgress); null } catch (e: Exception) { e.message ?: "download failed" }
            downloading = false
            onDone(error)
        }.apply { name = "vosk-model-download"; isDaemon = true }.start()
    }

    private fun fetchAndUnpack(c: Context, onProgress: (Int) -> Unit) {
        val base = File(c.filesDir, "vosk").apply { mkdirs() }
        val zip = File(base, "model.zip.part")
        val client = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
        client.newCall(Request.Builder().url(MODEL_URL).build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("Model download HTTP ${resp.code}")
            val body = resp.body ?: throw IOException("Empty model download")
            val total = body.contentLength()
            body.byteStream().use { input ->
                zip.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    var lastPct = -1
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val pct = (done * 100 / total).toInt()
                            if (pct != lastPct) { lastPct = pct; onProgress(pct) }
                        }
                    }
                }
            }
        }
        if (zip.length() < MIN_ZIP_BYTES) { zip.delete(); throw IOException("Model download incomplete") }

        val target = modelDir(c)
        target.deleteRecursively()
        val root = base.canonicalFile
        ZipInputStream(zip.inputStream().buffered()).use { zin ->
            while (true) {
                val entry = zin.nextEntry ?: break
                val out = File(base, entry.name).canonicalFile
                // Zip-slip guard: never write outside the vosk folder.
                if (!out.path.startsWith(root.path + File.separator)) throw IOException("Bad zip entry")
                if (entry.isDirectory) out.mkdirs()
                else {
                    out.parentFile?.mkdirs()
                    out.outputStream().use { zin.copyTo(it) }
                }
            }
        }
        zip.delete()
        if (!File(target, "am/final.mdl").exists()) throw IOException("Model files missing after unzip")
        marker(c).writeText("ok")
    }
}
