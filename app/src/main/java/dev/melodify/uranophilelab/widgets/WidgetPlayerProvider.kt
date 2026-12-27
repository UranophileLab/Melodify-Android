package dev.melodify.uranophilelab.widgets

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.util.Log
import android.widget.RemoteViews
import dev.melodify.uranophilelab.R
import dev.melodify.uranophilelab.activities.MusicOverviewActivity
import dev.melodify.uranophilelab.utils.MusicPlayerManager
import com.bumptech.glide.Glide
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.transition.Transition

class WidgetPlayerProvider : AppWidgetProvider() {
    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        for (appWidgetId in appWidgetIds) {
            updateWidget(context, appWidgetManager, appWidgetId)
        }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        for (appWidgetId in appWidgetIds) {
            widgetTargets.remove(appWidgetId)?.let { target ->
                try {
                    Glide.with(context.applicationContext).clear(target)
                } catch (e: Exception) {
                    Log.e("WidgetPlayerProvider", "Error clearing widget target", e)
                }
            }
        }
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        for ((_, target) in widgetTargets) {
            try {
                Glide.with(context.applicationContext).clear(target)
            } catch (e: Exception) {
                Log.e("WidgetPlayerProvider", "Error clearing widget target", e)
            }
        }
        widgetTargets.clear()
    }

    companion object {
        fun updateAllWidgets(context: Context) {
            val appWidgetManager = AppWidgetManager.getInstance(context)
            val appWidgetIds = appWidgetManager.getAppWidgetIds(
                ComponentName(context, WidgetPlayerProvider::class.java)
            )
            for (appWidgetId in appWidgetIds) {
                updateWidget(context, appWidgetManager, appWidgetId)
            }
        }

        fun updateWidget(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int) {
            val views = RemoteViews(context.packageName, R.layout.widget_player)

            // Song Info
            val title = if (MusicPlayerManager.MUSIC_TITLE.isNullOrEmpty()) "Not Playing" else MusicPlayerManager.MUSIC_TITLE
            val description = MusicPlayerManager.MUSIC_DESCRIPTION ?: "Melodify"
            
            // Extract artist from description (e.g. "Artist Name | Year | Copyright")
            val artist = if (description.contains("|")) {
                val rawArtist = description.split("|").firstOrNull()?.trim() ?: description
                if (rawArtist.contains("plays", ignoreCase = true)) "Melodify" else rawArtist
            } else {
                description
            }

            views.setTextViewText(R.id.widget_song_title, title)
            views.setTextViewText(R.id.widget_artist_name, artist)

            // Play/Pause Icon
            val isPlaying = MusicPlayerManager.player?.isPlaying == true
            views.setImageViewResource(
                R.id.button_play_pause,
                if (isPlaying) R.drawable.baseline_pause_24 else R.drawable.play_arrow_24px
            )

            // Open App Intent
            val intent = Intent(context, MusicOverviewActivity::class.java).apply {
                putExtra("id", MusicPlayerManager.MUSIC_ID)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            val pendingIntent = PendingIntent.getActivity(
                context, 0, intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            views.setOnClickPendingIntent(R.id.widget_album_art, pendingIntent)
            views.setOnClickPendingIntent(R.id.text_container, pendingIntent)

            // Control Intents
            views.setOnClickPendingIntent(R.id.button_play_pause, getPendingSelfIntent(context, "ACTION_TOGGLE_PLAY"))
            views.setOnClickPendingIntent(R.id.button_next, getPendingSelfIntent(context, "ACTION_NEXT"))
            views.setOnClickPendingIntent(R.id.button_prev, getPendingSelfIntent(context, "ACTION_PREV"))

            val imageUrl = MusicPlayerManager.IMAGE_URL
            if (!imageUrl.isNullOrEmpty() && imageUrl != "<shimmer>") {
                val oldTarget = widgetTargets.remove(appWidgetId)
                if (oldTarget != null) {
                    try { Glide.with(context.applicationContext).clear(oldTarget) } catch (_: Exception) {}
                }
                val target = object : CustomTarget<Bitmap>(256, 256) {
                    override fun onResourceReady(bitmap: Bitmap, transition: Transition<in Bitmap>?) {
                        widgetTargets.remove(appWidgetId)
                        views.setImageViewBitmap(R.id.widget_album_art, bitmap)
                        appWidgetManager.updateAppWidget(appWidgetId, views)
                    }
                    override fun onLoadFailed(errorDrawable: Drawable?) {
                        widgetTargets.remove(appWidgetId)
                        views.setImageViewResource(R.id.widget_album_art, R.mipmap.ic_launcher)
                        appWidgetManager.updateAppWidget(appWidgetId, views)
                    }
                    override fun onLoadCleared(placeholder: Drawable?) {}
                }
                widgetTargets[appWidgetId] = target
                Glide.with(context.applicationContext)
                    .asBitmap()
                    .load(imageUrl)
                    .override(256, 256)
                    .into(target)
            } else {
                val oldTarget = widgetTargets.remove(appWidgetId)
                if (oldTarget != null) {
                    try { Glide.with(context.applicationContext).clear(oldTarget) } catch (_: Exception) {}
                }
                views.setImageViewResource(R.id.widget_album_art, R.mipmap.ic_launcher)
            }

            appWidgetManager.updateAppWidget(appWidgetId, views)
        }

        private val widgetTargets = java.util.concurrent.ConcurrentHashMap<Int, CustomTarget<Bitmap>>()

        private fun getPendingSelfIntent(context: Context, action: String): PendingIntent {
            val intent = Intent(context, WidgetControlReceiver::class.java)
            intent.action = action
            return PendingIntent.getBroadcast(
                context,
                action.hashCode(),
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
        }
    }
}
