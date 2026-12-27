package dev.melodify.uranophilelab.widgets

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat
import dev.melodify.uranophilelab.services.MusicService
import dev.melodify.uranophilelab.utils.MusicPlayerManager
import dev.melodify.uranophilelab.utils.SharedPreferenceManager

class WidgetControlReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        val ctx = context ?: return
        val action = intent?.action ?: return

        if (MusicPlayerManager.MUSIC_ID.isNullOrEmpty()) {
            val lastTrack = SharedPreferenceManager.getInstance(ctx).songHistory.firstOrNull()
            if (lastTrack != null && !lastTrack.id.isNullOrEmpty()) {
                MusicPlayerManager.trackQueue = mutableListOf(lastTrack.id)
                MusicPlayerManager.track_position = 0
                MusicPlayerManager.MUSIC_ID = lastTrack.id
                MusicPlayerManager.setMusicDetails(
                    lastTrack.imageUrl,
                    lastTrack.title,
                    lastTrack.artist,
                    lastTrack.id
                )
                MusicPlayerManager.playTrack()
                return
            }
        }

        val serviceAction = when (action) {
            "ACTION_TOGGLE_PLAY" -> {
                Log.d("MelodifyWidget", "Play/Pause pressed")
                MusicPlayerManager.ACTION_PLAY
            }
            "ACTION_NEXT" -> {
                Log.d("MelodifyWidget", "Next pressed")
                MusicPlayerManager.ACTION_NEXT
            }
            "ACTION_PREV" -> {
                Log.d("MelodifyWidget", "Previous pressed")
                MusicPlayerManager.ACTION_PREV
            }
            else -> return
        }

        val serviceIntent = Intent(ctx, MusicService::class.java).apply {
            putExtra("action", serviceAction)
        }
        try {
            ContextCompat.startForegroundService(ctx, serviceIntent)
        } catch (e: Exception) {
            Log.e("MelodifyWidget", "Failed to start MusicService, falling back directly", e)
            when (serviceAction) {
                MusicPlayerManager.ACTION_PLAY -> MusicPlayerManager.togglePlayPause()
                MusicPlayerManager.ACTION_NEXT -> MusicPlayerManager.nextTrack()
                MusicPlayerManager.ACTION_PREV -> MusicPlayerManager.prevTrack()
            }
        }
    }
}
