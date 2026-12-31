package com.kefi.player

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.util.Locale
import java.util.UUID
import kotlin.math.abs

object TrackCropper {

    private const val SAMPLE_RATE = 8000
    private const val SAMPLES_PER_PEAK = 400

    private val lock = Mutex()

    data class Source(val id: String, val file: File, val durationSeconds: Double, val peaks: List<Int>)

    suspend fun open(context: Context, uri: Uri, extension: String): Source = withContext(Dispatchers.IO) {
        lock.withLock {
            App.ensureNativeToolsReady()
            workDir(context).deleteRecursively()
            workDir(context).mkdirs()
            val id = UUID.randomUUID().toString()
            val file = File(workDir(context), "$id.$extension")
            context.contentResolver.openInputStream(uri)?.use { input ->
                file.outputStream().use { input.copyTo(it) }
            } ?: throw IllegalStateException("Could not read $uri")

            val levels = mutableListOf<Int>()
            var samples = 0L
            runFfmpeg(
                context,
                listOf(
                    "-i", file.absolutePath, "-vn", "-ac", "1", "-ar", "$SAMPLE_RATE", "-f", "s16le", "pipe:1",
                ),
            ) { samples = readLevels(it, levels) }
            check(samples > 0) { "The file has no audio" }

            val loudest = levels.max().coerceAtLeast(1)
            Source(id, file, samples.toDouble() / SAMPLE_RATE, levels.map { it * 100 / loudest })
        }
    }

    suspend fun <T> cut(
        context: Context,
        id: String,
        start: Double,
        end: Double,
        title: String? = null,
        use: (cut: File, original: File) -> T,
    ): T = withContext(Dispatchers.IO) {
        lock.withLock {
            App.ensureNativeToolsReady()
            val original = workDir(context).listFiles()?.firstOrNull { it.nameWithoutExtension == id }
                ?: throw IllegalStateException("The track is no longer open")
            val extension = original.extension
            val cut = File(workDir(context), "cut.$extension")
            try {
                runFfmpeg(
                    context,
                    listOf(
                        "-y", "-ss", seconds(start), "-i", original.absolutePath, "-t", seconds(end - start),
                        "-map", "0:a", "-map", "0:v?", "-c", "copy",
                    ) + formatArguments(extension) + titleArguments(title) + cut.absolutePath,
                )
                check(cut.length() > 0) { "ffmpeg produced an empty file" }
                use(cut, original)
            } finally {
                cut.delete()
            }
        }
    }

    private fun workDir(context: Context) = File(context.cacheDir, "crop")

    private fun formatArguments(extension: String) = when (extension) {
        "mp3" -> listOf("-id3v2_version", "3")
        "flac" -> listOf("-c:a", "flac")
        else -> emptyList()
    }

    private fun titleArguments(title: String?) =
        if (title == null) emptyList()
        else listOf("-metadata", "title=$title", "-metadata:s:a:0", "title=$title")

    private fun seconds(value: Double) = String.format(Locale.US, "%.3f", value)

    private fun readLevels(stream: InputStream, levels: MutableList<Int>): Long {
        val buffer = ByteArray(SAMPLES_PER_PEAK * 2)
        var samples = 0L
        while (true) {
            var filled = 0
            while (filled < buffer.size) {
                val read = stream.read(buffer, filled, buffer.size - filled)
                if (read < 0) break
                filled += read
            }
            var loudest = 0
            for (at in 0 until filled - 1 step 2) {
                val sample = (buffer[at + 1].toInt() shl 8) or (buffer[at].toInt() and 0xff)
                loudest = maxOf(loudest, abs(sample))
            }
            if (filled >= 2) levels += loudest
            samples += filled / 2
            if (filled < buffer.size) return samples
        }
    }

    private fun runFfmpeg(
        context: Context,
        arguments: List<String>,
        onOutput: (InputStream) -> Unit = { it.readBytes() },
    ) {
        val packages = File(context.noBackupFilesDir, "youtubedl-android/packages")
        val log = File(workDir(context), "ffmpeg.log")
        val binary = File(context.applicationInfo.nativeLibraryDir, "libffmpeg.so")
        val process = ProcessBuilder(
            listOf(binary.absolutePath, "-nostdin", "-hide_banner", "-loglevel", "error") + arguments,
        )
            .redirectError(log)
            .apply {
                environment()["LD_LIBRARY_PATH"] =
                    listOf("python", "ffmpeg").joinToString(":") { "$packages/$it/usr/lib" }
                environment()["TMPDIR"] = context.cacheDir.absolutePath
            }
            .start()
        try {
            process.inputStream.use(onOutput)
            val code = process.waitFor()
            check(code == 0) { "ffmpeg exited with $code: ${log.readText().takeLast(500)}" }
        } finally {
            process.destroy()
        }
    }
}
