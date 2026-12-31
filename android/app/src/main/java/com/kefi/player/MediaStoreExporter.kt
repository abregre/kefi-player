package com.kefi.player

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * yt-dlp needs a plain filesystem path to write to, but app-private storage is
 * invisible to music players and is wiped on uninstall. So downloads land in
 * private storage first and get published into the shared music library here.
 */
object MediaStoreExporter {

    private const val ALBUM_DIR = "YTMP3"
    private const val CUT_DIR = "Kefi"

    /** Characters that are illegal in FAT/ext filenames or meaningful to MediaStore paths. */
    private val ILLEGAL_FILENAME_CHARS = Regex("[\\\\/:*?\"<>|]")
    private val WHITESPACE_RUN = Regex("\\s+")

    private const val SCAN_TIMEOUT_SECONDS = 10L

    data class Exported(val uri: String, val displayName: String, val size: Long, val path: String)

    fun exportMp3(context: Context, source: File, title: String): Exported {
        val displayName = "${sanitize(title)}.mp3"
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            exportViaMediaStore(
                context, source, displayName,
                "${Environment.DIRECTORY_MUSIC}/$ALBUM_DIR", MediaStore.Audio.AudioColumns.IS_MUSIC,
            )
        } else {
            exportViaLegacyFile(context, source, displayName)
        }
    }

    fun exportRingtone(context: Context, source: File, title: String): String = exportCut(
        context, source, title, Environment.DIRECTORY_RINGTONES, MediaStore.Audio.AudioColumns.IS_RINGTONE,
    )

    fun exportCopy(context: Context, source: File, title: String): String = exportCut(
        context, source, title,
        "${Environment.DIRECTORY_MUSIC}/$CUT_DIR", MediaStore.Audio.AudioColumns.IS_MUSIC,
    )

    private fun exportCut(
        context: Context,
        source: File,
        title: String,
        relativeDir: String,
        kind: String,
    ): String {
        val displayName = "${sanitize(title)}.${source.extension}"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return exportViaMediaStore(context, source, displayName, relativeDir, kind).uri
        }
        @Suppress("DEPRECATION")
        val dir = File(Environment.getExternalStorageDirectory(), relativeDir)
        dir.mkdirs()
        val target = uniqueFile(dir, displayName)
        source.copyTo(target)
        return scan(context, target.absolutePath)?.toString()
            ?: throw IllegalStateException("${target.name} was not indexed")
    }

    private fun mimeTypeOf(name: String): String? =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', ""))

    fun replace(context: Context, uri: Uri, source: File, original: File) {
        try {
            overwrite(context, uri, source)
        } catch (t: Throwable) {
            runCatching { overwrite(context, uri, original) }
            throw t
        }
        pathOnDisk(context, uri)?.let { scan(context, it) }
    }

    private fun overwrite(context: Context, uri: Uri, source: File) {
        context.contentResolver.openOutputStream(uri, "wt")?.use { out ->
            source.inputStream().use { it.copyTo(out) }
        } ?: throw IllegalStateException("Could not open $uri for writing")
    }

    private fun pathOnDisk(context: Context, uri: Uri): String? {
        if (uri.scheme == "file") return uri.path
        return context.contentResolver
            .query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    }

    private fun scan(context: Context, path: String): Uri? {
        val scanned = CountDownLatch(1)
        var indexed: Uri? = null
        MediaScannerConnection.scanFile(context, arrayOf(path), arrayOf(mimeTypeOf(path))) { _, uri ->
            indexed = uri
            scanned.countDown()
        }
        scanned.await(SCAN_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        return indexed
    }

    private fun exportViaMediaStore(
        context: Context,
        source: File,
        displayName: String,
        relativeDir: String,
        kind: String,
    ): Exported {
        val resolver = context.contentResolver
        val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            mimeTypeOf(displayName)?.let { put(MediaStore.MediaColumns.MIME_TYPE, it) }
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativeDir)
            put(kind, 1)
            // Hides the row from music players until the bytes are actually there.
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }

        val uri: Uri = resolver.insert(collection, values)
            ?: throw IllegalStateException("MediaStore refused to create $displayName")

        try {
            resolver.openOutputStream(uri)?.use { out ->
                source.inputStream().use { it.copyTo(out) }
            } ?: throw IllegalStateException("Could not open $uri for writing")

            resolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null)
        } catch (t: Throwable) {
            // Don't leave a half-written pending row behind.
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }

        val (savedName, savedDir) = runCatching { savedLocation(resolver, uri) }.getOrNull()
            ?: (displayName to relativeDir)

        return Exported(uri.toString(), savedName, source.length(), pathOf(savedDir, savedName))
    }

    private fun savedLocation(resolver: ContentResolver, uri: Uri): Pair<String, String>? {
        val projection = arrayOf(
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.RELATIVE_PATH,
        )
        return resolver.query(uri, projection, null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val name = cursor.getString(0)
            val dir = cursor.getString(1)
            if (name == null || dir == null) null else name to dir
        }
    }

    private fun pathOf(dir: String, displayName: String): String {
        val folder = dir.trim('/')
        return if (folder.isEmpty()) displayName else "$folder/$displayName"
    }

    private fun exportViaLegacyFile(context: Context, source: File, displayName: String): Exported {
        @Suppress("DEPRECATION")
        val musicDir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
            ALBUM_DIR
        )
        musicDir.mkdirs()

        val target = uniqueFile(musicDir, displayName)
        source.inputStream().use { input -> target.outputStream().use { input.copyTo(it) } }

        // Pre-Q there is no MediaStore insert, so nudge the scanner to index it.
        scan(context, target.absolutePath)

        return Exported(
            Uri.fromFile(target).toString(),
            target.name,
            target.length(),
            pathOf("${Environment.DIRECTORY_MUSIC}/$ALBUM_DIR", target.name),
        )
    }

    /** MediaStore de-duplicates names itself on Q+; pre-Q we have to do it. */
    private fun uniqueFile(dir: File, displayName: String): File {
        val base = displayName.substringBeforeLast('.')
        val extension = displayName.substringAfterLast('.')
        var candidate = File(dir, displayName)
        var n = 1
        while (candidate.exists()) {
            candidate = File(dir, "$base ($n).$extension")
            n++
        }
        return candidate
    }

    /**
     * Video titles routinely contain characters that are illegal in filenames or
     * meaningful to MediaStore's path handling.
     */
    internal fun sanitize(title: String): String {
        val cleaned = title
            .filter { it.code >= 0x20 }
            .replace(ILLEGAL_FILENAME_CHARS, "_")
            .replace(WHITESPACE_RUN, " ")
            .trim()
            .trim('.')
        // Leave headroom under the common 255-byte filename limit for the
        // extension and any " (1)" de-duplication suffix.
        val truncated = if (cleaned.length > 120) cleaned.take(120).trim() else cleaned
        return truncated.ifBlank { "audio" }
    }
}
