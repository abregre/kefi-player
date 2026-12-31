package com.kefi.player

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer

object SleepTimer {

    data class State(val minutes: Int?, val remainingMs: Long, val endOfTrack: Boolean)

    private val handler = Handler(Looper.getMainLooper())
    private val expire = Runnable {
        player?.pause()
        clear()
    }

    private var player: ExoPlayer? = null
    private var minutes: Int? = null
    private var deadlineMs = 0L

    fun attach(target: ExoPlayer) {
        clear()
        player = target
    }

    fun detach() {
        clear()
        player = null
    }

    fun startMinutes(value: Int) {
        clear()
        if (player == null) return
        minutes = value
        deadlineMs = SystemClock.elapsedRealtime() + value * 60_000L
        schedule()
    }

    fun startEndOfTrack() {
        clear()
        player?.pauseAtEndOfMediaItems = true
    }

    fun clear() {
        handler.removeCallbacks(expire)
        minutes = null
        player?.pauseAtEndOfMediaItems = false
    }

    fun onPlaying() {
        if (minutes == null) return
        if (remainingMs() == 0L) clear() else schedule()
    }

    fun onPlayWhenReadyChanged(reason: Int) {
        if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) clear()
    }

    fun state(): State {
        if (minutes != null && remainingMs() == 0L) clear()
        return State(minutes, remainingMs(), player?.pauseAtEndOfMediaItems == true)
    }

    private fun remainingMs(): Long =
        if (minutes == null) 0L else (deadlineMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L)

    private fun schedule() {
        handler.removeCallbacks(expire)
        handler.postDelayed(expire, remainingMs())
    }
}
