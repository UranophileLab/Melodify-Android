package dev.melodify.uranophilelab.utils

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.Outline
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.net.toUri
import androidx.core.widget.NestedScrollView
import dev.melodify.uranophilelab.R
import dev.melodify.uranophilelab.activities.MusicOverviewActivity
import com.bumptech.glide.Glide
import com.google.android.material.bottomsheet.BottomSheetDialog
import android.widget.Toast
import androidx.recyclerview.widget.RecyclerView
import com.google.gson.Gson
import dev.melodify.uranophilelab.activities.ListActivity
import dev.melodify.uranophilelab.records.SongResponse
import dev.melodify.uranophilelab.network.ApiManager
import dev.melodify.uranophilelab.network.utility.RequestNetwork
import dev.melodify.uranophilelab.utils.customview.LiquidGlassBackdropView
import java.lang.ref.WeakReference

object MiniPlayerHelper {
    private val handler = Handler(Looper.getMainLooper())
    private var activeActivity: WeakReference<AppCompatActivity>? = null
    private val lastTrackIdByActivity = java.util.WeakHashMap<AppCompatActivity, String?>()

    private val updateRunnable = object : Runnable {
        override fun run() {
            val act = activeActivity?.get()
            if (act != null && !act.isFinishing && !act.isDestroyed) {
                updatePlayBar(act)
                handler.postDelayed(this, 1000)
            }
        }
    }

    private val delayedUpdateRunnable = Runnable {
        val act = activeActivity?.get()
        if (act != null && !act.isFinishing && !act.isDestroyed) {
            updatePlayBar(act)
        }
    }

    private fun scheduleDelayedUpdate() {
        handler.removeCallbacks(delayedUpdateRunnable)
        handler.postDelayed(delayedUpdateRunnable, 100)
    }
    
    fun initMiniPlayer(activity: AppCompatActivity) {
        val playBar = activity.findViewById<View>(R.id.play_bar_background) 
            ?: activity.findViewById<View>(R.id.mini_player) 
            ?: return
        
        playBar.setOnClickListener {
            HapticUtil.tap(it)
            if (!MusicPlayerManager.MUSIC_ID.isNullOrBlank()) {
                activity.startActivity(
                    Intent(activity, MusicOverviewActivity::class.java).apply {
                        putExtra("id", MusicPlayerManager.MUSIC_ID)
                    }
                )
            }
        }
        
        activity.findViewById<View>(R.id.play_bar_play_pause_icon)?.setOnClickListener { view ->
            HapticUtil.tap(view)
            MusicPlayerManager.togglePlayPause()
            scheduleDelayedUpdate()
        }
        
        activity.findViewById<View>(R.id.play_bar_prev_icon)?.setOnClickListener { view ->
            HapticUtil.tap(view)
            view.alpha = 0.5f
            view.animate().alpha(1.0f).setDuration(200).start()
            MusicPlayerManager.prevTrack()
            scheduleDelayedUpdate()
        }
        
        activity.findViewById<View>(R.id.play_bar_next_icon)?.setOnClickListener { view ->
            HapticUtil.tap(view)
            view.alpha = 0.5f
            view.animate().alpha(1.0f).setDuration(200).start()
            MusicPlayerManager.nextTrack()
            scheduleDelayedUpdate()
        }

        activity.findViewById<View>(R.id.play_bar_queue_icon)?.setOnClickListener { view ->
            HapticUtil.tap(view)
            showQueueBottomSheet(activity)
        }
    }

    private val pillOutlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            if (view.width > 0 && view.height > 0) {
                val radius = minOf(view.width, view.height) / 2f
                outline.setRoundRect(0, 0, view.width, view.height, radius)
            }
        }
    }

    fun attachBackdrop(
        activity: AppCompatActivity,
        nestedScrollView: NestedScrollView,
        scrollableContent: View,
    ) {
        attachBackdropView(activity, nestedScrollView, scrollableContent)
    }

    fun attachBackdropView(
        activity: AppCompatActivity,
        scrollContainer: View,
        scrollableContent: View = scrollContainer,
    ) {
        val blurBg = activity.findViewById<LiquidGlassBackdropView>(R.id.play_bar_blur_bg) ?: return
        blurBg.attachToView(scrollContainer, scrollableContent)
        activity.findViewById<View>(R.id.play_bar_inner_container)?.let { inner ->
            inner.outlineProvider = pillOutlineProvider
            inner.clipToOutline = true
        }
    }

    fun refreshBackdrop(activity: AppCompatActivity) {
        activity.findViewById<LiquidGlassBackdropView>(R.id.play_bar_blur_bg)?.refresh()
    }

    fun onActivityResume(activity: AppCompatActivity) {
        activeActivity = WeakReference(activity)
        handler.removeCallbacks(updateRunnable)
        handler.post(updateRunnable)
    }
    
    fun onActivityPause(activity: AppCompatActivity) {
        if (activeActivity?.get() == activity) {
            activeActivity = null
            handler.removeCallbacks(updateRunnable)
            handler.removeCallbacks(delayedUpdateRunnable)
        }
    }
    
    fun updatePlayBar(activity: AppCompatActivity) {
        val playBar = activity.findViewById<View>(R.id.play_bar_background) 
            ?: activity.findViewById<View>(R.id.mini_player) 
            ?: return
        
        val wasHidden = playBar.visibility != View.VISIBLE
        if (MusicPlayerManager.MUSIC_ID.isNullOrBlank()) {
            playBar.visibility = View.GONE
            return
        } else {
            playBar.visibility = View.VISIBLE
        }
        
        val titleText = activity.findViewById<TextView>(R.id.play_bar_music_title)
        val descText = activity.findViewById<TextView>(R.id.play_bar_music_desc)
        val coverImage = activity.findViewById<ImageView>(R.id.play_bar_cover_image)
        val playPauseIcon = activity.findViewById<ImageView>(R.id.play_bar_play_pause_icon)
        val prevIcon = activity.findViewById<ImageView>(R.id.play_bar_prev_icon)
        val nextIcon = activity.findViewById<ImageView>(R.id.play_bar_next_icon)
        
        val currentTrackId = MusicPlayerManager.MUSIC_ID
        if (lastTrackIdByActivity[activity] != currentTrackId) {
            lastTrackIdByActivity[activity] = currentTrackId
            val rv = activity.findViewById<RecyclerView>(R.id.recycler_view)
                ?: activity.findViewById<RecyclerView>(R.id.top_songs_recyclerview)
            rv?.adapter?.notifyDataSetChanged()
        }

        titleText?.text = MusicPlayerManager.MUSIC_TITLE
        descText?.text = MusicPlayerManager.MUSIC_DESCRIPTION
        
        // Enable smooth marquee scrolling for long titles and artist names
        titleText?.isSelected = true
        descText?.isSelected = true
        
        val imageUrl = MusicPlayerManager.IMAGE_URL
        if (coverImage != null && !imageUrl.isNullOrBlank() && imageUrl != "<shimmer>") {
            try {
                Glide.with(coverImage.context).load(imageUrl.toUri()).into(coverImage)
            } catch (e: Exception) {
                Log.e("MiniPlayerHelper", "Error loading image: ${e.message}")
            }
        }
        
        val p = MusicPlayerManager.player
        val isPlaying = p?.isPlaying == true
        if (p != null && playPauseIcon != null) {
            playPauseIcon.setImageResource(
                if (isPlaying) R.drawable.baseline_pause_24 else R.drawable.play_arrow_24px
            )
        }

        // Update animated playing equalizer indicator in mini-player
        val eqView = activity.findViewById<dev.melodify.uranophilelab.utils.customview.AnimatedEqualizerView>(R.id.play_bar_equalizer)
        if (eqView != null) {
            eqView.visibility = if (isPlaying) View.VISIBLE else View.GONE
            eqView.isAnimating = isPlaying
        }

        (activity as? ListActivity)?.updatePlayerControlsState()
        
        val isNightMode = (activity.resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES

        val bgCardColor = if (isNightMode) {
            getDarkenedGlassColor(MusicPlayerManager.IMAGE_BG_COLOR)
        } else {
            ContextCompat.getColor(activity, R.color.glass_pill_background)
        }
        val strokeColor = ContextCompat.getColor(activity, R.color.glass_pill_stroke)
        val primaryTextColor = ContextCompat.getColor(activity, R.color.glass_text_primary)
        val secondaryTextColor = ContextCompat.getColor(activity, R.color.glass_text_secondary)
        val iconColor = ContextCompat.getColor(activity, R.color.glass_icon_primary)

        val density = activity.resources.displayMetrics.density
        val blurBg = activity.findViewById<LiquidGlassBackdropView>(R.id.play_bar_blur_bg)
        val glassOverlay = activity.findViewById<View>(R.id.play_bar_glass_overlay)
        val sheenOverlay = activity.findViewById<View>(R.id.play_bar_sheen_overlay)
        val innerContainer = activity.findViewById<View>(R.id.play_bar_inner_container)
        val useLiveBlur = blurBg != null && blurBg.isLiveBlurSupported && blurBg.hasTarget

        if (useLiveBlur) {
            innerContainer?.outlineProvider = pillOutlineProvider
            innerContainer?.clipToOutline = true

            if (playBar is com.google.android.material.card.MaterialCardView) {
                playBar.setCardBackgroundColor(Color.TRANSPARENT)
                playBar.strokeColor = strokeColor
                playBar.strokeWidth = (density * 1.0f).toInt().coerceAtLeast(1)
                playBar.radius = density * 999f
                playBar.outlineProvider = pillOutlineProvider
                playBar.clipToOutline = true
            } else {
                playBar.background = null
                playBar.outlineProvider = pillOutlineProvider
                playBar.clipToOutline = true
            }

            sheenOverlay?.visibility = View.GONE
            glassOverlay?.visibility = View.VISIBLE
            if (isNightMode) {
                val tinted = ColorUtils.setAlphaComponent(bgCardColor, 0x62)
                glassOverlay?.background = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(
                        tinted,
                        ColorUtils.setAlphaComponent(bgCardColor, 0x4A),
                    ),
                ).apply {
                    cornerRadius = density * 999f
                    setStroke((density * 0.75f).toInt().coerceAtLeast(1), ContextCompat.getColor(activity, R.color.glass_pill_rim_highlight))
                }
                glassOverlay?.alpha = 1.0f
            } else {
                glassOverlay?.setBackgroundResource(R.drawable.bg_melodify_glass_bar)
                glassOverlay?.alpha = 0.50f
            }

            blurBg.refresh()
            if (wasHidden) {
                blurBg.post { blurBg.refresh() }
            }
        } else {
            glassOverlay?.visibility = View.GONE
            sheenOverlay?.visibility = View.VISIBLE
            if (playBar is com.google.android.material.card.MaterialCardView) {
                playBar.setCardBackgroundColor(bgCardColor)
                playBar.strokeColor = strokeColor
                playBar.strokeWidth = (density * 1.0f).toInt().coerceAtLeast(1)
                playBar.radius = density * 999f
            } else {
                val gradientDrawable = GradientDrawable()
                gradientDrawable.setColor(bgCardColor)
                gradientDrawable.cornerRadius = density * 999f
                gradientDrawable.setStroke((density * 1.0f).toInt().coerceAtLeast(1), strokeColor)
                playBar.background = gradientDrawable
            }
        }

        titleText?.setTextColor(primaryTextColor)
        descText?.setTextColor(secondaryTextColor)

        val tintList = ColorStateList.valueOf(iconColor)
        playPauseIcon?.imageTintList = tintList
        prevIcon?.imageTintList = tintList
        nextIcon?.imageTintList = tintList
        activity.findViewById<ImageView>(R.id.play_bar_queue_icon)?.imageTintList = tintList

        // Update the thin progress bar at the bottom of the mini-player
        val progressBar = activity.findViewById<android.widget.ProgressBar>(R.id.play_bar_progress)
        if (progressBar != null) {
            val p = MusicPlayerManager.player
            if (p != null && p.duration > 0) {
                progressBar.progress = ((p.currentPosition.toFloat() / p.duration) * 1000).toInt()
            } else {
                progressBar.progress = 0
            }
            progressBar.progressTintList = ColorStateList.valueOf(ContextCompat.getColor(progressBar.context, R.color.spotify_green))
        }
    }

    fun showQueueBottomSheet(activity: AppCompatActivity) {
        if (activity.isFinishing || activity.isDestroyed) return
        val bottomSheetDialog = BottomSheetDialog(activity, R.style.MyBottomSheetDialogTheme)
        val dialogView = activity.layoutInflater.inflate(R.layout.dialog_queue, null)
        bottomSheetDialog.setContentView(dialogView)

        val nowPlayingCover = dialogView.findViewById<ImageView>(R.id.now_playing_cover)
        val nowPlayingTitle = dialogView.findViewById<TextView>(R.id.now_playing_title)
        val nowPlayingArtist = dialogView.findViewById<TextView>(R.id.now_playing_artist)
        val queueRecyclerView = dialogView.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.queue_recycler_view)
        val queueProgressBar = dialogView.findViewById<android.widget.ProgressBar>(R.id.queue_progress_bar)
        val queueEmptyTv = dialogView.findViewById<TextView>(R.id.queue_empty_tv)

        // Setup Now Playing
        nowPlayingTitle.text = MusicPlayerManager.MUSIC_TITLE
        val artistDesc = MusicPlayerManager.MUSIC_DESCRIPTION
        nowPlayingArtist.text = if (!artistDesc.isNullOrBlank() && !artistDesc.startsWith("•")) "• $artistDesc" else (artistDesc ?: "")
        val nowPlayingImageUrl = MusicPlayerManager.IMAGE_URL
        if (!nowPlayingImageUrl.isNullOrBlank() && nowPlayingImageUrl != "<shimmer>") {
            try {
                Glide.with(nowPlayingCover.context).load(nowPlayingImageUrl.toUri()).into(nowPlayingCover)
            } catch (_: Exception) {}
        }

        queueRecyclerView.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(activity)

        val queue = MusicPlayerManager.trackQueue ?: ArrayList()
        val pos = MusicPlayerManager.track_position
        val upcomingIds = if (pos >= 0 && pos < queue.size - 1) {
            queue.subList(pos + 1, queue.size).filterNotNull()
        } else {
            ArrayList()
        }

        if (upcomingIds.isEmpty()) {
            queueEmptyTv.visibility = View.VISIBLE
            queueRecyclerView.visibility = View.GONE
            queueProgressBar.visibility = View.GONE
        } else {
            queueEmptyTv.visibility = View.GONE
            queueRecyclerView.visibility = View.GONE
            queueProgressBar.visibility = View.VISIBLE

            val idsString = upcomingIds.joinToString(",")
            ApiManager(activity).retrieveSongsByIds(idsString, object : RequestNetwork.RequestListener {
                override fun onResponse(tag: String?, response: String?, responseHeaders: HashMap<String?, Any?>?) {
                    if (activity.isFinishing || activity.isDestroyed || !bottomSheetDialog.isShowing) return
                    try {
                        val songResponse = Gson().fromJson(response, SongResponse::class.java)
                        if (songResponse?.success == true && !songResponse.data.isNullOrEmpty()) {
                            val byId = songResponse.data.filterNotNull().associateBy { it.id }
                            val songList = upcomingIds.mapNotNull { byId[it] }.toMutableList()
                            if (songList.isEmpty()) {
                                songList.addAll(songResponse.data.filterNotNull())
                            }

                            queueProgressBar.visibility = View.GONE
                            queueRecyclerView.visibility = View.VISIBLE

                            val adapter = dev.melodify.uranophilelab.adapters.QueueSongsAdapter(
                                songList,
                                onSongClick = { itemIndex ->
                                    val clickedSong = songList.getOrNull(itemIndex) ?: return@QueueSongsAdapter
                                    val currentQueue = MusicPlayerManager.trackQueue ?: ArrayList()
                                    val currentPos = MusicPlayerManager.track_position.coerceAtLeast(-1)
                                    val targetPos = currentQueue.indexOfFirst { it == clickedSong.id }.takeIf { it > currentPos }
                                        ?: (currentPos + 1 + itemIndex)
                                    if (targetPos in currentQueue.indices) {
                                        MusicPlayerManager.track_position = targetPos
                                        MusicPlayerManager.MUSIC_ID = currentQueue[targetPos]
                                        MusicPlayerManager.playTrack()
                                        bottomSheetDialog.dismiss()
                                    }
                                },
                                onRemoveClick = { itemIndex ->
                                    if (itemIndex in songList.indices) {
                                        songList.removeAt(itemIndex)
                                        val currentQueue = MusicPlayerManager.trackQueue ?: ArrayList()
                                        val currentPos = MusicPlayerManager.track_position
                                        val newQueue = ArrayList<String?>()
                                        for (i in 0..currentPos) {
                                            if (i in currentQueue.indices) newQueue.add(currentQueue[i])
                                        }
                                        for (s in songList) {
                                            s.id?.let { newQueue.add(it) }
                                        }
                                        MusicPlayerManager.trackQueue = newQueue
                                        queueRecyclerView.adapter?.notifyItemRemoved(itemIndex)
                                        queueRecyclerView.adapter?.notifyItemRangeChanged(itemIndex, songList.size - itemIndex)
                                        if (songList.isEmpty()) {
                                            queueEmptyTv.visibility = View.VISIBLE
                                            queueRecyclerView.visibility = View.GONE
                                        }
                                        Toast.makeText(activity, "Removed from queue", Toast.LENGTH_SHORT).show()
                                    }
                                },
                                onOrderChanged = {
                                    val currentQueue = MusicPlayerManager.trackQueue ?: ArrayList()
                                    val currentPos = MusicPlayerManager.track_position
                                    val newQueue = ArrayList<String?>()
                                    for (i in 0..currentPos) {
                                        if (i in currentQueue.indices) newQueue.add(currentQueue[i])
                                    }
                                    for (s in songList) {
                                        s.id?.let { newQueue.add(it) }
                                    }
                                    MusicPlayerManager.trackQueue = newQueue
                                }
                            )
                            adapter.attachDragHelper(queueRecyclerView)
                            queueRecyclerView.adapter = adapter
                        } else {
                            queueProgressBar.visibility = View.GONE
                            queueEmptyTv.visibility = View.VISIBLE
                        }
                    } catch (e: Exception) {
                        Log.e("MiniPlayerHelper", "Error parsing queue response", e)
                        queueProgressBar.visibility = View.GONE
                        queueEmptyTv.visibility = View.VISIBLE
                    }
                }

                override fun onErrorResponse(tag: String?, message: String?) {
                    if (activity.isFinishing || activity.isDestroyed || !bottomSheetDialog.isShowing) return
                    queueProgressBar.visibility = View.GONE
                    queueEmptyTv.visibility = View.VISIBLE
                }
            })
        }

        bottomSheetDialog.show()
    }

    private fun getDarkenedGlassColor(color: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        hsv[2] = (hsv[2] * 0.24f).coerceIn(0.08f, 0.16f)
        val base = Color.HSVToColor(hsv)
        return Color.argb(0xC4, Color.red(base), Color.green(base), Color.blue(base))
    }
}
