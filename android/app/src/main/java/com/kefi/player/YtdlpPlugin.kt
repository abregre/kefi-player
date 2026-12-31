package com.kefi.player

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.getcapacitor.JSArray
import com.getcapacitor.JSObject
import com.getcapacitor.PermissionState
import com.getcapacitor.Plugin
import com.getcapacitor.PluginCall
import com.getcapacitor.PluginMethod
import com.getcapacitor.annotation.CapacitorPlugin
import com.getcapacitor.annotation.Permission
import com.getcapacitor.annotation.PermissionCallback
import com.kefi.player.library.LibraryDatabase
import com.kefi.player.library.Playlist
import com.kefi.player.library.PlaylistItem
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

@CapacitorPlugin(
    name = "Ytdlp",
    permissions = [
        Permission(alias = "notifications", strings = [Manifest.permission.POST_NOTIFICATIONS]),
        Permission(alias = "storage", strings = [Manifest.permission.WRITE_EXTERNAL_STORAGE]),
    ],
)
class YtdlpPlugin : Plugin() {

    companion object {
        private val downloadSlots = Semaphore(2)
        private val listMutex = Mutex()
        private val listTargets = HashMap<String, ListTarget>()
        private val jobs = ConcurrentHashMap<String, Job>()

        @Volatile
        private var attached: YtdlpPlugin? = null

        fun cancelAll() {
            val running = jobs.entries.map { it.key to it.value }
            running.forEach { (jobId, job) ->
                jobs.remove(jobId)
                job.cancel()
                attached?.notifyCancelled(jobId)
            }
            App.downloadScope.launch {
                running.forEach { (jobId, _) ->
                    runCatching { YoutubeDL.getInstance().destroyProcessById(jobId) }
                }
            }
        }
    }

    private val needsStoragePermission = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q

    private data class ListTarget(val playlistId: Long, val basePosition: Int)

    private data class ListEntry(val id: String, val name: String, val position: Int)

    private data class HumanError(val code: String, val message: String)

    override fun load() {
        attached = this
        // A share received while the app is already foregrounded produces no
        // lifecycle change, so the UI has to be told to come and collect it.
        SharedUrlHolder.setListener {
            notifyListeners("sharedUrl", JSObject())
        }
    }

    override fun handleOnDestroy() {
        SharedUrlHolder.setListener(null)
        if (attached === this) attached = null
    }

    override fun getPermissionStates(): Map<String, PermissionState> =
        super.getPermissionStates().filterKeys { it != "storage" || needsStoragePermission }

    /** Matches watch?v=, youtu.be/, /shorts/, /embed/ and /live/ forms. */
    private val VIDEO_ID_PATTERN =
        Regex("""(?:v=|youtu\.be/|shorts/|embed/|/live/)([A-Za-z0-9_-]{11})""")

    /**
     * Unpacks yt-dlp/ffmpeg if this is the first launch. Worth calling once at
     * app start so the UI can show a one-time "preparing" state instead of
     * making the first download look like it hung.
     */
    @PluginMethod
    fun prepare(call: PluginCall) {
        App.downloadScope.launch {
            try {
                App.ensureNativeToolsReady()
                call.resolve(JSObject().apply {
                    put("ready", true)
                    put("version", YoutubeDL.getInstance().version(context) ?: "bundled")
                })
            } catch (t: Throwable) {
                call.rejectWith("Could not unpack yt-dlp and ffmpeg: ${t.message}", t)
            }
        }
    }

    @PluginMethod
    fun getInfo(call: PluginCall) {
        val url = call.getString("url")?.trim()
        if (url.isNullOrEmpty()) {
            call.reject("A url is required")
            return
        }

        App.downloadScope.launch {
            try {
                App.ensureNativeToolsReady()
                val info = YoutubeDL.getInstance().getInfo(singleVideo(url, call.youtubeArgs()))
                call.resolve(JSObject().apply {
                    put("id", info.id)
                    put("title", info.title ?: "Untitled")
                    put("uploader", info.uploader)
                    put("duration", info.duration)
                    put("thumbnail", info.thumbnail)
                    put("webpageUrl", info.webpageUrl ?: url)
                })
            } catch (t: Throwable) {
                call.rejectWith(humanError(t), t)
            }
        }
    }

    @PluginMethod
    fun getList(call: PluginCall) {
        val url = call.getString("url")?.trim()
        if (url.isNullOrEmpty()) {
            call.reject("A url is required")
            return
        }

        App.downloadScope.launch {
            try {
                App.ensureNativeToolsReady()
                val request = YoutubeDLRequest(url).apply {
                    addOption("--flat-playlist")
                    addOption("-J")
                    addOption("--no-warnings")
                    addJsRuntime()
                }
                val list = JSONObject(YoutubeDL.getInstance().execute(request).out)
                val entries = list.optJSONArray("entries")
                if (entries == null) {
                    call.reject("This playlist is unavailable.", "listUnavailable")
                    return@launch
                }

                val tracks = JSArray()
                for (index in 0 until entries.length()) {
                    val entry = entries.optJSONObject(index) ?: continue
                    val id = entry.stringOrNull("id") ?: continue
                    tracks.put(JSObject().apply {
                        put("id", id)
                        put("url", "https://www.youtube.com/watch?v=$id")
                        put("title", entry.stringOrNull("title") ?: "Untitled")
                        put("duration", entry.optDouble("duration", 0.0))
                        put("thumbnail", entry.thumbnailUrl() ?: JSONObject.NULL)
                    })
                }

                call.resolve(JSObject().apply {
                    put("id", list.stringOrNull("id") ?: "")
                    put("title", list.stringOrNull("title") ?: "Untitled")
                    put("thumbnail", list.thumbnailUrl() ?: JSONObject.NULL)
                    put("tracks", tracks)
                })
            } catch (t: Throwable) {
                call.rejectWith(humanError(t), t)
            }
        }
    }

    private fun JSONObject.stringOrNull(key: String): String? =
        if (isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }

    private fun JSONObject.thumbnailUrl(): String? {
        val thumbnails = optJSONArray("thumbnails") ?: return null
        val all = (0 until thumbnails.length()).mapNotNull { thumbnails.optJSONObject(it) }
        val chosen = all.firstOrNull { it.optInt("width") >= 160 } ?: all.lastOrNull()
        return chosen?.stringOrNull("url")
    }

    /**
     * Resolves with the finished file. Also emits `progress`, `completed`,
     * `failed` and `cancelled` events, so a UI that lost the promise (WebView
     * reload, app backgrounded) can still follow along.
     */
    @PluginMethod
    fun download(call: PluginCall) {
        val url = call.getString("url")?.trim()
        if (url.isNullOrEmpty()) {
            call.reject("A url is required")
            return
        }

        if (needsStoragePermission && getPermissionState("storage") != PermissionState.GRANTED) {
            call.reject("Kefi needs storage access to save music.", "storage")
            return
        }

        val jobId = call.getString("jobId") ?: UUID.randomUUID().toString()
        val bitrate = call.getString("bitrate") ?: "192"
        // This comes from the lookup result. It lets the conversion monitor map
        // the bytes ffmpeg has actually written back to media time.
        val durationSeconds = (call.getDouble("durationSeconds")
            ?: call.getInt("durationSeconds")?.toDouble()
            ?: 0.0).coerceAtLeast(0.0)
        val embedThumbnail = call.getBoolean("embedThumbnail") ?: true
        val ytArgs = call.youtubeArgs()
        val verbose = call.getBoolean("verbose") ?: false
        // Opt-in. yt-dlp nightly extracts YouTube without a token, and forcing
        // the web client (which a token requires) lands on YouTube's SABR-only
        // delivery, which yt-dlp cannot download. Kept for when that changes.
        val usePoToken = call.getBoolean("usePoToken") ?: false

        if (jobs.containsKey(jobId)) {
            call.reject("A download with id $jobId is already running")
            return
        }

        val listEntry = call.getObject("list")?.let {
            val id = it.getString("id")
            val name = it.getString("name")
            val position = it.getInteger("position")
            if (id == null || name == null || position == null) null else ListEntry(id, name, position)
        }

        // LAZY so the job is registered before it can possibly finish and try to
        // remove itself from the map.
        val job = App.downloadScope.launch(start = CoroutineStart.LAZY) {
            val workDir = File(context.filesDir, "downloads/$jobId")
            var conversionMonitor: Job? = null
            val conversionStarted = AtomicBoolean(false)
            try {
                App.ensureNativeToolsReady()
                workDir.mkdirs()
                DownloadService.start(context)

                downloadSlots.withPermit {
                    notifyProgress(jobId, 0f, 0L, "", "downloading")
                    // YouTube refuses media URLs without a PO token. Minting runs a
                    // WebView and takes a few seconds, so it is cached and shared
                    // across downloads.
                    val resolvedArgs = resolveYoutubeArgs(url, ytArgs, usePoToken)

                    // Fetch the title up front so the exported file is named after the
                    // video rather than the opaque job id.
                    val videoInfo = runCatching {
                        YoutubeDL.getInstance().getInfo(singleVideo(url, resolvedArgs))
                    }.getOrNull()
                    val title = videoInfo?.title
                    // A caller may skip the visible lookup step. The native lookup above is
                    // then the fallback that keeps conversion progress measurable.
                    val conversionDurationSeconds = durationSeconds.takeIf { it > 0.0 }
                        ?: (videoInfo?.duration?.toDouble() ?: 0.0)

                    val request = singleVideo(url, resolvedArgs).apply {
                        addOption("-f", "bestaudio/best")
                        addOption("-x")
                        addOption("--audio-format", "mp3")
                        addOption("--audio-quality", "${bitrate}K")
                        addOption("--embed-metadata")
                        if (embedThumbnail) addOption("--embed-thumbnail")
                        addOption("--no-mtime")
                        // YouTube intermittently 403s media URLs mid-transfer.
                        // Retrying recovers many of those without user involvement.
                        addOption("--retries", "10")
                        addOption("--fragment-retries", "10")
                        addOption("--extractor-retries", "3")
                        if (verbose) addOption("-v")
                        addOption("-o", File(workDir, "audio.%(ext)s").absolutePath)
                    }

                    ensureActive()
                    YoutubeDL.getInstance().execute(request, jobId) { progress, etaSeconds, line ->
                        if (line.contains("[ExtractAudio]") &&
                            conversionStarted.compareAndSet(false, true)
                        ) {
                            conversionMonitor = launchConversionMonitor(
                                jobId = jobId,
                                workDir = workDir,
                                durationSeconds = conversionDurationSeconds,
                                bitrateKbps = bitrate.toIntOrNull() ?: 192,
                            )
                        }
                        notifyProgress(
                            jobId,
                            progress.coerceIn(0f, 100f),
                            etaSeconds,
                            line,
                            if (conversionStarted.get()) "converting" else "downloading",
                        )
                    }

                    val mp3 = workDir.listFiles()?.firstOrNull { it.extension.equals("mp3", true) }
                        ?: throw IllegalStateException("yt-dlp finished but produced no mp3 file")

                    ensureActive()
                    withContext(NonCancellable) {
                        val exported = StorageExporter.export(
                            context, mp3, title ?: mp3.nameWithoutExtension
                        )
                        val playlistId = listEntry?.let { addToList(it, exported.path) }

                        val payload = JSObject().apply {
                            put("jobId", jobId)
                            put("uri", exported.uri)
                            put("displayName", exported.displayName)
                            put("size", exported.size)
                            put("location", exported.location)
                            put("title", title ?: exported.displayName)
                            playlistId?.let { put("playlistId", it) }
                        }
                        notifyListeners("completed", payload)
                        call.resolve(payload)
                    }
                }
            } catch (t: Throwable) {
                if (t is CancellationException || t is YoutubeDL.CanceledException || !isActive) {
                    notifyCancelled(jobId)
                    call.reject("Download cancelled", "CANCELLED")
                    if (t is CancellationException) throw t
                } else {
                    // A 403 here usually means the PO token was rejected or aged out,
                    // so discard it rather than reusing it on the next attempt.
                    if (t.message?.contains("403") == true) {
                        PoTokenGenerator.invalidate()
                    }
                    val error = humanError(t)
                    notifyListeners("failed", JSObject().apply {
                        put("jobId", jobId)
                        put("error", error.message)
                        put("code", error.code)
                    })
                    call.rejectWith(error, t)
                }
            } finally {
                conversionMonitor?.cancel()
                workDir.deleteRecursively()
                jobs.remove(jobId)
                if (jobs.isEmpty()) DownloadService.stop(context)
            }
        }

        jobs[jobId] = job
        job.start()
    }

    private fun notifyCancelled(jobId: String) {
        notifyListeners("cancelled", JSObject().apply { put("jobId", jobId) })
    }

    private fun notifyProgress(
        jobId: String,
        progress: Float,
        etaSeconds: Long,
        line: String,
        phase: String,
    ) {
        notifyListeners("progress", JSObject().apply {
            put("jobId", jobId)
            put("progress", progress)
            put("etaSeconds", etaSeconds)
            put("line", line)
            put("phase", phase)
            put("measured", false)
        })
    }

    private suspend fun addToList(entry: ListEntry, path: String): Long? = listMutex.withLock {
        runCatching {
            val dao = LibraryDatabase.getInstance(context).libraryDao()
            val target = listTargets[entry.id]?.takeIf { dao.playlistExists(it.playlistId) } ?: run {
                val name = entry.name.trim()
                val playlistId = dao.findPlaylistId(name)
                    ?: dao.insertPlaylist(Playlist(name = name, createdAt = System.currentTimeMillis()))
                ListTarget(playlistId, (dao.maxPosition(playlistId) ?: -1) + 1)
                    .also { listTargets[entry.id] = it }
            }
            dao.insertAtPosition(
                PlaylistItem(
                    playlistId = target.playlistId,
                    path = path,
                    position = target.basePosition + entry.position,
                )
            )
            target.playlistId
        }.getOrNull()
    }

    /**
     * yt-dlp waits for ffmpeg as a child process and exposes no frame-level callback.
     * During MP3 encoding, however, ffmpeg writes the target file continuously. With a
     * requested CBR bitrate, its current size is the amount of source media encoded so
     * far. Sampling that file therefore gives a genuine, monotonic conversion position;
     * its rate over wall time gives the ETA. The final metadata/thumbnail pass is kept
     * below 100% because it has no measurable media position of its own.
     */
    private fun launchConversionMonitor(
        jobId: String,
        workDir: File,
        durationSeconds: Double,
        bitrateKbps: Int,
    ) = App.downloadScope.launch {
        if (durationSeconds <= 0.0 || bitrateKbps <= 0) return@launch

        val startedAt = System.nanoTime()
        var lastProgress = 0.0
        while (isActive) {
            val output = workDir.listFiles()
                ?.filter { it.isFile && it.extension.equals("mp3", ignoreCase = true) }
                ?.maxByOrNull { it.lastModified() }
            val bytes = output?.length() ?: 0L
            if (bytes > 0) {
                val encodedSeconds = bytes.toDouble() * 8.0 / (bitrateKbps * 1_000.0)
                val progress = (encodedSeconds / durationSeconds * 100.0)
                    .coerceIn(lastProgress, 99.0)
                lastProgress = progress
                val elapsed = (System.nanoTime() - startedAt) / 1_000_000_000.0
                val encodingRate = if (elapsed > 0.0) encodedSeconds / elapsed else 0.0
                val eta = if (encodingRate > 0.0) {
                    ((durationSeconds - encodedSeconds).coerceAtLeast(0.0) / encodingRate)
                        .toInt()
                } else {
                    0
                }
                notifyListeners("progress", JSObject().apply {
                    put("jobId", jobId)
                    put("phase", "converting")
                    put("measured", true)
                    put("progress", progress)
                    put("etaSeconds", eta)
                    put("line", "[ExtractAudio] encoding mp3")
                })
            }
            delay(350)
        }
    }

    /** Mints (or returns the cached) PO token. Useful for a diagnostics screen. */
    @PluginMethod
    fun mintPoToken(call: PluginCall) {
        val force = call.getBoolean("forceRefresh") ?: false
        App.downloadScope.launch {
            try {
                App.ensureNativeToolsReady()
                val binding = call.getString("contentBinding")
                    ?: VIDEO_ID_PATTERN.find(call.getString("url") ?: "")?.groupValues?.get(1)
                    ?: throw IllegalArgumentException(
                        "Pass a url or contentBinding: a PO token is bound to a specific video"
                    )
                val token = PoTokenGenerator.getToken(context, binding, force)
                call.resolve(JSObject().apply {
                    put("poToken", token.poToken)
                    put("visitorData", token.visitorData)
                })
            } catch (t: Throwable) {
                call.rejectWith(t.message ?: "Could not mint a PO token", t)
            }
        }
    }

    /**
     * Compares the installed yt-dlp against the newest release on its channel,
     * without downloading anything. Lets the UI hide the Update button when there
     * is nothing to do.
     */
    @PluginMethod
    fun checkForUpdate(call: PluginCall) {
        val channelName = call.getString("channel")
        App.downloadScope.launch {
            try {
                App.ensureNativeToolsReady()
                val channel = updateChannel(channelName)
                val installed = YoutubeDL.getInstance().version(context)
                val latest = fetchLatestTag(channel.apiUrl)

                call.resolve(JSObject().apply {
                    put("installed", installed)
                    put("latest", latest)
                    // A null installed version means yt-dlp has never self-updated,
                    // so whatever is bundled is older than the channel head.
                    put("updateAvailable", latest != null && latest != installed)
                })
            } catch (t: Throwable) {
                call.rejectWith(
                    "Could not check for updates: ${t.message ?: "no network"}", t
                )
            }
        }
    }

    /**
     * Nightly by default: as of 2026-08 the stable channel cannot download
     * YouTube at all (its web-client formats come back without URLs because
     * YouTube forces SABR streaming), while nightly extracts normally.
     */
    private fun updateChannel(name: String?) = when (name?.lowercase()) {
        "stable" -> YoutubeDL.UpdateChannel._STABLE
        "master" -> YoutubeDL.UpdateChannel._MASTER
        else -> YoutubeDL.UpdateChannel._NIGHTLY
    }

    /** Reads `tag_name` from a GitHub "latest release" endpoint. */
    private fun fetchLatestTag(apiUrl: String): String? {
        val connection = (URL(apiUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 15_000
            setRequestProperty("Accept", "application/vnd.github+json")
        }
        try {
            if (connection.responseCode !in 200..299) {
                // 403 here is normally GitHub's unauthenticated rate limit.
                throw IllegalStateException("GitHub returned ${connection.responseCode}")
            }
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            return JSONObject(body).optString("tag_name").takeIf { it.isNotBlank() }
        } finally {
            connection.disconnect()
        }
    }

    /**
     * Hands a finished file to whatever audio player the user has, through the
     * system chooser. The URI comes from StorageExporter, so it is a MediaStore
     * content URI this app already holds permission for; the read grant is
     * passed along to the player.
     */
    @PluginMethod
    fun openFile(call: PluginCall) {
        val raw = call.getString("uri")
        if (raw.isNullOrBlank()) {
            call.reject("A uri is required")
            return
        }

        try {
            val target = shareableUri(Uri.parse(raw))
            val view = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(target, "audio/mpeg")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            // A chooser rather than a direct launch, so the user picks their
            // player instead of us guessing (and so no default is silently set).
            activity.startActivity(Intent.createChooser(view, "Play with"))
            call.resolve()
        } catch (e: ActivityNotFoundException) {
            call.reject("No app on this device can play MP3 files")
        } catch (t: Throwable) {
            call.rejectWith("Could not open the file: ${t.message}", t)
        }
    }

    /**
     * Android 9 and below export to a real path, and handing a file:// URI to
     * another app throws FileUriExposedException, so it is republished through
     * FileProvider. content:// URIs pass straight through.
     */
    private fun shareableUri(uri: Uri): Uri {
        if (uri.scheme != "file") return uri
        val path = uri.path ?: throw IllegalArgumentException("Malformed file URI: $uri")
        return FileProvider.getUriForFile(
            context, "${context.packageName}.fileprovider", File(path)
        )
    }

    /**
     * The folder finished MP3s are written to, for a settings screen. Always the
     * fixed default: ytmp3's SAF folder-picker pair (pick/clear) is deliberately
     * not ported, so there is never a custom location to report.
     */
    @PluginMethod
    fun getStorageLocation(call: PluginCall) {
        call.resolve(JSObject().apply {
            put("label", StorageExporter.DEFAULT_LABEL)
            put("isCustom", false)
            put("uri", JSONObject.NULL)
            put("cancelled", false)
        })
    }

    @PluginMethod
    fun openCrop(call: PluginCall) {
        val uri = call.getString("uri")
        if (uri.isNullOrBlank()) {
            call.reject("A uri is required")
            return
        }
        val extension = call.getString("name").orEmpty().substringAfterLast('.', "").lowercase()
            .takeIf { it.matches(Regex("[a-z0-9]{2,4}")) } ?: "mp3"
        App.downloadScope.launch {
            try {
                val source = TrackCropper.open(context, Uri.parse(uri), extension)
                call.resolve(JSObject().apply {
                    put("id", source.id)
                    put("path", source.file.absolutePath)
                    put("duration", source.durationSeconds)
                    put("peaks", JSArray(source.peaks))
                })
            } catch (t: Throwable) {
                call.rejectWith("Could not open the track: ${t.message}", t)
            }
        }
    }

    @PluginMethod
    fun saveCrop(call: PluginCall) {
        val uri = call.getString("uri")
        if (uri.isNullOrBlank()) {
            call.reject("A uri is required")
            return
        }
        cropWith(call) { cut, original ->
            MediaStoreExporter.replace(context, Uri.parse(uri), cut, original)
            JSObject().put("size", cut.length())
        }
    }

    @PluginMethod
    fun cropRingtone(call: PluginCall) {
        val title = call.getString("title")
        if (title.isNullOrBlank()) {
            call.reject("A title is required")
            return
        }
        if (asksForStorage(call)) return
        cropWith(call) { cut, _ ->
            JSObject().put("uri", MediaStoreExporter.exportRingtone(context, cut, title))
        }
    }

    @PluginMethod
    fun saveCropCopy(call: PluginCall) {
        val title = call.getString("title")
        if (title.isNullOrBlank()) {
            call.reject("A title is required")
            return
        }
        if (asksForStorage(call)) return
        cropWith(call, title) { cut, _ ->
            JSObject().put("uri", MediaStoreExporter.exportCopy(context, cut, title))
        }
    }

    private fun asksForStorage(call: PluginCall): Boolean {
        if (!needsStoragePermission || getPermissionState("storage") == PermissionState.GRANTED) return false
        requestPermissionForAlias("storage", call, "cropPermissionCallback")
        return true
    }

    @PermissionCallback
    private fun cropPermissionCallback(call: PluginCall) {
        when {
            getPermissionState("storage") != PermissionState.GRANTED ->
                call.reject("Kefi needs storage access to save music.", "storage")
            call.methodName == "cropRingtone" -> cropRingtone(call)
            else -> saveCropCopy(call)
        }
    }

    @PluginMethod
    fun canSetRingtone(call: PluginCall) {
        call.resolve(JSObject().put("allowed", Settings.System.canWrite(context)))
    }

    private fun cropWith(
        call: PluginCall,
        title: String? = null,
        use: (cut: File, original: File) -> JSObject,
    ) {
        val id = call.getString("id")
        val start = call.getDouble("start")
        val end = call.getDouble("end")
        if (id.isNullOrBlank() || start == null || end == null || start < 0 || end <= start) {
            call.reject("An id and a valid start and end are required")
            return
        }
        App.downloadScope.launch {
            try {
                call.resolve(TrackCropper.cut(context, id, start, end, title, use))
            } catch (t: Throwable) {
                call.rejectWith("Could not crop the track: ${t.message}", t)
            }
        }
    }

    @PluginMethod
    fun cancel(call: PluginCall) {
        val jobId = call.getString("jobId")
        if (jobId.isNullOrEmpty()) {
            call.reject("A jobId is required")
            return
        }

        jobs.remove(jobId)?.cancel()
        // Kill the native process too — cancelling only the coroutine would
        // leave yt-dlp running to completion in the background.
        val killed = runCatching {
            YoutubeDL.getInstance().destroyProcessById(jobId)
        }.getOrDefault(false)

        call.resolve(JSObject().apply { put("cancelled", killed) })
    }

    /**
     * YouTube changes its extraction surface often; the bundled yt-dlp can update
     * itself in place without shipping a new APK.
     */
    @PluginMethod
    fun updateYtdlp(call: PluginCall) {
        App.downloadScope.launch {
            try {
                App.ensureNativeToolsReady()
                val status = YoutubeDL.getInstance()
                    .updateYoutubeDL(context, updateChannel(call.getString("channel")))
                call.resolve(JSObject().apply {
                    put("status", status?.name ?: "UNKNOWN")
                    put("version", YoutubeDL.getInstance().version(context) ?: "bundled")
                })
            } catch (t: Throwable) {
                call.rejectWith(humanError(t).message, t)
            }
        }
    }

    /**
     * Picks up a link shared into the app from another app's Share sheet. Returns
     * null when there is nothing pending.
     */
    @PluginMethod
    fun consumeSharedUrl(call: PluginCall) {
        call.resolve(JSObject().apply { put("url", SharedUrlHolder.consume()) })
    }

    /**
     * The Capacitor WebView never grants the async Clipboard API's read permission (the
     * reason the Paste button exists on this native side at all), so the UI reads through
     * here instead of `navigator.clipboard.readText()`. An empty clipboard resolves `""`
     * rather than rejecting — that is a normal state, not a failure.
     */
    @PluginMethod
    fun readClipboard(call: PluginCall) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = clipboard.primaryClip
        val text = if (clip != null && clip.itemCount > 0) {
            clip.getItemAt(0).coerceToText(context)?.toString() ?: ""
        } else {
            ""
        }
        call.resolve(JSObject().apply { put("text", text) })
    }

    /**
     * PluginCall.reject only accepts Exception, but coroutine failures surface as
     * Throwable (an OutOfMemoryError on a huge conversion, for instance).
     */
    private fun PluginCall.rejectWith(message: String, cause: Throwable) {
        reject(message, cause as? Exception ?: Exception(cause))
    }

    private fun PluginCall.rejectWith(error: HumanError, cause: Throwable) {
        reject(error.message, error.code, cause as? Exception ?: Exception(cause))
    }

    /**
     * YouTube now requires a PO token for media URLs; without one, extraction
     * succeeds but the transfer 403s. yt-dlp cannot mint one itself, so the token
     * (and the matching visitor_data) has to be supplied from outside.
     */
    private data class YoutubeArgs(
        val poToken: String? = null,
        val visitorData: String? = null,
        val playerClient: String? = null,
    )

    /**
     * Fills in a PO token unless the caller supplied one.
     *
     * YouTube currently binds the GVS token to the video ID (yt-dlp reports
     * "Detected experiment to bind GVS PO Token to video ID"), so a token minted
     * against anything else is rejected and the formats come back without URLs.
     * Non-YouTube links have no video ID to bind to and need no token, so they
     * skip minting entirely.
     */
    private suspend fun resolveYoutubeArgs(
        url: String,
        args: YoutubeArgs,
        usePoToken: Boolean,
    ): YoutubeArgs {
        if (!usePoToken || !args.poToken.isNullOrBlank()) return args
        val videoId = VIDEO_ID_PATTERN.find(url)?.groupValues?.get(1) ?: return args

        val token = PoTokenGenerator.getToken(context, videoId)
        return args.copy(
            // yt-dlp expects CLIENT.CONTEXT+TOKEN; "gvs" is the context that
            // gates the media URLs themselves.
            poToken = "web.gvs+${token.poToken}",
            visitorData = token.visitorData,
            playerClient = args.playerClient ?: "web",
        )
    }

    private fun PluginCall.youtubeArgs() = YoutubeArgs(
        poToken = getString("poToken"),
        visitorData = getString("visitorData"),
        playerClient = getString("playerClient"),
    )

    private fun singleVideo(url: String, args: YoutubeArgs = YoutubeArgs()) =
        YoutubeDLRequest(url).apply {
            // Without this, pasting a "watch?v=...&list=..." link downloads the
            // entire playlist.
            addOption("--no-playlist")
            addOption("--no-warnings")

            addJsRuntime()

            val extractorArgs = buildList {
                args.playerClient?.takeIf { it.isNotBlank() }?.let { add("player_client=$it") }
                args.poToken?.takeIf { it.isNotBlank() }?.let { add("po_token=$it") }
                args.visitorData?.takeIf { it.isNotBlank() }?.let { add("visitor_data=$it") }
            }
            if (extractorArgs.isNotEmpty()) {
                addOption("--extractor-args", "youtube:" + extractorArgs.joinToString(";"))
            }
        }

    private fun YoutubeDLRequest.addJsRuntime() {
        // yt-dlp needs a JavaScript runtime to solve YouTube's signature
        // challenges. Without one, the web client's formats are skipped and
        // extraction fails with "Requested format is not available". The
        // library ships QuickJS as libqjs.so, but yt-dlp only auto-enables
        // deno, so it has to be pointed at the binary explicitly.
        val quickJs = File(context.applicationInfo.nativeLibraryDir, "libqjs.so")
        if (quickJs.canExecute()) {
            addOption("--js-runtimes", "quickjs:${quickJs.absolutePath}")
        }
    }

    /**
     * yt-dlp failures arrive as a wall of Python traceback. Pull out the parts a
     * user can act on and keep the rest for the log view.
     */
    private fun humanError(t: Throwable): HumanError {
        val unknown = HumanError("unknown", "Download failed")
        val raw = t.message ?: return unknown
        return when {
            raw.contains("playlist does not exist", true) ||
                raw.contains("playlist type is unviewable", true) ||
                raw.contains("does the playlist exist", true) ->
                HumanError("listUnavailable", "This playlist is unavailable.")
            raw.contains("Video unavailable", true) ||
                raw.contains("video is not available", true) ||
                raw.contains("video has been removed", true) ||
                raw.contains("video is no longer available", true) ->
                HumanError("unavailable", "This track is unavailable.")
            raw.contains("Private video", true) ->
                HumanError("private", "This track is private.")
            raw.contains("members-only", true) ->
                HumanError("membersOnly", "This track is members-only.")
            raw.contains("age", true) && raw.contains("confirm", true) ->
                HumanError("ageRestricted", "This track is age-restricted and needs a signed-in account.")
            raw.contains("Sign in to confirm", true) ->
                HumanError("botCheck", "YouTube is asking for sign-in (bot check). Try again later.")
            raw.contains("Unable to download webpage", true) ||
                raw.contains("Temporary failure in name resolution", true) ||
                raw.contains("Failed to resolve '", true) ||
                raw.contains("No address associated with hostname", true) ||
                raw.contains("Network is unreachable", true) ->
                HumanError("offline", "No network connection.")
            raw.contains("is not a valid URL", true) || raw.contains("Unsupported URL", true) ->
                HumanError("unsupported", "That does not look like a supported link.")
            else -> raw.lineSequence()
                .map { it.trim() }
                .lastOrNull { it.startsWith("ERROR:") }
                ?.removePrefix("ERROR:")
                ?.trim()
                ?.let { unknown.copy(message = it) }
                ?: unknown
        }
    }
}
