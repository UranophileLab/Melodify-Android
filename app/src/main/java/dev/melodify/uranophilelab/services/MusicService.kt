package dev.melodify.uranophilelab.services

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.util.Log
import dev.melodify.uranophilelab.utils.MusicPlayerManager
import java.lang.ref.WeakReference

import androidx.core.app.NotificationCompat
import dev.melodify.uranophilelab.R

class MusicService : Service() {
    private val mBinder: IBinder = MyBinder()

    private var actionPlayingRef: WeakReference<ActionPlaying>? = null

    var actionPlaying: ActionPlaying?
        get() = actionPlayingRef?.get()
        set(value) {
            actionPlayingRef = value?.let { WeakReference(it) }
        }

    override fun onCreate() {
        super.onCreate()
        MusicPlayerManager.musicService = this
    }

    override fun onDestroy() {
        super.onDestroy()
        if (MusicPlayerManager.musicService == this) {
            MusicPlayerManager.musicService = null
        }
        actionPlaying = null
    }

    override fun onBind(intent: Intent?): IBinder {
        return mBinder
    }

    inner class MyBinder : Binder() {
        val service: MusicService
            get() = this@MusicService
    }

    private fun createFallbackNotification(): android.app.Notification {
        val channelId = MusicPlayerManager.CHANNEL_ID_1
        val title = MusicPlayerManager.MUSIC_TITLE?.ifEmpty { "Melodify" } ?: "Melodify"
        val desc = MusicPlayerManager.MUSIC_DESCRIPTION?.ifEmpty { "Playback active" } ?: "Playback active"
        return NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.drawable.headphone)
            .setContentTitle(title)
            .setContentText(desc)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = MusicPlayerManager.latestNotification ?: createFallbackNotification()

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else {
                startForeground(1, notification)
            }
        } catch (e: Exception) {
            Log.e("MusicService", "Error starting foreground service", e)
        }

        if (intent == null) {
            val hasActivePlayback = MusicPlayerManager.player?.isPlaying == true ||
                !MusicPlayerManager.MUSIC_ID.isNullOrBlank()
            if (!hasActivePlayback) {
                androidx.core.app.ServiceCompat.stopForeground(
                    this,
                    androidx.core.app.ServiceCompat.STOP_FOREGROUND_REMOVE
                )
                stopSelf()
                return START_NOT_STICKY
            }
            return START_STICKY
        }
        val extras = intent.extras ?: return START_NOT_STICKY

        val actionName = extras.getString("action", "")
        Log.d("MusicService", "onStartCommand called with action: $actionName")
        if (!actionName.isNullOrEmpty()) {
            when (actionName) {
                MusicPlayerManager.ACTION_NEXT -> {
                    MusicPlayerManager.nextTrack()
                    try {
                        actionPlaying?.nextClicked()
                    } catch (e: Exception) {
                        Log.e("MusicService", "Error in callback", e)
                    }
                }

                MusicPlayerManager.ACTION_PREV -> {
                    MusicPlayerManager.prevTrack()
                    try {
                        actionPlaying?.prevClicked()
                    } catch (e: Exception) {
                        Log.e("MusicService", "Error in callback", e)
                    }
                }

                MusicPlayerManager.ACTION_PLAY -> {
                    MusicPlayerManager.togglePlayPause()
                    try {
                        actionPlaying?.playClicked()
                    } catch (e: Exception) {
                        Log.e("MusicService", "Error in callback", e)
                    }
                }
            }
        }

        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
        val playInBackground = prefs.getBoolean("play_in_background", true)
        if (!playInBackground) {
            Log.d("MusicService", "onTaskRemoved: stopping playback (play in background is disabled)")
            try {
                MusicPlayerManager.player?.pause()
                MusicPlayerManager.player?.stop()
            } catch (e: Exception) {
                Log.e("MusicService", "Error stopping player on task removed", e)
            }
            MusicPlayerManager.cancelNotification()
            androidx.core.app.ServiceCompat.stopForeground(
                this,
                androidx.core.app.ServiceCompat.STOP_FOREGROUND_REMOVE
            )
            stopSelf()
        }
    }

    fun setCallback(actionPlaying: ActionPlaying?) {
        this.actionPlaying = actionPlaying
    }
}
