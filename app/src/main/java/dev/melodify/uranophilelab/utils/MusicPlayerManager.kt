package dev.melodify.uranophilelab.utils

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.database.ExoDatabaseProvider
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.palette.graphics.Palette
import com.google.gson.Gson
import dev.melodify.uranophilelab.BaseApplicationClass
import dev.melodify.uranophilelab.R
import dev.melodify.uranophilelab.activities.MusicOverviewActivity
import dev.melodify.uranophilelab.network.ApiManager
import dev.melodify.uranophilelab.network.utility.RequestNetwork
import dev.melodify.uranophilelab.records.SongResponse
import dev.melodify.uranophilelab.model.history.SongHistoryItem
import dev.melodify.uranophilelab.services.NotificationReceiver
import dev.melodify.uranophilelab.widgets.WidgetPlayerProvider
import com.bumptech.glide.Glide
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.transition.Transition
import java.io.File

@OptIn(UnstableApi::class)
object MusicPlayerManager {
    private const val TAG = "MusicPlayerManager"

    const val CHANNEL_ID_1: String = "channel_1"
    const val ACTION_NEXT: String = "next"
    const val ACTION_PREV: String = "prev"
    const val ACTION_PLAY: String = "play"

    var CURRENT_TRACK: SongResponse? = null
    var player: ExoPlayer? = null
    private var musicServiceRef: java.lang.ref.WeakReference<dev.melodify.uranophilelab.services.MusicService>? = null
    var musicService: dev.melodify.uranophilelab.services.MusicService?
        get() = musicServiceRef?.get()
        set(value) {
            musicServiceRef = value?.let { java.lang.ref.WeakReference(it) }
        }
    private var mediaSession: MediaSessionCompat? = null
    var latestNotification: android.app.Notification? = null

    var TRACK_QUALITY: String? = "320kbps"
    var PLAYBACK_SPEED: Float = 1.0f
    var isTrackDownloaded: Boolean = false
    var trackQueue: MutableList<String?>? = ArrayList()
    var track_position: Int = -1

    fun setPlaybackSpeed(speed: Float) {
        PLAYBACK_SPEED = speed
        player?.playbackParameters = androidx.media3.common.PlaybackParameters(speed)
    }

    var MUSIC_TITLE: String? = ""
    var MUSIC_DESCRIPTION: String? = ""
    var IMAGE_URL: String? = ""
    var MUSIC_ID: String? = ""
    var SONG_URL: String? = ""

    var IMAGE_BG_COLOR: Int = Color.argb(255, 25, 20, 20)
    var TEXT_ON_IMAGE_COLOR: Int = IMAGE_BG_COLOR xor 0x00FFFFFF
    var TEXT_ON_IMAGE_COLOR1: Int = IMAGE_BG_COLOR xor 0x00FFFFFF

    private val mainHandler = Handler(Looper.getMainLooper())
    private val notificationRefreshRunnable = Runnable {
        showNotification()
        updateWidget()
    }
    @Volatile
    private var playRequestGeneration: Long = 0L
    @Volatile
    private var isTransitioningToNextTrack: Boolean = false

    var appContext: Context? = null
    private var simpleCache: SimpleCache? = null
    private var sharedPreferenceManager: SharedPreferenceManager? = null
    private var notificationTarget: CustomTarget<Bitmap>? = null

    @OptIn(UnstableApi::class)
    fun init(context: Context) {
        if (appContext != null) return
        val ctx = context.applicationContext
        appContext = ctx
        sharedPreferenceManager = SharedPreferenceManager.getInstance(ctx)
        val savedStreamQuality = sharedPreferenceManager?.getStreamQuality()
        TRACK_QUALITY = if (!savedStreamQuality.isNullOrBlank() && savedStreamQuality != "auto") {
            savedStreamQuality
        } else {
            sharedPreferenceManager?.trackQuality?.takeIf { it.isNotBlank() } ?: "320kbps"
        }
        EqualizerManager.init(ctx)

        val localCache = try {
            val cacheDir = File(ctx.cacheDir, "audio_cache")
            if (!cacheDir.exists()) cacheDir.mkdirs()
            val databaseProvider = ExoDatabaseProvider(ctx)
            val cacheSize = (100 * 1024 * 1024).toLong() // 100 MB
            val cacheEvictor = LeastRecentlyUsedCacheEvictor(cacheSize)
            SimpleCache(cacheDir, cacheEvictor, databaseProvider)
        } catch (e: Exception) {
            Log.e(TAG, "Error creating SimpleCache", e)
            null
        }
        simpleCache = localCache

        val httpDataSourceFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(Util.getUserAgent(ctx, "AudioCachingApp"))
            .setConnectTimeoutMs(15000)
            .setReadTimeoutMs(15000)
            .setAllowCrossProtocolRedirects(true)

        val mediaSourceFactory = if (localCache != null) {
            val cacheDataSourceFactory = CacheDataSource.Factory()
                .setCache(localCache)
                .setUpstreamDataSourceFactory(httpDataSourceFactory)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
            DefaultMediaSourceFactory(cacheDataSourceFactory)
        } else {
            DefaultMediaSourceFactory(httpDataSourceFactory)
        }

        player = ExoPlayer.Builder(ctx)
            .setMediaSourceFactory(mediaSourceFactory)
            .setHandleAudioBecomingNoisy(true)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                true
            )
            .build()

        player?.audioSessionId?.let { sessionId ->
            if (sessionId != C.AUDIO_SESSION_ID_UNSET) {
                EqualizerManager.attachAudioSession(sessionId)
            }
        }

        player?.addListener(object : Player.Listener {
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                Log.i(TAG, "Audio session ID changed to: $audioSessionId")
                EqualizerManager.attachAudioSession(audioSessionId)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                Log.i(TAG, "Player state changed to: ${getStateString(playbackState)}")
                when (playbackState) {
                    Player.STATE_READY -> {
                        player?.audioSessionId?.let { sessionId ->
                            if (sessionId != C.AUDIO_SESSION_ID_UNSET) {
                                EqualizerManager.attachAudioSession(sessionId)
                            }
                        }
                        val durSec = (player?.duration ?: 0L) / 1000
                        if (durSec > 0) {
                            ListeningEventTracker.updateDuration(durSec)
                        }
                        player?.play()
                        updateWidget()
                    }
                    Player.STATE_ENDED -> {
                        val currentPos = player?.currentPosition ?: 0L
                        val duration = player?.duration ?: C.TIME_UNSET
                        appContext?.let { ctx ->
                            ListeningEventTracker.onTrackEnded(
                                ctx,
                                completed = true,
                                wasSkipped = false,
                                currentPositionMs = currentPos
                            )
                        }
                        if (duration > 0L && currentPos < duration - 2000L) {
                            Log.w(TAG, "STATE_ENDED fired before reported duration (pos: $currentPos, dur: $duration). Advancing queue anyway.")
                        }
                        if (SleepTimerManager.finishEndOfTrackNow()) {
                            isTransitioningToNextTrack = false
                            return
                        }
                        val p = player
                        if (p != null && p.repeatMode == Player.REPEAT_MODE_ONE) {
                            isTransitioningToNextTrack = false
                            p.seekTo(0)
                            p.play()
                            return
                        }
                        isTransitioningToNextTrack = true
                        nextTrack(fromCompletion = true)
                    }
                    else -> {
                        updateWidget()
                    }
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                Log.i(TAG, "Player isPlaying changed to: $isPlaying")
                if (isPlaying) {
                    isTransitioningToNextTrack = false
                }
                showNotification(if (isPlaying) R.drawable.baseline_pause_24 else R.drawable.play_arrow_24px)
                updateWidget()
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.e(TAG, "Player error: ${error.message}", error)
                isTransitioningToNextTrack = false
                appContext?.let { errCtx ->
                    mainHandler.post {
                        android.widget.Toast.makeText(errCtx, "Playback error: ${error.localizedMessage ?: "Unable to play track"}", android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            }
        })

        mediaSession = MediaSessionCompat(ctx, TAG).apply {
            setFlags(MediaSessionCompat.FLAG_HANDLES_MEDIA_BUTTONS or MediaSessionCompat.FLAG_HANDLES_TRANSPORT_CONTROLS)
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() { player?.play(); showNotification() }
                override fun onPause() { player?.pause(); showNotification() }
                override fun onSkipToNext() { nextTrack() }
                override fun onSkipToPrevious() { prevTrack() }
                override fun onSeekTo(pos: Long) {
                    player?.seekTo(pos)
                    showNotification()
                }
            })
            isActive = true
        }

        createNotificationChannel()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID_1, "Media Controls",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply { description = "Notifications for media playback" }
            val notificationManager = appContext?.getSystemService(NotificationManager::class.java)
            notificationManager?.createNotificationChannel(channel)
        }
    }

    private val prefs: SharedPreferenceManager?
        get() = sharedPreferenceManager ?: appContext?.let { SharedPreferenceManager.getInstance(it) }

    fun setTrackQuality(quality: String?, preferences: SharedPreferenceManager? = prefs) {
        TRACK_QUALITY = quality
        preferences?.trackQuality = quality
    }

    fun setMusicDetails(image: String?, title: String?, description: String?, id: String?) {
        image?.let { IMAGE_URL = it }
        title?.let { MUSIC_TITLE = it }
        description?.let { MUSIC_DESCRIPTION = it }
        MUSIC_ID = id
        Log.i(TAG, "setMusicDetails: $MUSIC_TITLE - ID: $MUSIC_ID")

        if (!id.isNullOrBlank() && !title.isNullOrBlank() && !title.equals("loading...", ignoreCase = true)) {
            val rawArtist = description?.split("|")?.firstOrNull()?.trim() ?: description ?: ""
            val artistName = if (rawArtist.contains("plays", ignoreCase = true)) "" else rawArtist
            prefs?.addSongToHistory(
                SongHistoryItem(
                    id = id,
                    title = title,
                    artist = artistName,
                    imageUrl = image
                )
            )
        }

        updateWidget()
    }

    fun cancelNotification() {
        val notificationManager = appContext?.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        notificationManager?.cancel(1)
    }

    fun updateWidget() {
        appContext?.let { WidgetPlayerProvider.updateAllWidgets(it) }
    }

    fun getDownloadUrl(downloadUrlList: MutableList<SongResponse.DownloadUrl?>?): String {
        if (downloadUrlList.isNullOrEmpty()) return ""
        var bestUrl = ""
        val targetQuality = TRACK_QUALITY?.trim() ?: "320kbps"
        for (downloadUrl in downloadUrlList) {
            val url = downloadUrl?.url?.trim() ?: continue
            val quality = downloadUrl.quality?.trim() ?: ""
            if (quality.equals(targetQuality, ignoreCase = true) ||
                quality.replace("kbps", "", ignoreCase = true).equals(targetQuality.replace("kbps", "", ignoreCase = true), ignoreCase = true)) {
                if (url.startsWith("https:", ignoreCase = true)) return url
                bestUrl = url
            }
        }
        if (bestUrl.isNotEmpty()) {
            return bestUrl.replaceFirst(Regex("^http://", RegexOption.IGNORE_CASE), "https://")
        }
        val lastUrl = downloadUrlList.lastOrNull()?.url?.trim() ?: return ""
        return lastUrl.replaceFirst(Regex("^http://", RegexOption.IGNORE_CASE), "https://")
    }

    fun showNotification(playPauseButton: Int = if (player?.isPlaying == true) R.drawable.baseline_pause_24 else R.drawable.play_arrow_24px) {
        val ctx = appContext ?: return
        if (MUSIC_ID.isNullOrEmpty() || MUSIC_TITLE.isNullOrEmpty()) return

        val isPlayingNow = playPauseButton != R.drawable.play_arrow_24px
        val position = player?.currentPosition ?: 0
        val state = PlaybackStateCompat.Builder()
            .setActions(PlaybackStateCompat.ACTION_PLAY or PlaybackStateCompat.ACTION_PAUSE or
                        PlaybackStateCompat.ACTION_SKIP_TO_NEXT or PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
                        PlaybackStateCompat.ACTION_SEEK_TO)
            .setState(
                if (isPlayingNow) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED,
                position,
                if (isPlayingNow) PLAYBACK_SPEED else 0f
            )
            .build()
        mediaSession?.setPlaybackState(state)

        val playerDuration = player?.duration
        val duration = if (playerDuration != null && playerDuration > 0) playerDuration else -1L
        val metadata = MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, MUSIC_TITLE)
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, MUSIC_DESCRIPTION)
            .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, duration)
            .build()
        mediaSession?.setMetadata(metadata)

        val reqCode = MUSIC_ID.hashCode()
        val intent = Intent(ctx, MusicOverviewActivity::class.java).apply {
            putExtra("id", MUSIC_ID)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val contentIntent = PendingIntent.getActivity(ctx, reqCode, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        val prevIntent = PendingIntent.getBroadcast(ctx, ACTION_PREV.hashCode(), Intent(ctx, NotificationReceiver::class.java).setAction(ACTION_PREV), PendingIntent.FLAG_IMMUTABLE)
        val playIntent = PendingIntent.getBroadcast(ctx, ACTION_PLAY.hashCode(), Intent(ctx, NotificationReceiver::class.java).setAction(ACTION_PLAY), PendingIntent.FLAG_IMMUTABLE)
        val nextIntent = PendingIntent.getBroadcast(ctx, ACTION_NEXT.hashCode(), Intent(ctx, NotificationReceiver::class.java).setAction(ACTION_NEXT), PendingIntent.FLAG_IMMUTABLE)

        val builder = NotificationCompat.Builder(ctx, CHANNEL_ID_1)
            .setSmallIcon(R.drawable.headphone)
            .setContentTitle(MUSIC_TITLE)
            .setOngoing(playPauseButton != R.drawable.play_arrow_24px)
            .setContentText(MUSIC_DESCRIPTION)
            .setStyle(androidx.media.app.NotificationCompat.MediaStyle().setMediaSession(mediaSession?.sessionToken).setShowActionsInCompactView(0, 1, 2))
            .addAction(R.drawable.skip_previous_24px, "prev", prevIntent)
            .addAction(playPauseButton, "play", playIntent)
            .addAction(R.drawable.skip_next_24px, "next", nextIntent)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(contentIntent)
            .setOnlyAlertOnce(true)

        try {
            if (!IMAGE_URL.isNullOrBlank() && IMAGE_URL != "<shimmer>") {
                notificationTarget?.let { oldTarget ->
                    try {
                        Glide.with(ctx).clear(oldTarget)
                    } catch (e: Exception) {
                        Log.e(TAG, "Error clearing old notification target", e)
                    }
                }
                val target = object : CustomTarget<Bitmap>() {
                    override fun onResourceReady(bitmap: Bitmap, transition: Transition<in Bitmap>?) {
                        try {
                            Palette.from(bitmap).generate { palette ->
                                val textSwatch = palette?.dominantSwatch
                                if (textSwatch != null) {
                                    IMAGE_BG_COLOR = textSwatch.rgb
                                    TEXT_ON_IMAGE_COLOR = textSwatch.titleTextColor
                                    TEXT_ON_IMAGE_COLOR1 = textSwatch.bodyTextColor
                                }
                            }
                            val metadataWithArt = MediaMetadataCompat.Builder()
                                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, MUSIC_TITLE)
                                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, MUSIC_DESCRIPTION)
                                .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, duration)
                                .putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, bitmap)
                                .putBitmap(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON, bitmap)
                                .build()
                            mediaSession?.setMetadata(metadataWithArt)

                            builder.setLargeIcon(bitmap)
                            showBasicNotification(builder, playPauseButton != R.drawable.play_arrow_24px)
                        } catch (e: Exception) {
                            showBasicNotification(builder, playPauseButton != R.drawable.play_arrow_24px)
                        }
                    }
                    override fun onLoadFailed(errorDrawable: Drawable?) { showBasicNotification(builder, playPauseButton != R.drawable.play_arrow_24px) }
                    override fun onLoadCleared(placeholder: Drawable?) {}
                }
                notificationTarget = target
                Glide.with(ctx).asBitmap().load(IMAGE_URL).into(target)
            } else {
                showBasicNotification(builder, playPauseButton != R.drawable.play_arrow_24px)
            }
        } catch (e: Exception) {
            showBasicNotification(builder, playPauseButton != R.drawable.play_arrow_24px)
        }
    }

    private fun showBasicNotification(builder: NotificationCompat.Builder, isPlaying: Boolean) {
        val ctx = appContext ?: return
        val notification = builder.build()
        latestNotification = notification
        if (isPlaying) {
            try {
                val intent = Intent(ctx, dev.melodify.uranophilelab.services.MusicService::class.java)
                ContextCompat.startForegroundService(
                    ctx,
                    intent
                )
                musicService?.startForeground(1, notification)
            } catch (e: Exception) {
                val manager = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                manager?.notify(1, notification)
            }
        } else if (!isTransitioningToNextTrack) {
            try {
                musicService?.let { svc ->
                    androidx.core.app.ServiceCompat.stopForeground(
                        svc,
                        androidx.core.app.ServiceCompat.STOP_FOREGROUND_DETACH
                    )
                }
            } catch (_: Exception) {}
            val manager = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            manager?.notify(1, notification)
        } else {
            val manager = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            manager?.notify(1, notification)
        }
    }

    fun togglePlayPause() {
        val p = player ?: return
        if (p.isPlaying) p.pause()
        else if (p.playbackState == Player.STATE_IDLE) prepareMediaPlayer()
        else p.play()

        mainHandler.removeCallbacks(notificationRefreshRunnable)
        mainHandler.postDelayed(notificationRefreshRunnable, 100)
    }

    fun resolveStreamAndPlay(song: SongResponse.Song, context: Context, onResolved: (() -> Unit)? = null) {
        val downloadedFile = TrackDownloader.getDownloadedFile(song.name(), song.id)
        if (downloadedFile != null && downloadedFile.exists()) {
            SONG_URL = android.net.Uri.fromFile(downloadedFile).toString()
            prepareMediaPlayer(isDownloaded = true)
            onResolved?.invoke()
            return
        }

        val prefs = SharedPreferenceManager.getInstance(context)
        val quality = prefs.getStreamQuality()
        val apiManager = ApiManager(context)

        if (quality.equals("lossless", ignoreCase = true) && !song.id.isNullOrBlank()) {
            val primaryArtist = song.artists?.primary?.firstOrNull()?.name() ?: ""
            apiManager.resolveLosslessStream(
                songId = song.id,
                title = song.name(),
                artist = primaryArtist,
                duration = song.duration ?: 0.0,
                source = song.source ?: "saavn",
                quality = "lossless",
                listener = object : RequestNetwork.RequestListener {
                    override fun onResponse(tag: String?, response: String?, responseHeaders: HashMap<String?, Any?>?) {
                        try {
                            if (!response.isNullOrBlank()) {
                                val root = com.google.gson.JsonParser.parseString(response).asJsonObject
                                if (root.has("data") && root.get("data").isJsonObject) {
                                    val dataObj = root.getAsJsonObject("data")
                                    val url = dataObj.get("url")?.asString
                                    if (!url.isNullOrBlank()) {
                                        SONG_URL = url
                                        prepareMediaPlayer()
                                        onResolved?.invoke()
                                        return
                                    }
                                }
                            }
                        } catch (e: Exception) {
                            Log.e(TAG, "Error parsing lossless response", e)
                        }
                        fallbackStreamResolution(song, apiManager, onResolved)
                    }

                    override fun onErrorResponse(tag: String?, message: String?) {
                        fallbackStreamResolution(song, apiManager, onResolved)
                    }
                }
            )
            return
        }

        fallbackStreamResolution(song, apiManager, onResolved)
    }

    private fun fallbackStreamResolution(song: SongResponse.Song, apiManager: ApiManager, onResolved: (() -> Unit)?) {
        SONG_URL = getDownloadUrl(song.downloadUrl)
        if (SONG_URL.isNullOrBlank()) {
            fetchSongDetailsAndPlay(song, apiManager, onResolved)
        } else {
            prepareMediaPlayer()
            onResolved?.invoke()
        }
    }

    private fun fetchSongDetailsAndPlay(song: SongResponse.Song, apiManager: ApiManager, onResolved: (() -> Unit)?) {
        val songId = song.id
        if (!songId.isNullOrBlank()) {
            apiManager.retrieveSongById(songId, false, object : RequestNetwork.RequestListener {
                override fun onResponse(tag: String?, response: String?, responseHeaders: HashMap<String?, Any?>?) {
                    try {
                        if (!response.isNullOrBlank()) {
                            val parsed = Gson().fromJson(response, dev.melodify.uranophilelab.records.SongResponse::class.java)
                            val firstSong = parsed?.data?.firstOrNull()
                            val url = getDownloadUrl(firstSong?.downloadUrl)
                            if (url.isNotBlank()) {
                                SONG_URL = url
                                prepareMediaPlayer()
                                onResolved?.invoke()
                                return
                            }
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Error parsing song by ID response", e)
                    }
                    searchAndPlayByTitle(song, apiManager, onResolved)
                }

                override fun onErrorResponse(tag: String?, message: String?) {
                    searchAndPlayByTitle(song, apiManager, onResolved)
                }
            })
        } else {
            searchAndPlayByTitle(song, apiManager, onResolved)
        }
    }

    private fun searchAndPlayByTitle(song: SongResponse.Song, apiManager: ApiManager, onResolved: (() -> Unit)?) {
        val title = song.name()
        if (title.isBlank()) {
            prepareMediaPlayer()
            onResolved?.invoke()
            return
        }
        val artist = song.artists?.primary?.firstOrNull()?.name() ?: ""
        val queryStr = if (artist.isNotBlank()) "$title $artist" else title

        apiManager.searchSongs(queryStr, 1, 5, object : RequestNetwork.RequestListener {
            override fun onResponse(tag: String?, response: String?, responseHeaders: HashMap<String?, Any?>?) {
                try {
                    if (!response.isNullOrBlank()) {
                        val parsed = com.google.gson.Gson().fromJson(response, dev.melodify.uranophilelab.records.SongSearch::class.java)
                        val match = parsed?.data?.results?.filterNotNull()?.firstOrNull()
                        val url = getDownloadUrl(match?.downloadUrl)
                        if (url.isNotBlank()) {
                            SONG_URL = url
                            prepareMediaPlayer()
                            onResolved?.invoke()
                            return
                        }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error searching song for playback fallback", e)
                }
                prepareMediaPlayer()
                onResolved?.invoke()
            }

            override fun onErrorResponse(tag: String?, message: String?) {
                prepareMediaPlayer()
                onResolved?.invoke()
            }
        })
    }

    fun prepareMediaPlayer(isDownloaded: Boolean = false) {
        val p = player ?: return
        if (p.isPlaying) p.stop()
        p.clearMediaItems()
        if (SONG_URL.isNullOrEmpty()) return

        var finalUrl = SONG_URL ?: ""
        if (finalUrl.startsWith("http:", ignoreCase = true)) {
            finalUrl = finalUrl.replaceFirst(Regex("^http://", RegexOption.IGNORE_CASE), "https://")
        }

        val mediaItem = MediaItem.Builder().setUri(finalUrl).setMediaId(SONG_URL ?: "").build()
        isTrackDownloaded = isDownloaded
        p.setMediaItem(mediaItem)
        p.playbackParameters = androidx.media3.common.PlaybackParameters(PLAYBACK_SPEED)
        p.playWhenReady = true
        p.prepare()
        appContext?.let { ctx ->
            MUSIC_ID?.let { id ->
                val metaDuration = CURRENT_TRACK?.data?.firstOrNull()?.duration?.toLong() ?: 0L
                val durationSec = if (metaDuration > 0L) metaDuration else (p.duration / 1000).coerceAtLeast(0L)
                ListeningEventTracker.onTrackStarted(ctx, id, durationSec)
            }
        }
        showNotification(R.drawable.baseline_pause_24)
        updateWidget()
    }

    fun playLocalTrack(file: java.io.File, title: String?, artist: String?, coverBitmap: android.graphics.Bitmap? = null) {
        val songTitle = title ?: file.nameWithoutExtension
        val songArtist = artist ?: ""
        setMusicDetails("", songTitle, songArtist, file.name)
        SONG_URL = android.net.Uri.fromFile(file).toString()
        track_position = 0
        trackQueue = ArrayList(listOf(file.name))
        prepareMediaPlayer(isDownloaded = true)
    }

    fun playNext(trackId: String?) {
        if (trackId.isNullOrEmpty()) return
        val queue = trackQueue ?: ArrayList()
        queue.remove(trackId)
        
        val insertPos = if (track_position == -1) 0 else track_position + 1
        if (insertPos >= queue.size) {
            queue.add(trackId)
        } else {
            queue.add(insertPos, trackId)
        }
        trackQueue = queue
        
        if (track_position == -1) {
            track_position = 0
            MUSIC_ID = trackId
            playTrack()
        }
        updateWidget()
    }

    fun addToQueue(trackId: String?) {
        if (trackId.isNullOrEmpty()) return
        val queue = trackQueue ?: ArrayList()
        if (!queue.contains(trackId)) {
            queue.add(trackId)
        }
        trackQueue = queue
        
        if (track_position == -1) {
            track_position = 0
            MUSIC_ID = trackId
            playTrack()
        }
        updateWidget()
    }

    fun playTrack() {
        val ctx = appContext ?: return
        val id = MUSIC_ID ?: return
        val requestGen = ++playRequestGeneration
        val startSongPlayback: (SongResponse) -> Unit = { songResponse ->
            if (requestGen == playRequestGeneration && MUSIC_ID == id) {
                val firstSong = songResponse.data?.firstOrNull()
                if (firstSong != null) {
                    CURRENT_TRACK = songResponse
                    MUSIC_TITLE = firstSong.name()
                    val artistName = firstSong.artists?.primary?.filterNotNull()?.firstOrNull()?.name() ?: ""
                    MUSIC_DESCRIPTION = if (artistName.isNotBlank()) {
                        artistName
                    } else {
                        listOfNotNull(
                            firstSong.year?.takeIf { it.isNotBlank() },
                            firstSong.copyright?.takeIf { it.isNotBlank() }
                        ).joinToString(" | ")
                    }
                    IMAGE_URL = firstSong.image?.lastOrNull()?.url ?: ""
                    setMusicDetails(IMAGE_URL, MUSIC_TITLE, MUSIC_DESCRIPTION, MUSIC_ID)
                    ListeningEventTracker.updateCurrentSongMetadata(firstSong)
                    RecommendationManager.recordSongMetadata(firstSong)

                    resolveStreamAndPlay(firstSong, ctx)

                    val queue = trackQueue
                    if (isAutoplayEnabled() && (queue.isNullOrEmpty() || track_position >= queue.size - 1)) {
                        prefetchAutoplayRecommendations(firstSong)
                    }
                } else {
                    isTransitioningToNextTrack = false
                    showNotification(R.drawable.play_arrow_24px)
                }
            }
        }
        ApiManager(ctx).retrieveSongById(id, null, object : RequestNetwork.RequestListener {
            override fun onResponse(tag: String?, response: String?, responseHeaders: HashMap<String?, Any?>?) {
                if (requestGen != playRequestGeneration || MUSIC_ID != id) return
                val songResponse = if (!response.isNullOrEmpty()) {
                    try {
                        Gson().fromJson(response, SongResponse::class.java)
                    } catch (e: Exception) {
                        Log.e(TAG, "Error parsing song response", e)
                        null
                    }
                } else {
                    null
                }
                if (songResponse?.success == true && !songResponse.data.isNullOrEmpty()) {
                    SharedPreferenceManager.getInstance(ctx).setSongResponseById(id, songResponse)
                    startSongPlayback(songResponse)
                } else {
                    val cached = SharedPreferenceManager.getInstance(ctx).getSongResponseById(id)
                    if (cached != null && !cached.data.isNullOrEmpty()) {
                        startSongPlayback(cached)
                    } else {
                        isTransitioningToNextTrack = false
                        showNotification(R.drawable.play_arrow_24px)
                    }
                }
            }
            override fun onErrorResponse(tag: String?, message: String?) {
                Log.e(TAG, "onErrorResponse in playTrack: $message")
                if (requestGen != playRequestGeneration || MUSIC_ID != id) return
                val cached = SharedPreferenceManager.getInstance(ctx).getSongResponseById(id)
                if (cached != null && !cached.data.isNullOrEmpty()) {
                    startSongPlayback(cached)
                } else {
                    isTransitioningToNextTrack = false
                    showNotification(R.drawable.play_arrow_24px)
                }
            }
        })
    }

    private var isPrefetchingAutoplay = false

    fun prefetchAutoplayRecommendations(song: SongResponse.Song) {
        if (isPrefetchingAutoplay) return
        val ctx = appContext ?: return
        isPrefetchingAutoplay = true

        Log.i(TAG, "Autoplay: Pre-fetching recommendations matching tone/vibe for seed: ${song.name()} (ID: ${song.id})")

        RecommendationManager.getRecommendationsForSong(ctx, song, limit = 30) { recommendedSongs ->
            mainHandler.post {
                isPrefetchingAutoplay = false
                val existingQueue = ArrayList(trackQueue ?: emptyList())
                val newTrackIds = recommendedSongs
                    .mapNotNull { it.id }
                    .filter { id -> id.isNotBlank() && id != "<shimmer>" && !existingQueue.contains(id) }

                if (newTrackIds.isNotEmpty()) {
                    Log.i(TAG, "Autoplay: Pre-fetched ${newTrackIds.size} recommended songs (same tone/vibe) into queue")
                    existingQueue.addAll(newTrackIds)
                    trackQueue = existingQueue
                    updateWidget()
                } else {
                    Log.i(TAG, "Autoplay: No new pre-fetched recommendation IDs found")
                }
            }
        }
    }

    private var isFetchingAutoplay = false

    fun isAutoplayEnabled(): Boolean {
        val ctx = appContext ?: return true
        val prefs = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
        return prefs.getBoolean("autoplay", true)
    }

    private fun fetchAutoplayRecommendationsAndPlay() {
        if (isFetchingAutoplay) return
        val ctx = appContext ?: return
        val currentSong = CURRENT_TRACK?.data?.firstOrNull()
        val requestMusicId = MUSIC_ID
        val requestGen = playRequestGeneration

        isFetchingAutoplay = true
        Log.i(TAG, "Autoplay: Requesting recommendations matching tone/vibe for seed: $MUSIC_TITLE (ID: $requestMusicId)")

        val processRecommendedSongs: (List<SongResponse.Song>) -> Unit = { recommendedSongs ->
            isFetchingAutoplay = false
            val existingQueue = ArrayList(trackQueue ?: emptyList())

            val newTrackIds = recommendedSongs
                .mapNotNull { it.id }
                .filter { id -> !existingQueue.contains(id) }

            if (newTrackIds.isNotEmpty()) {
                Log.i(TAG, "Autoplay: Appended ${newTrackIds.size} recommended songs (same tone/vibe) to queue")
                existingQueue.addAll(newTrackIds)
                trackQueue = existingQueue

                if (requestGen == playRequestGeneration && MUSIC_ID == requestMusicId) {
                    track_position++
                    if (track_position in existingQueue.indices) {
                        MUSIC_ID = existingQueue[track_position]
                        playTrack()
                        showNotification()
                        updateWidget()
                    }
                } else {
                    updateWidget()
                }
            } else {
                Log.i(TAG, "Autoplay: No new recommendation IDs found")
                isTransitioningToNextTrack = false
                showNotification(R.drawable.play_arrow_24px)
            }
        }

        if (currentSong != null) {
            RecommendationManager.getRecommendationsForSong(ctx, currentSong, limit = 30) { songs ->
                if (songs.isNotEmpty()) {
                    processRecommendedSongs(songs)
                } else {
                    fallbackAutoplaySearch(ctx, processRecommendedSongs)
                }
            }
        } else if (!requestMusicId.isNullOrEmpty()) {
            ApiManager(ctx).retrieveSongSuggestions(requestMusicId, 30, object : RequestNetwork.RequestListener {
                override fun onResponse(
                    tag: String?,
                    response: String?,
                    responseHeaders: HashMap<String?, Any?>?
                ) {
                    try {
                        val songResponse = Gson().fromJson(response, SongResponse::class.java)
                        val suggestions = songResponse?.data?.filterNotNull()
                        if (songResponse?.success == true && !suggestions.isNullOrEmpty()) {
                            processRecommendedSongs(suggestions)
                            return
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Autoplay suggestions parsing failed: ${e.message}")
                    }
                    fallbackAutoplaySearch(ctx, processRecommendedSongs)
                }

                override fun onErrorResponse(tag: String?, message: String?) {
                    fallbackAutoplaySearch(ctx, processRecommendedSongs)
                }
            })
        } else {
            fallbackAutoplaySearch(ctx, processRecommendedSongs)
        }
    }

    private fun fallbackAutoplaySearch(
        ctx: Context,
        callback: (List<SongResponse.Song>) -> Unit
    ) {
        val currentSong = CURRENT_TRACK?.data?.firstOrNull()
        val primaryArtist = currentSong?.artists?.primary?.filterNotNull()?.firstOrNull()?.name()
        val language = currentSong?.language ?: ""
        val currentTitle = MUSIC_TITLE

        val queryStr: String = when {
            !primaryArtist.isNullOrBlank() && language.isNotBlank() -> "$primaryArtist $language"
            !primaryArtist.isNullOrBlank() -> primaryArtist
            !currentTitle.isNullOrBlank() && language.isNotBlank() -> "$currentTitle $language"
            !currentTitle.isNullOrBlank() -> currentTitle
            else -> "popular"
        }

        Log.i(TAG, "Autoplay fallback: Requesting search for seed: $queryStr")

        ApiManager(ctx).searchSongs(queryStr, 1, 30, object : RequestNetwork.RequestListener {
            override fun onResponse(
                tag: String?,
                response: String?,
                responseHeaders: HashMap<String?, Any?>?
            ) {
                isFetchingAutoplay = false
                if (response.isNullOrEmpty()) {
                    callback(emptyList())
                    return
                }
                try {
                    val songSearch = Gson().fromJson(response, dev.melodify.uranophilelab.records.SongSearch::class.java)
                    val results = songSearch?.data?.results?.filterNotNull() ?: emptyList()
                    callback(results)
                } catch (e: Exception) {
                    Log.e(TAG, "Autoplay fallback search parsing error", e)
                    callback(emptyList())
                }
            }

            override fun onErrorResponse(tag: String?, message: String?) {
                isFetchingAutoplay = false
                Log.e(TAG, "Autoplay fallback network error: $message")
                callback(emptyList())
            }
        })
    }

    fun nextTrack(fromCompletion: Boolean = false) {
        if (!fromCompletion) {
            appContext?.let { ctx ->
                val pos = player?.currentPosition ?: 0L
                ListeningEventTracker.onTrackEnded(ctx, completed = false, wasSkipped = true, currentPositionMs = pos)
            }
        }
        val rawQueue = trackQueue ?: run {
            isTransitioningToNextTrack = false
            if (fromCompletion) showNotification(R.drawable.play_arrow_24px)
            return
        }
        val queue = rawQueue.filterNotNull().filter { it.isNotBlank() && it != "<shimmer>" }.toMutableList()
        if (queue.isEmpty()) {
            isTransitioningToNextTrack = false
            if (fromCompletion) showNotification(R.drawable.play_arrow_24px)
            return
        }
        if (queue.size != rawQueue.size) {
            val currentIdx = MUSIC_ID?.let { id -> queue.indexOf(id) } ?: -1
            trackQueue = ArrayList<String?>(queue)
            if (currentIdx >= 0) track_position = currentIdx
        }
        val p = player ?: run {
            isTransitioningToNextTrack = false
            return
        }

        if (track_position >= queue.size - 1) {
            when (p.repeatMode) {
                Player.REPEAT_MODE_ONE -> {
                    isTransitioningToNextTrack = false
                    p.seekTo(0)
                    p.play()
                    return
                }
                Player.REPEAT_MODE_ALL -> {
                    track_position = 0
                }
                else -> {
                    if (isAutoplayEnabled()) {
                        fetchAutoplayRecommendationsAndPlay()
                        return
                    }
                    isTransitioningToNextTrack = false
                    if (fromCompletion) showNotification(R.drawable.play_arrow_24px)
                    return
                }
            }
        } else {
            track_position++
        }

        val targetId = queue.getOrNull(track_position)
        if (!targetId.isNullOrBlank()) {
            MUSIC_ID = targetId
            playTrack()
            showNotification(R.drawable.baseline_pause_24)
            updateWidget()
        } else {
            track_position = 0
            MUSIC_ID = queue[0]
            playTrack()
            showNotification(R.drawable.baseline_pause_24)
            updateWidget()
        }
    }

    fun prevTrack() {
        appContext?.let { ctx ->
            val pos = player?.currentPosition ?: 0L
            ListeningEventTracker.onTrackEnded(ctx, completed = false, wasSkipped = true, currentPositionMs = pos)
        }
        val queue = trackQueue ?: return
        if (queue.isEmpty()) return
        val p = player ?: return

        if (track_position <= 0) {
            if (p.repeatMode == Player.REPEAT_MODE_ALL) track_position = queue.size - 1
            else { p.seekTo(0); p.play(); return }
        } else {
            track_position--
        }

        val targetId = queue.getOrNull(track_position)
        if (targetId != null) {
            MUSIC_ID = targetId
            playTrack()
            showNotification()
            updateWidget()
        }
    }

    fun shuffleCurrentQueue(artistMap: Map<String, String?>? = null) {
        val currentQueue = trackQueue?.filterNotNull() ?: return
        if (currentQueue.size <= 1) return
        val currentTrackId = MUSIC_ID
        val shuffled = ShuffleUtil.shuffleTrackIds(currentQueue, artistMap)
        trackQueue = shuffled.toMutableList()
        if (currentTrackId != null) {
            val newPos = trackQueue?.indexOf(currentTrackId) ?: -1
            track_position = if (newPos != -1) newPos else 0
        } else {
            track_position = 0
        }
    }

    private fun getStateString(state: Int): String = when (state) {
        Player.STATE_IDLE -> "IDLE"
        Player.STATE_BUFFERING -> "BUFFERING"
        Player.STATE_READY -> "READY"
        Player.STATE_ENDED -> "ENDED"
        else -> "UNKNOWN"
    }

    fun clearAudioCache() {
        val cache = simpleCache ?: return
        Thread {
            try {
                for (key in cache.keys.toList()) {
                    cache.removeResource(key)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error clearing audio cache", e)
            }
        }.start()
    }

    fun release() {
        try {
            playRequestGeneration++
            mainHandler.removeCallbacksAndMessages(null)
            EqualizerManager.releaseAudioSession()
            notificationTarget?.let { target ->
                appContext?.let { ctx -> Glide.with(ctx).clear(target) }
            }
            notificationTarget = null
            latestNotification = null
            CURRENT_TRACK = null
            sharedPreferenceManager = null
            mediaSession?.isActive = false
            mediaSession?.release()
            mediaSession = null
            player?.stop()
            player?.release()
            player = null
            simpleCache?.release()
            simpleCache = null
            appContext = null
        } catch (e: Exception) {
            Log.e(TAG, "Error releasing MusicPlayerManager resources", e)
        }
    }
}
