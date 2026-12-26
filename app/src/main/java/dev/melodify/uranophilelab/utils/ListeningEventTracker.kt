package dev.melodify.uranophilelab.utils

import android.content.Context
import dev.melodify.uranophilelab.records.SongResponse
import java.util.Calendar
import java.util.UUID

/**
 * Local playback & engagement signal tracker (no remote telemetry is sent).
 * Feeds every implicit and explicit signal into [TasteProfileStore] so recommendations
 * continuously adapt to what the user completes, replays, skips, likes, shares, or saves.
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

    private const val REPLAY_WINDOW_MS = 10L * 60L * 1000L // 10 minutes

    @Volatile
    private var currentEvent: ListeningEvent? = null
    @Volatile
    private var currentSong: SongResponse.Song? = null
    @Volatile
    private var songDurationSeconds: Long = 0L
    @Volatile
    private var lastEndedSongId: String? = null
    @Volatile
    private var lastEndedAtMs: Long = 0L

    fun onTrackStarted(context: Context, songId: String, durationSeconds: Long, source: String = "recommendation") {
        val calendar = Calendar.getInstance()
        val nowMs = System.currentTimeMillis()

        // Flush any dangling previous event cleanly as a partial listen rather than losing it
        currentEvent?.takeIf { it.songId != songId }?.let { dangling ->
            val listenSec = (nowMs / 1000L - dangling.playStartTime).coerceAtLeast(0L)
            if (listenSec >= 10L) {
                commitEventToProfile(context.applicationContext, dangling, currentSong, listenSec, completed = false, wasSkipped = false, skipTimeSec = 0L)
            }
        }

        songDurationSeconds = durationSeconds

        val metaSong = MusicPlayerManager.CURRENT_TRACK?.data?.firstOrNull()?.takeIf { it.id == songId }
        if (metaSong != null) {
            currentSong = metaSong
            TasteProfileStore.mutate(context.applicationContext) { profile ->
                TasteProfileEngine.recordSongMetadata(profile, metaSong, nowMs)
            }
        } else {
            currentSong = null
        }

        val isAutoReplay = songId == lastEndedSongId && (nowMs - lastEndedAtMs) in 0L..REPLAY_WINDOW_MS

        currentEvent = ListeningEvent(
            songId = songId,
            playStartTime = nowMs / 1000L,
            replayed = isAutoReplay,
            hourOfDay = calendar.get(Calendar.HOUR_OF_DAY),
            dayOfWeek = calendar.get(Calendar.DAY_OF_WEEK),
            source = source
        )
    }

    /**
     * Attaches full metadata to the active track if it arrived asynchronously after playback began.
     */
    fun updateCurrentSongMetadata(song: SongResponse.Song) {
        val songId = song.id ?: return
        if (currentEvent?.songId == songId || currentSong?.id == songId || currentEvent == null) {
            currentSong = song
        }
        TasteProfileStore.mutate { profile ->
            TasteProfileEngine.recordSongMetadata(profile, song)
        }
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
        val meta = currentSong?.takeIf { it.id == songId }
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        TasteProfileStore.mutate { profile ->
            TasteProfileEngine.applySignal(profile, buildMetadataSignal(songId, meta, hour, liked = true))
        }
        RecommendationManager.invalidateHomeCache()
    }

    fun onTrackUnliked(songId: String) {
        currentEvent?.takeIf { it.songId == songId }?.let {
            it.liked = false
        }
        TasteProfileStore.mutate { profile ->
            TasteProfileEngine.applyUnlike(profile, songId)
        }
        RecommendationManager.invalidateHomeCache()
    }

    fun onTrackReplayed(songId: String) {
        currentEvent?.takeIf { it.songId == songId }?.let {
            it.replayed = true
        }
        val meta = currentSong?.takeIf { it.id == songId }
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        TasteProfileStore.mutate { profile ->
            TasteProfileEngine.applySignal(profile, buildMetadataSignal(songId, meta, hour, replayed = true))
        }
    }

    fun onTrackAddedToPlaylist(songId: String) {
        currentEvent?.takeIf { it.songId == songId }?.let {
            it.addedToPlaylist = true
        }
        val meta = currentSong?.takeIf { it.id == songId }
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        TasteProfileStore.mutate { profile ->
            TasteProfileEngine.applySignal(profile, buildMetadataSignal(songId, meta, hour, addedToPlaylist = true))
        }
        RecommendationManager.invalidateHomeCache()
    }

    fun onTrackShared(songId: String) {
        currentEvent?.takeIf { it.songId == songId }?.let {
            it.shared = true
        }
        val meta = currentSong?.takeIf { it.id == songId }
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        TasteProfileStore.mutate { profile ->
            TasteProfileEngine.applySignal(profile, buildMetadataSignal(songId, meta, hour, shared = true))
        }
    }

    fun onTrackEnded(context: Context, completed: Boolean, wasSkipped: Boolean, currentPositionMs: Long = 0L) {
        val event = currentEvent ?: return
        val nowMs = System.currentTimeMillis()
        val nowSec = nowMs / 1000L
        event.playEndTime = nowSec
        event.listenDuration = (nowSec - event.playStartTime).coerceAtLeast(0L)
        event.completed = completed
        event.skipped = wasSkipped
        event.skipTime = if (wasSkipped) {
            if (currentPositionMs > 0) currentPositionMs / 1000L else event.listenDuration
        } else {
            0L
        }
        event.score = calculateImplicitScore(event, songDurationSeconds)

        val meta = currentSong?.takeIf { it.id == event.songId }
            ?: MusicPlayerManager.CURRENT_TRACK?.data?.firstOrNull()?.takeIf { it.id == event.songId }

        commitEventToProfile(
            context = context.applicationContext,
            event = event,
            song = meta,
            listenSec = event.listenDuration,
            completed = completed,
            wasSkipped = wasSkipped,
            skipTimeSec = event.skipTime
        )

        lastEndedSongId = event.songId
        lastEndedAtMs = nowMs
        currentEvent = null
        currentSong = null
    }

    private fun commitEventToProfile(
        context: Context,
        event: ListeningEvent,
        song: SongResponse.Song?,
        listenSec: Long,
        completed: Boolean,
        wasSkipped: Boolean,
        skipTimeSec: Long
    ) {
        val effectiveDuration = if (songDurationSeconds > 0L) {
            songDurationSeconds
        } else {
            song?.duration?.toLong() ?: 0L
        }

        val input = SignalInput(
            songId = event.songId,
            title = song?.let { TasteProfileEngine.songTitle(it) }.orEmpty(),
            artistNames = song?.let { TasteProfileEngine.allArtistNames(it) }.orEmpty(),
            primaryArtistId = song?.artists?.primary?.firstOrNull()?.id,
            language = song?.language.orEmpty(),
            year = song?.year.orEmpty(),
            albumId = song?.album?.id,
            label = song?.label.orEmpty(),
            imageUrl = song?.image?.lastOrNull()?.url.orEmpty(),
            durationSec = effectiveDuration,
            listenSec = listenSec,
            completed = completed,
            skipped = wasSkipped,
            skipTimeSec = skipTimeSec,
            replayed = event.replayed,
            liked = event.liked,
            addedToPlaylist = event.addedToPlaylist,
            shared = event.shared,
            hourOfDay = event.hourOfDay
        )

        TasteProfileStore.mutate(context) { profile ->
            TasteProfileEngine.applySignal(profile, input)
        }
    }

    private fun buildMetadataSignal(
        songId: String,
        song: SongResponse.Song?,
        hourOfDay: Int,
        liked: Boolean = false,
        replayed: Boolean = false,
        addedToPlaylist: Boolean = false,
        shared: Boolean = false
    ): SignalInput {
        return SignalInput(
            songId = songId,
            title = song?.let { TasteProfileEngine.songTitle(it) }.orEmpty(),
            artistNames = song?.let { TasteProfileEngine.allArtistNames(it) }.orEmpty(),
            primaryArtistId = song?.artists?.primary?.firstOrNull()?.id,
            language = song?.language.orEmpty(),
            year = song?.year.orEmpty(),
            albumId = song?.album?.id,
            label = song?.label.orEmpty(),
            imageUrl = song?.image?.lastOrNull()?.url.orEmpty(),
            liked = liked,
            replayed = replayed,
            addedToPlaylist = addedToPlaylist,
            shared = shared,
            hourOfDay = hourOfDay
        )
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
