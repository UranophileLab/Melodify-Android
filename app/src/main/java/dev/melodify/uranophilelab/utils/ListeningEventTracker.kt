package dev.melodify.uranophilelab.utils

import android.content.Context
import java.util.Calendar
import java.util.UUID

/**
 * Local playback session helper (no remote telemetry or user tracking is sent).
 */
object ListeningEventTracker {
    data class ListeningEvent(
        val eventId: String = UUID.randomUUID().toString(),
        val userId: String = "",
        val songId: String,
        val playStartTime: Long,
        var playEndTime: Long = 0L,
        var listenDuration: Long = 0L,
        var skipped: Boolean = false,
        var skipTime: Long = 0L,
        var completed: Boolean = false,
        var replayed: Boolean = false,
        var liked: Boolean = false,
        var addedToPlaylist: Boolean = false,
        var shared: Boolean = false,
        val hourOfDay: Int,
        val dayOfWeek: Int,
        val device: String = "",
        val source: String = "recommendation",
        var score: Double = 0.0
    )

    private var currentEvent: ListeningEvent? = null
    private var songDurationSeconds: Long = 0L

    fun onTrackStarted(context: Context, songId: String, durationSeconds: Long, source: String = "recommendation") {
        val calendar = Calendar.getInstance()
        songDurationSeconds = durationSeconds

        currentEvent = ListeningEvent(
            songId = songId,
            playStartTime = System.currentTimeMillis() / 1000,
            hourOfDay = calendar.get(Calendar.HOUR_OF_DAY),
            dayOfWeek = calendar.get(Calendar.DAY_OF_WEEK),
            source = source
        )
    }

    fun updateDuration(durationSeconds: Long) {
        if (durationSeconds > 0) {
            songDurationSeconds = durationSeconds
        }
    }

    fun onTrackLiked(songId: String) {
        currentEvent?.takeIf { it.songId == songId }?.let {
            it.liked = true
        }
    }

    fun onTrackReplayed(songId: String) {
        currentEvent?.takeIf { it.songId == songId }?.let {
            it.replayed = true
        }
    }

    fun onTrackAddedToPlaylist(songId: String) {
        currentEvent?.takeIf { it.songId == songId }?.let {
            it.addedToPlaylist = true
        }
    }

    fun onTrackShared(songId: String) {
        currentEvent?.takeIf { it.songId == songId }?.let {
            it.shared = true
        }
    }

    fun onTrackEnded(context: Context, completed: Boolean, wasSkipped: Boolean, currentPositionMs: Long = 0L) {
        val event = currentEvent ?: return
        val now = System.currentTimeMillis() / 1000
        event.playEndTime = now
        event.listenDuration = (now - event.playStartTime).coerceAtLeast(0L)
        event.completed = completed
        event.skipped = wasSkipped
        event.skipTime = if (wasSkipped) {
            if (currentPositionMs > 0) currentPositionMs / 1000 else event.listenDuration
        } else {
            0L
        }
        event.score = calculateImplicitScore(event, songDurationSeconds)
        currentEvent = null
    }

    fun calculateImplicitScore(event: ListeningEvent, totalSongDuration: Long): Double {
        if (event.liked || event.replayed || event.addedToPlaylist || event.shared) {
            return 3.0
        }

        if (event.completed) {
            return 2.0
        }

        val listenRatio = if (totalSongDuration > 0) event.listenDuration.toDouble() / totalSongDuration else 0.0
        if (listenRatio >= 0.9) {
            return 2.0
        }

        if (event.skipped) {
            val skipSec = event.skipTime
            return when {
                skipSec < 15 -> -1.0
                skipSec in 15..30 -> 0.0
                listenRatio > 0.5 -> 1.0
                else -> -0.5
            }
        }

        if (listenRatio > 0.5) {
            return 1.0
        }

        return 0.0
    }

    fun flushOfflineQueue(context: Context) {
        context.getSharedPreferences("melodify_telemetry", Context.MODE_PRIVATE).edit().clear().apply()
        context.getSharedPreferences("melodify_user_prefs", Context.MODE_PRIVATE).edit().remove("user_guid").apply()
    }
}
