package com.kefi.player

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.coroutineContext
import kotlin.math.roundToInt

object CastController {

    data class CastState(
        val outputTarget: String,
        val haUrl: String,
        val hasToken: Boolean,
        val connected: Boolean,
        val btConnected: Boolean,
        val volume: Int,
        val maxVolume: Int,
        val error: String?,
    )

    data class UploadTrackResult(
        val saved: Boolean,
        val skipped: Boolean,
        val folder: String,
        val filename: String,
    )

    data class UploadPlaylistResult(
        val total: Int,
        val saved: Int,
        val skipped: Int,
        val failed: Int,
    )

    data class UploadProgress(
        val done: Int,
        val total: Int,
        val currentTitle: String,
        val failed: Int,
    )

    private data class TrackMeta(
        val title: String?,
        val artist: String?,
        val displayName: String?,
        val mimeType: String?,
        val size: Long?,
        val durationMs: Long,
    )

    private const val POLL_INTERVAL_MS = 2_500L
    private const val START_GRACE_MS = 4_000L
    private const val END_REFRESH_WINDOW_MS = 4_000L
    private const val PREVIOUS_RESTART_THRESHOLD_MS = 3_000L

    private val defaultFolders = listOf(
        HaClient.HaFolder("erwtika", "Ερωτικά"),
        HaClient.HaFolder("xasimo", "Χάσιμο"),
        HaClient.HaFolder("kefi", "Kefi"),
    )

    private val stateMutex = Mutex()

    @Volatile
    var isActive: Boolean = false
        private set

    var onCastState: ((CastState) -> Unit)? = null
    var onPlayerState: ((PlayerController.Snapshot) -> Unit)? = null

    private val queue = mutableListOf<MediaItem>()
    private val shuffleVisited = mutableSetOf<Int>()
    private var currentIndex: Int = 0
    private var shuffleModeEnabled: Boolean = false
    private var repeatMode: Int = Player.REPEAT_MODE_OFF
    private var isPlaying: Boolean = false
    private var currentPositionMs: Long = 0L
    private var durationMs: Long = 0L

    private var connected: Boolean = false
    private var btConnected: Boolean = false
    private var volume: Int = 0
    private var maxVolume: Int = 30
    private var lastError: String? = null

    private var hasStartedCurrentTrack: Boolean = false
    private var trackStartedAtMs: Long = 0L
    private var currentStreamId: String? = null
    private var pollingJob: Job? = null

    suspend fun getCastState(context: Context): CastState = stateMutex.withLock {
        castStateLocked(context)
    }

    suspend fun applyTestResult(context: Context, result: HaClient.ConnectionResult): CastState =
        stateMutex.withLock {
            btConnected = result.btConnected
            volume = result.volume
            maxVolume = result.maxVolume
            connected = if (isActive) result.ok else false
            lastError = result.error
            val state = castStateLocked(context)
            onCastState?.invoke(state)
            state
        }

    suspend fun activate(context: Context): CastState {
        val appCtx = context.applicationContext
        val settings = CastSettingsStore.load(appCtx)
        if (settings.haUrl.isBlank() || settings.haToken.isBlank()) {
            return stateMutex.withLock {
                isActive = false
                connected = false
                lastError = "Home Assistant not configured"
                CastSettingsStore.saveOutputTarget(appCtx, CastSettingsStore.TARGET_PHONE)
                val state = castStateLocked(appCtx)
                onCastState?.invoke(state)
                state
            }
        }

        val alreadyActive = stateMutex.withLock { isActive }
        if (alreadyActive) {
            return stateMutex.withLock { castStateLocked(appCtx) }
        }

        val localSnap = PlayerController.snapshot()
        val localQueue = PlayerController.getQueue()
        PlayerController.pauseLocal()

        val resolvedItems = if (localQueue.entries.isNotEmpty()) {
            val mediaItems = TrackSource.mediaItemsFor(appCtx, localQueue.entries.map { it.uri })
            localQueue.entries.mapIndexed { idx, entry ->
                val base = mediaItems[idx]
                if (base.mediaMetadata.title.isNullOrBlank() && entry.title.isNotBlank()) {
                    base.buildUpon()
                        .setMediaMetadata(
                            base.mediaMetadata.buildUpon()
                                .setTitle(entry.title)
                                .apply { if (!entry.artist.isNullOrBlank()) setArtist(entry.artist) }
                                .build(),
                        )
                        .build()
                } else {
                    base
                }
            }
        } else {
            emptyList()
        }

        return stateMutex.withLock {
            queue.clear()
            queue.addAll(resolvedItems)
            shuffleVisited.clear()
            currentIndex = if (queue.isEmpty()) 0 else localQueue.currentIndex.coerceIn(0, queue.lastIndex)
            shuffleModeEnabled = localSnap.shuffleModeEnabled
            repeatMode = localSnap.repeatMode
            currentPositionMs = localSnap.currentPosition.coerceAtLeast(0L)
            durationMs = localSnap.duration.coerceAtLeast(0L)
            isPlaying = localSnap.isPlaying && queue.isNotEmpty()
            hasStartedCurrentTrack = false
            trackStartedAtMs = 0L
            lastError = null
            isActive = true

            StreamServer.start(appCtx)
            CastSettingsStore.saveOutputTarget(appCtx, CastSettingsStore.TARGET_H30)
            CastService.onActionListener = object : CastService.ActionListener {
                override fun onTogglePlayPause() {
                    App.scope.launch {
                        runCatching {
                            if (isPlaying) pause(appCtx) else resume(appCtx)
                        }
                    }
                }

                override fun onNext() {
                    App.scope.launch { runCatching { next(appCtx) } }
                }

                override fun onPrevious() {
                    App.scope.launch { runCatching { previous(appCtx) } }
                }
            }
            CastService.start(appCtx, currentTitleLocked(), isPlaying)

            val status = runCatching { HaClient.getStatus(settings.haUrl, settings.haToken) }
            status.onSuccess { s ->
                connected = true
                btConnected = s.btConnected
                volume = s.volume
                maxVolume = s.maxVolume
            }.onFailure { t ->
                connected = false
                lastError = t.message ?: "Unable to reach Home Assistant"
            }

            if (isPlaying && queue.isNotEmpty()) {
                try {
                    playCurrentTrackLocked(appCtx)
                } catch (t: Throwable) {
                    isPlaying = false
                    connected = false
                    lastError = t.message ?: "Unable to start cast playback"
                    CastService.update(appCtx, currentTitleLocked(), false)
                }
            }

            startPollingLocked(appCtx)
            val snap = snapshotLocked()
            val castState = castStateLocked(appCtx)
            PlayerWidget.onPlayerState(appCtx, snap)
            onPlayerState?.invoke(snap)
            onCastState?.invoke(castState)
            castState
        }
    }

    suspend fun deactivate(context: Context, stopRemote: Boolean = true): CastState {
        val appCtx = context.applicationContext
        val settings = CastSettingsStore.load(appCtx)

        val handoff = stateMutex.withLock {
            pollingJob?.cancel()
            pollingJob = null
            CastService.onActionListener = null
            CastService.stop(appCtx)
            currentStreamId?.let { StreamServer.unregister(it) }
            currentStreamId = null
            StreamServer.stop()

            val wasActive = isActive
            val items = queue.toList()
            val index = currentIndex
            val position = currentPositionMs
            val shuffle = shuffleModeEnabled
            val repeat = repeatMode

            isActive = false
            isPlaying = false
            connected = false
            hasStartedCurrentTrack = false
            trackStartedAtMs = 0L
            lastError = null
            CastSettingsStore.saveOutputTarget(appCtx, CastSettingsStore.TARGET_PHONE)

            Handoff(wasActive, items, index, position, shuffle, repeat)
        }

        if (stopRemote && settings.haUrl.isNotBlank() && settings.haToken.isNotBlank()) {
            runCatching { HaClient.stop(settings.haUrl, settings.haToken) }
        }

        if (handoff.wasActive) {
            runCatching {
                PlayerController.syncFromCast(
                    items = handoff.items,
                    index = handoff.index,
                    positionMs = handoff.position,
                    shuffle = handoff.shuffle,
                    repeatMode = handoff.repeat,
                )
            }
        }

        val localSnap = runCatching { PlayerController.snapshot() }.getOrNull()
        if (localSnap != null) {
            PlayerWidget.onPlayerState(appCtx, localSnap)
            onPlayerState?.invoke(localSnap)
        }
        val state = stateMutex.withLock { castStateLocked(appCtx) }
        onCastState?.invoke(state)
        return state
    }

    private data class Handoff(
        val wasActive: Boolean,
        val items: List<MediaItem>,
        val index: Int,
        val position: Long,
        val shuffle: Boolean,
        val repeat: Int,
    )

    suspend fun snapshot(): PlayerController.Snapshot = stateMutex.withLock {
        snapshotLocked()
    }

    suspend fun getQueue(): PlayerController.QueueSnapshot = stateMutex.withLock {
        PlayerController.QueueSnapshot(
            entries = queue.map { item ->
                PlayerController.QueueEntry(
                    uri = item.localConfiguration?.uri?.toString().orEmpty(),
                    title = item.mediaMetadata.title?.toString().orEmpty(),
                    artist = item.mediaMetadata.artist?.toString(),
                )
            },
            currentIndex = if (queue.isEmpty()) 0 else currentIndex.coerceIn(0, queue.lastIndex),
        )
    }

    suspend fun play(context: Context, item: MediaItem): PlayerController.Snapshot =
        stateMutex.withLock {
            val appCtx = context.applicationContext
            queue.clear()
            queue.add(item)
            shuffleVisited.clear()
            currentIndex = 0
            currentPositionMs = 0L
            durationMs = 0L
            playCurrentTrackLocked(appCtx)
            snapshotLocked()
        }

    suspend fun setQueue(
        context: Context,
        items: List<MediaItem>,
        startIndex: Int = 0,
    ): PlayerController.Snapshot = stateMutex.withLock {
        val appCtx = context.applicationContext
        queue.clear()
        queue.addAll(items)
        shuffleVisited.clear()
        if (queue.isEmpty()) {
            currentIndex = 0
            currentPositionMs = 0L
            durationMs = 0L
            isPlaying = false
            hasStartedCurrentTrack = false
            stopRemoteQuietly(appCtx)
            val snap = snapshotLocked()
            CastService.update(appCtx, null, false)
            PlayerWidget.onPlayerState(appCtx, snap)
            onPlayerState?.invoke(snap)
            return@withLock snap
        }
        currentIndex = startIndex.coerceIn(0, queue.lastIndex)
        currentPositionMs = 0L
        durationMs = 0L
        playCurrentTrackLocked(appCtx)
        snapshotLocked()
    }

    suspend fun pause(context: Context): PlayerController.Snapshot = stateMutex.withLock {
        val appCtx = context.applicationContext
        val settings = CastSettingsStore.load(appCtx)
        try {
            HaClient.pause(settings.haUrl, settings.haToken)
            connected = true
            lastError = null
        } catch (t: Throwable) {
            connected = false
            lastError = t.message ?: "Failed to pause"
            onCastState?.invoke(castStateLocked(appCtx))
            throw t
        }
        isPlaying = false
        val snap = snapshotLocked()
        CastService.update(appCtx, currentTitleLocked(), false)
        PlayerWidget.onPlayerState(appCtx, snap)
        onPlayerState?.invoke(snap)
        onCastState?.invoke(castStateLocked(appCtx))
        snap
    }

    suspend fun resume(context: Context): PlayerController.Snapshot = stateMutex.withLock {
        val appCtx = context.applicationContext
        if (queue.isEmpty()) {
            return@withLock snapshotLocked()
        }
        val settings = CastSettingsStore.load(appCtx)
        val status = if (hasStartedCurrentTrack) {
            runCatching { HaClient.getStatus(settings.haUrl, settings.haToken) }.getOrNull()
        } else {
            null
        }
        if (!hasStartedCurrentTrack || status == null || status.state == "idle") {
            playCurrentTrackLocked(appCtx)
            return@withLock snapshotLocked()
        }
        try {
            HaClient.play(settings.haUrl, settings.haToken)
            connected = true
            lastError = null
        } catch (t: Throwable) {
            connected = false
            lastError = t.message ?: "Failed to resume"
            onCastState?.invoke(castStateLocked(appCtx))
            throw t
        }
        isPlaying = true
        val snap = snapshotLocked()
        CastService.update(appCtx, currentTitleLocked(), true)
        PlayerWidget.onPlayerState(appCtx, snap)
        onPlayerState?.invoke(snap)
        onCastState?.invoke(castStateLocked(appCtx))
        snap
    }

    suspend fun seek(context: Context, positionMs: Long): PlayerController.Snapshot =
        stateMutex.withLock {
            val appCtx = context.applicationContext
            val targetMs = positionMs.coerceAtLeast(0L)
            val settings = CastSettingsStore.load(appCtx)
            try {
                HaClient.seek(settings.haUrl, settings.haToken, targetMs / 1000.0)
                connected = true
                lastError = null
            } catch (t: Throwable) {
                connected = false
                lastError = t.message ?: "Failed to seek"
                onCastState?.invoke(castStateLocked(appCtx))
                throw t
            }
            currentPositionMs = targetMs
            val snap = snapshotLocked()
            onPlayerState?.invoke(snap)
            onCastState?.invoke(castStateLocked(appCtx))
            snap
        }

    suspend fun next(context: Context): PlayerController.Snapshot = stateMutex.withLock {
        val appCtx = context.applicationContext
        if (queue.isEmpty()) return@withLock snapshotLocked()
        shuffleVisited.add(currentIndex)
        val nextIdx = if (shuffleModeEnabled && queue.size > 1) {
            val remaining = queue.indices.filter { it !in shuffleVisited }
            if (remaining.isNotEmpty()) {
                remaining.random()
            } else {
                shuffleVisited.clear()
                queue.indices.filter { it != currentIndex }.random()
            }
        } else if (currentIndex + 1 < queue.size) {
            currentIndex + 1
        } else if (repeatMode == Player.REPEAT_MODE_ALL) {
            0
        } else {
            return@withLock snapshotLocked()
        }
        currentIndex = nextIdx
        currentPositionMs = 0L
        durationMs = 0L
        playCurrentTrackLocked(appCtx)
        snapshotLocked()
    }

    suspend fun previous(context: Context): PlayerController.Snapshot = stateMutex.withLock {
        val appCtx = context.applicationContext
        if (queue.isEmpty()) return@withLock snapshotLocked()
        if (currentPositionMs > PREVIOUS_RESTART_THRESHOLD_MS) {
            if (hasStartedCurrentTrack) {
                val settings = CastSettingsStore.load(appCtx)
                try {
                    HaClient.seek(settings.haUrl, settings.haToken, 0.0)
                    connected = true
                    lastError = null
                    currentPositionMs = 0L
                    val snap = snapshotLocked()
                    onPlayerState?.invoke(snap)
                    onCastState?.invoke(castStateLocked(appCtx))
                    return@withLock snap
                } catch (t: Throwable) {
                    connected = false
                    lastError = t.message ?: "Failed to restart track"
                    onCastState?.invoke(castStateLocked(appCtx))
                    throw t
                }
            } else {
                currentPositionMs = 0L
                playCurrentTrackLocked(appCtx)
                return@withLock snapshotLocked()
            }
        }
        val prevIdx = when {
            currentIndex > 0 -> currentIndex - 1
            repeatMode == Player.REPEAT_MODE_ALL -> queue.lastIndex
            else -> 0
        }
        if (prevIdx == currentIndex && hasStartedCurrentTrack) {
            val settings = CastSettingsStore.load(appCtx)
            HaClient.seek(settings.haUrl, settings.haToken, 0.0)
            currentPositionMs = 0L
            val snap = snapshotLocked()
            onPlayerState?.invoke(snap)
            return@withLock snap
        }
        currentIndex = prevIdx
        currentPositionMs = 0L
        durationMs = 0L
        playCurrentTrackLocked(appCtx)
        snapshotLocked()
    }

    suspend fun setShuffle(enabled: Boolean): PlayerController.Snapshot = stateMutex.withLock {
        shuffleModeEnabled = enabled
        shuffleVisited.clear()
        val snap = snapshotLocked()
        onPlayerState?.invoke(snap)
        snap
    }

    suspend fun setRepeatMode(mode: Int): PlayerController.Snapshot = stateMutex.withLock {
        repeatMode = mode
        val snap = snapshotLocked()
        onPlayerState?.invoke(snap)
        snap
    }

    suspend fun moveQueueItem(from: Int, to: Int): PlayerController.Snapshot = stateMutex.withLock {
        check(from > currentIndex && to > currentIndex) { "Only upcoming queue items may be moved" }
        check(from in queue.indices && to in queue.indices) { "Queue item does not exist" }
        val item = queue.removeAt(from)
        queue.add(to, item)
        shuffleVisited.clear()
        val snap = snapshotLocked()
        onPlayerState?.invoke(snap)
        snap
    }

    suspend fun removeQueueItem(index: Int): PlayerController.Snapshot = stateMutex.withLock {
        check(index > currentIndex) { "Only upcoming queue items may be removed" }
        check(index in queue.indices) { "Queue item does not exist" }
        queue.removeAt(index)
        shuffleVisited.clear()
        val snap = snapshotLocked()
        onPlayerState?.invoke(snap)
        snap
    }

    suspend fun clearQueue(context: Context): PlayerController.Snapshot = stateMutex.withLock {
        val appCtx = context.applicationContext
        queue.clear()
        shuffleVisited.clear()
        currentIndex = 0
        isPlaying = false
        currentPositionMs = 0L
        durationMs = 0L
        hasStartedCurrentTrack = false
        trackStartedAtMs = 0L
        currentStreamId?.let { StreamServer.unregister(it) }
        currentStreamId = null
        stopRemoteQuietly(appCtx)
        val snap = snapshotLocked()
        CastService.update(appCtx, null, false)
        PlayerWidget.onPlayerState(appCtx, snap)
        onPlayerState?.invoke(snap)
        snap
    }

    suspend fun clearPlayedQueueItems(): Int = stateMutex.withLock {
        val played = if (queue.isEmpty()) 0 else currentIndex.coerceIn(0, queue.size)
        if (played > 0) {
            queue.subList(0, played).clear()
            currentIndex = 0
            shuffleVisited.clear()
            onPlayerState?.invoke(snapshotLocked())
        }
        played
    }

    suspend fun jumpToQueueIndex(context: Context, index: Int): PlayerController.Snapshot =
        stateMutex.withLock {
            val appCtx = context.applicationContext
            check(index in queue.indices) { "Queue item does not exist" }
            currentIndex = index
            currentPositionMs = 0L
            durationMs = 0L
            playCurrentTrackLocked(appCtx)
            snapshotLocked()
        }

    suspend fun addToQueue(item: MediaItem): PlayerController.Snapshot = stateMutex.withLock {
        queue.add(item)
        val snap = snapshotLocked()
        onPlayerState?.invoke(snap)
        snap
    }

    suspend fun playNext(item: MediaItem): PlayerController.Snapshot = stateMutex.withLock {
        check(currentIndex in queue.indices) {
            "Cannot play next without an existing queue item; start playback or set a queue first"
        }
        queue.add(currentIndex + 1, item)
        shuffleVisited.clear()
        val snap = snapshotLocked()
        onPlayerState?.invoke(snap)
        snap
    }

    suspend fun setVolume(context: Context, levelFloat: Float): CastState {
        val appCtx = context.applicationContext
        val settings = CastSettingsStore.load(appCtx)
        val clamped = levelFloat.coerceIn(0f, 1f)
        try {
            HaClient.setVolumeLevel(settings.haUrl, settings.haToken, clamped)
            runCatching { HaClient.refreshStatus(settings.haUrl, settings.haToken) }
            val status = runCatching { HaClient.getStatus(settings.haUrl, settings.haToken) }.getOrNull()
            return stateMutex.withLock {
                if (status != null) {
                    volume = status.volume
                    maxVolume = status.maxVolume
                    btConnected = status.btConnected
                    connected = isActive
                } else if (maxVolume > 0) {
                    volume = (clamped * maxVolume).roundToInt()
                }
                lastError = null
                val state = castStateLocked(appCtx)
                onCastState?.invoke(state)
                state
            }
        } catch (t: Throwable) {
            stateMutex.withLock {
                connected = false
                lastError = t.message ?: "Failed to set volume"
                onCastState?.invoke(castStateLocked(appCtx))
            }
            throw t
        }
    }

    suspend fun listFolders(context: Context): List<HaClient.HaFolder> {
        val appCtx = context.applicationContext
        val settings = CastSettingsStore.load(appCtx)
        val byId = LinkedHashMap<String, HaClient.HaFolder>()
        for (folder in defaultFolders) {
            byId[folder.id] = folder
        }
        if (settings.haUrl.isNotBlank() && settings.haToken.isNotBlank()) {
            val status = runCatching { HaClient.getStatus(settings.haUrl, settings.haToken) }.getOrNull()
            if (status != null) {
                for (preset in status.presets) {
                    val existing = byId[preset.id]
                    val label = if (preset.label.isNotBlank() && preset.label != preset.id) {
                        preset.label
                    } else {
                        existing?.label ?: preset.label.ifBlank { preset.id }
                    }
                    byId[preset.id] = HaClient.HaFolder(id = preset.id, label = label)
                }
            }
        }
        return byId.values.toList()
    }

    suspend fun sendTrack(
        context: Context,
        uri: String,
        folder: String,
        filename: String?,
    ): UploadTrackResult {
        val appCtx = context.applicationContext
        val settings = CastSettingsStore.load(appCtx)
        if (settings.haUrl.isBlank() || settings.haToken.isBlank()) {
            throw IllegalStateException("Home Assistant not configured")
        }

        val meta = resolveTrackMeta(appCtx, uri)
        val resolvedFilename = resolveUploadFilename(filename, meta)

        val wasRunning = StreamServer.isRunning()
        StreamServer.start(appCtx)
        val streamId = StreamServer.register(appCtx, uri, meta.mimeType, meta.size)
        try {
            val streamUrl = StreamServer.urlFor(appCtx, streamId)
                ?: throw IllegalStateException("No Wi-Fi LAN IP address available")
            val result = HaClient.saveTrack(
                haUrl = settings.haUrl,
                token = settings.haToken,
                streamUrl = streamUrl,
                filename = resolvedFilename,
                folder = folder,
            )
            return UploadTrackResult(
                saved = result.saved,
                skipped = result.skipped,
                folder = folder,
                filename = resolvedFilename,
            )
        } finally {
            StreamServer.unregister(streamId)
            if (!wasRunning && !isActive) {
                StreamServer.stop()
            }
        }
    }

    suspend fun sendPlaylist(
        context: Context,
        uris: List<String>,
        folder: String,
        onProgress: (UploadProgress) -> Unit,
    ): UploadPlaylistResult {
        val appCtx = context.applicationContext
        val settings = CastSettingsStore.load(appCtx)
        if (settings.haUrl.isBlank() || settings.haToken.isBlank()) {
            throw IllegalStateException("Home Assistant not configured")
        }

        val total = uris.size
        var saved = 0
        var skipped = 0
        var failed = 0

        val items = if (uris.isNotEmpty()) {
            runCatching { TrackSource.mediaItemsFor(appCtx, uris) }.getOrNull()
        } else {
            null
        }

        val wasRunning = StreamServer.isRunning()
        if (!wasRunning) {
            StreamServer.start(appCtx)
        }
        try {
            for ((index, uri) in uris.withIndex()) {
                val title = items?.getOrNull(index)?.mediaMetadata?.title?.toString()
                    ?.takeIf { it.isNotBlank() }
                    ?: uri.substringAfterLast('/')
                onProgress(
                    UploadProgress(
                        done = index,
                        total = total,
                        currentTitle = title,
                        failed = failed,
                    ),
                )
                try {
                    val res = sendTrack(appCtx, uri, folder, null)
                    if (res.saved) {
                        saved += 1
                    } else if (res.skipped) {
                        skipped += 1
                    }
                } catch (_: Throwable) {
                    failed += 1
                }
                onProgress(
                    UploadProgress(
                        done = index + 1,
                        total = total,
                        currentTitle = title,
                        failed = failed,
                    ),
                )
            }
        } finally {
            if (!wasRunning && !isActive) {
                StreamServer.stop()
            }
        }

        return UploadPlaylistResult(
            total = total,
            saved = saved,
            skipped = skipped,
            failed = failed,
        )
    }

    private suspend fun playCurrentTrackLocked(context: Context) {
        val item = queue.getOrNull(currentIndex) ?: return
        val uri = item.localConfiguration?.uri?.toString()
            ?: throw IllegalStateException("Queue item has no URI")
        val settings = CastSettingsStore.load(context)
        if (settings.haUrl.isBlank() || settings.haToken.isBlank()) {
            throw IllegalStateException("Home Assistant not configured")
        }

        val meta = resolveTrackMeta(context, uri)
        val newStreamId = StreamServer.register(context, uri, meta.mimeType, meta.size)
        val oldStreamId = currentStreamId
        currentStreamId = newStreamId
        if (oldStreamId != null && oldStreamId != newStreamId) {
            StreamServer.unregister(oldStreamId)
        }

        val streamUrl = StreamServer.urlFor(context, newStreamId)
            ?: throw IllegalStateException("No Wi-Fi LAN IP address available")

        val title = item.mediaMetadata.title?.toString()?.takeIf { it.isNotBlank() }
            ?: meta.title
            ?: meta.displayName
        val artist = item.mediaMetadata.artist?.toString()?.takeIf { it.isNotBlank() }
            ?: meta.artist

        try {
            HaClient.playMedia(settings.haUrl, settings.haToken, streamUrl, title, artist)
        } catch (t: Throwable) {
            connected = false
            lastError = t.message ?: "Failed to stream track to Home Assistant"
            onCastState?.invoke(castStateLocked(context))
            throw t
        }

        hasStartedCurrentTrack = true
        trackStartedAtMs = System.currentTimeMillis()
        isPlaying = true
        currentPositionMs = 0L
        if (meta.durationMs > 0L) {
            durationMs = meta.durationMs
        }
        connected = true
        lastError = null

        val snap = snapshotLocked()
        CastService.update(context, title, true)
        PlayerWidget.onPlayerState(context, snap)
        onPlayerState?.invoke(snap)
        onCastState?.invoke(castStateLocked(context))
    }

    private fun startPollingLocked(context: Context) {
        pollingJob?.cancel()
        pollingJob = App.scope.launch {
            var tick = 0
            while (coroutineContext.isActive && isActive) {
                delay(POLL_INTERVAL_MS)
                if (!isActive) break
                tick += 1

                val settings = CastSettingsStore.load(context)
                if (settings.haUrl.isBlank() || settings.haToken.isBlank()) continue

                val shouldRefresh = stateMutex.withLock {
                    val nearEnd = durationMs > 0L && isPlaying && (durationMs - currentPositionMs) <= END_REFRESH_WINDOW_MS
                    nearEnd || (tick % 2 == 0)
                }
                if (shouldRefresh) {
                    runCatching { HaClient.refreshStatus(settings.haUrl, settings.haToken) }
                }

                val statusResult = runCatching { HaClient.getStatus(settings.haUrl, settings.haToken) }
                statusResult.onFailure { t ->
                    stateMutex.withLock {
                        if (!isActive) return@withLock
                        connected = false
                        lastError = t.message ?: "Unable to reach Home Assistant"
                        onCastState?.invoke(castStateLocked(context))
                    }
                }.onSuccess { status ->
                    stateMutex.withLock {
                        if (!isActive) return@withLock
                        connected = true
                        btConnected = status.btConnected
                        volume = status.volume
                        maxVolume = status.maxVolume
                        lastError = null

                        val statusDurationMs = status.duration?.let { (it * 1000.0).toLong().coerceAtLeast(0L) }
                        if (statusDurationMs != null && statusDurationMs > 0L) {
                            durationMs = statusDurationMs
                        }

                        val inGraceWindow = (System.currentTimeMillis() - trackStartedAtMs) < START_GRACE_MS
                        if (status.state != "idle") {
                            status.timePos?.let {
                                currentPositionMs = (it * 1000.0).toLong().coerceAtLeast(0L)
                            }
                        }

                        if (!inGraceWindow) {
                            when {
                                hasStartedCurrentTrack && status.state == "idle" && isPlaying -> {
                                    runCatching { advanceOnTrackEndLocked(context) }
                                        .onFailure { t ->
                                            isPlaying = false
                                            lastError = t.message ?: "Failed to advance track"
                                            CastService.update(context, currentTitleLocked(), false)
                                        }
                                }
                                status.state == "paused" && isPlaying -> {
                                    isPlaying = false
                                    val snap = snapshotLocked()
                                    CastService.update(context, currentTitleLocked(), false)
                                    PlayerWidget.onPlayerState(context, snap)
                                }
                                status.state == "playing" && !isPlaying && hasStartedCurrentTrack -> {
                                    isPlaying = true
                                    val snap = snapshotLocked()
                                    CastService.update(context, currentTitleLocked(), true)
                                    PlayerWidget.onPlayerState(context, snap)
                                }
                            }
                        }

                        onPlayerState?.invoke(snapshotLocked())
                        onCastState?.invoke(castStateLocked(context))
                    }
                }
            }
        }
    }

    private suspend fun advanceOnTrackEndLocked(context: Context) {
        if (queue.isEmpty()) {
            stopAtEndLocked(context)
            return
        }

        if (repeatMode == Player.REPEAT_MODE_ONE) {
            currentPositionMs = 0L
            playCurrentTrackLocked(context)
            return
        }

        if (shuffleModeEnabled) {
            shuffleVisited.add(currentIndex)
            val remaining = queue.indices.filter { it !in shuffleVisited }
            if (remaining.isNotEmpty()) {
                currentIndex = remaining.random()
                currentPositionMs = 0L
                durationMs = 0L
                playCurrentTrackLocked(context)
                return
            }
            if (repeatMode == Player.REPEAT_MODE_ALL) {
                shuffleVisited.clear()
                val candidates = if (queue.size > 1) {
                    queue.indices.filter { it != currentIndex }
                } else {
                    queue.indices.toList()
                }
                currentIndex = candidates.random()
                currentPositionMs = 0L
                durationMs = 0L
                playCurrentTrackLocked(context)
                return
            }
            stopAtEndLocked(context)
            return
        }

        if (currentIndex + 1 < queue.size) {
            currentIndex += 1
            currentPositionMs = 0L
            durationMs = 0L
            playCurrentTrackLocked(context)
        } else if (repeatMode == Player.REPEAT_MODE_ALL) {
            currentIndex = 0
            currentPositionMs = 0L
            durationMs = 0L
            playCurrentTrackLocked(context)
        } else {
            stopAtEndLocked(context)
        }
    }

    private fun stopAtEndLocked(context: Context) {
        isPlaying = false
        hasStartedCurrentTrack = false
        currentPositionMs = 0L
        val snap = snapshotLocked()
        CastService.update(context, currentTitleLocked(), false)
        PlayerWidget.onPlayerState(context, snap)
        onPlayerState?.invoke(snap)
        onCastState?.invoke(castStateLocked(context))
    }

    private suspend fun stopRemoteQuietly(context: Context) {
        val settings = CastSettingsStore.load(context)
        if (settings.haUrl.isNotBlank() && settings.haToken.isNotBlank()) {
            runCatching { HaClient.stop(settings.haUrl, settings.haToken) }
        }
    }

    private fun currentTitleLocked(): String? =
        queue.getOrNull(currentIndex)?.mediaMetadata?.title?.toString()?.takeIf { it.isNotBlank() }

    private fun snapshotLocked(): PlayerController.Snapshot {
        val item = queue.getOrNull(currentIndex)
        return PlayerController.Snapshot(
            mediaId = item?.mediaId?.takeIf { it.isNotEmpty() },
            uri = item?.localConfiguration?.uri?.toString(),
            title = item?.mediaMetadata?.title?.toString(),
            artist = (item?.mediaMetadata?.artist ?: item?.mediaMetadata?.albumArtist)?.toString(),
            currentPosition = currentPositionMs,
            duration = durationMs,
            isPlaying = isPlaying,
            shuffleModeEnabled = shuffleModeEnabled,
            repeatMode = repeatMode,
            queueLength = queue.size,
            currentIndex = if (queue.isEmpty()) 0 else currentIndex.coerceIn(0, queue.lastIndex),
        )
    }

    private fun castStateLocked(context: Context): CastState {
        val settings = CastSettingsStore.load(context)
        return CastState(
            outputTarget = if (isActive) CastSettingsStore.TARGET_H30 else CastSettingsStore.TARGET_PHONE,
            haUrl = settings.haUrl,
            hasToken = settings.haToken.isNotBlank(),
            connected = if (isActive) connected else false,
            btConnected = btConnected,
            volume = volume,
            maxVolume = maxVolume,
            error = lastError,
        )
    }

    private suspend fun resolveTrackMeta(context: Context, uriString: String): TrackMeta {
        val parsed = runCatching { Uri.parse(uriString) }.getOrNull()
        var title: String? = null
        var artist: String? = null
        var displayName: String? = null
        var mimeType: String? = parsed?.let { runCatching { context.contentResolver.getType(it) }.getOrNull() }
        var size: Long? = null
        var durationMs = 0L

        if (parsed != null) {
            runCatching {
                context.contentResolver.query(
                    parsed,
                    arrayOf(
                        OpenableColumns.DISPLAY_NAME,
                        OpenableColumns.SIZE,
                        MediaStore.Audio.Media.TITLE,
                        MediaStore.Audio.Media.ARTIST,
                        MediaStore.Audio.Media.MIME_TYPE,
                        MediaStore.Audio.Media.DURATION,
                    ),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        val titleIdx = cursor.getColumnIndex(MediaStore.Audio.Media.TITLE)
                        val artistIdx = cursor.getColumnIndex(MediaStore.Audio.Media.ARTIST)
                        val mimeIdx = cursor.getColumnIndex(MediaStore.Audio.Media.MIME_TYPE)
                        val durIdx = cursor.getColumnIndex(MediaStore.Audio.Media.DURATION)
                        if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                            displayName = cursor.getString(nameIdx)?.takeIf { it.isNotBlank() }
                        }
                        if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                            size = cursor.getLong(sizeIdx).takeIf { it > 0L }
                        }
                        if (titleIdx >= 0 && !cursor.isNull(titleIdx)) {
                            title = cursor.getString(titleIdx)?.takeIf { it.isNotBlank() }
                        }
                        if (artistIdx >= 0 && !cursor.isNull(artistIdx)) {
                            artist = cursor.getString(artistIdx)?.takeIf { it.isNotBlank() && it != "<unknown>" }
                        }
                        if (mimeIdx >= 0 && !cursor.isNull(mimeIdx)) {
                            mimeType = cursor.getString(mimeIdx)?.takeIf { it.isNotBlank() } ?: mimeType
                        }
                        if (durIdx >= 0 && !cursor.isNull(durIdx)) {
                            durationMs = cursor.getLong(durIdx).coerceAtLeast(0L)
                        }
                    }
                }
            }
        }

        if (displayName == null || size == null) {
            val matched = runCatching {
                TrackSource.listTracks(context).firstOrNull { it.uri == uriString }
            }.getOrNull()
            if (matched != null) {
                if (displayName == null) displayName = matched.displayName.takeIf { it.isNotBlank() }
                if (size == null) size = matched.size.takeIf { it > 0L }
                if (title == null) title = matched.title.takeIf { it.isNotBlank() }
                if (artist == null) artist = matched.artist?.takeIf { it.isNotBlank() }
                if (mimeType == null) mimeType = matched.mimeType
                if (durationMs <= 0L) durationMs = matched.durationMs
            }
        }

        return TrackMeta(
            title = title,
            artist = artist,
            displayName = displayName,
            mimeType = mimeType,
            size = size,
            durationMs = durationMs,
        )
    }

    private fun resolveUploadFilename(requested: String?, meta: TrackMeta): String {
        val raw = requested?.trim()?.takeIf { it.isNotBlank() }
            ?: meta.displayName?.trim()?.takeIf { it.isNotBlank() }
            ?: meta.title?.trim()?.takeIf { it.isNotBlank() }
            ?: "track.mp3"
        val cleaned = raw.replace('/', '_').replace('\\', '_')
        if (cleaned.contains('.')) return cleaned
        val ext = when (meta.mimeType?.lowercase()) {
            "audio/mp4", "audio/m4a", "audio/aac", "audio/x-m4a" -> ".m4a"
            "audio/flac", "audio/x-flac" -> ".flac"
            "audio/ogg", "application/ogg" -> ".ogg"
            "audio/opus" -> ".opus"
            "audio/wav", "audio/x-wav" -> ".wav"
            else -> ".mp3"
        }
        return "$cleaned$ext"
    }
}
