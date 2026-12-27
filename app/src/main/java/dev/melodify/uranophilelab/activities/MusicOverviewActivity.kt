package dev.melodify.uranophilelab.activities

import android.Manifest
import android.app.ProgressDialog
import android.content.ComponentName
import android.content.DialogInterface
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.transition.Fade
import android.transition.TransitionManager
import android.util.Log
import android.view.MenuItem
import android.view.View
import android.widget.ArrayAdapter
import android.widget.ImageView
import android.widget.ListAdapter
import android.widget.SeekBar
import android.widget.SeekBar.OnSeekBarChangeListener
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import dev.melodify.uranophilelab.utils.AnimatedMenuHelper
import dev.melodify.uranophilelab.utils.ListeningEventTracker
import dev.melodify.uranophilelab.utils.ShuffleUtil
import dev.melodify.uranophilelab.utils.SleepTimerManager
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.melodify.uranophilelab.model.history.SongHistoryItem
import com.google.android.material.snackbar.Snackbar
import com.google.gson.Gson
import dev.melodify.uranophilelab.BaseApplicationClass
import dev.melodify.uranophilelab.R
import dev.melodify.uranophilelab.databinding.ActivityMusicOverviewBinding
import dev.melodify.uranophilelab.databinding.MusicOverviewMoreInfoBottomSheetBinding
import dev.melodify.uranophilelab.model.AlbumItem
import dev.melodify.uranophilelab.model.BasicDataRecord
import dev.melodify.uranophilelab.network.ApiManager
import dev.melodify.uranophilelab.network.utility.RequestNetwork
import dev.melodify.uranophilelab.records.SongResponse
import dev.melodify.uranophilelab.records.sharedpref.SavedLibraries
import dev.melodify.uranophilelab.records.sharedpref.SavedLibraries.Library
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.transition.ChangeBounds
import android.view.ViewGroup
import androidx.palette.graphics.Palette
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.transition.Transition
import dev.melodify.uranophilelab.services.ActionPlaying
import dev.melodify.uranophilelab.services.MusicService
import dev.melodify.uranophilelab.services.MusicService.MyBinder
import dev.melodify.uranophilelab.utils.MusicPlayerManager
import dev.melodify.uranophilelab.utils.SharedPreferenceManager
import dev.melodify.uranophilelab.utils.TrackDownloader
import dev.melodify.uranophilelab.utils.TrackDownloader.TrackDownloadListener
import dev.melodify.uranophilelab.utils.customview.BottomSheetItemView
import dev.melodify.uranophilelab.utils.HapticUtil
import dev.melodify.uranophilelab.utils.customview.AnimatedEqualizerView
import android.graphics.RenderEffect
import android.graphics.Shader
import android.animation.ValueAnimator
import android.view.animation.AccelerateDecelerateInterpolator
import com.bumptech.glide.Glide
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import androidx.core.net.toUri
import androidx.core.view.isVisible

class MusicOverviewActivity : AppCompatActivity(), ActionPlaying, ServiceConnection {
    private val TAG = "MusicOverviewActivity"

    // private final MediaPlayer mediaPlayer = new MediaPlayer();
    private val handler = Handler(Looper.getMainLooper())
    var binding: ActivityMusicOverviewBinding? = null
    private var SONG_URL = ""
    private var ID_FROM_EXTRA: String? = ""
    private var pendingTrackId: String? = null
    private var currentRequestedId: String? = null
    private var IMAGE_URL: String? = ""
    var musicService: MusicService? = null
    private var currentLyricsList: List<Pair<Long, String>>? = null
    private var lyricsAdapter: LyricsAdapter? = null
    private var currentLyricsRecyclerView: androidx.recyclerview.widget.RecyclerView? = null
    private var lastTrackIdForLyrics: String? = null
    private var lyricsJob: kotlinx.coroutines.Job? = null
    private var isUserSeeking = false
    private var prepareRetryCount = 0
    private var lastLyricItemClickedTime = 0L
    private var lastLyricsToggledTime = 0L
    private var pendingDownloadAction: (() -> Unit)? = null

    private val requestStoragePermissionLauncher =
        registerForActivityResult(RequestMultiplePermissions()) { result ->
            if (result.containsValue(false)) {
                pendingDownloadAction = null
                Toast.makeText(this, "Storage permission is required to save downloads", Toast.LENGTH_SHORT).show()
            } else {
                pendingDownloadAction?.invoke()
                pendingDownloadAction = null
            }
        }

    private fun runWithStoragePermission(action: () -> Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ||
            (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED &&
             ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED)
        ) {
            action()
        } else {
            pendingDownloadAction = action
            requestStoragePermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                )
            )
        }
    }

    inner class LyricsAdapter(private val lyrics: List<Pair<Long, String>>) : androidx.recyclerview.widget.RecyclerView.Adapter<LyricsAdapter.ViewHolder>() {
        var activeIndex = -1

        inner class ViewHolder(val textView: android.widget.TextView) : androidx.recyclerview.widget.RecyclerView.ViewHolder(textView)

        override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): ViewHolder {
            val view = android.view.LayoutInflater.from(parent.context).inflate(R.layout.item_lyric, parent, false) as android.widget.TextView
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val text = lyrics[position].second
            holder.textView.text = text
            holder.textView.animate().cancel()

            if (position == activeIndex) {
                holder.textView.setTypeface(null, android.graphics.Typeface.BOLD)
                holder.textView.setTextColor(ContextCompat.getColor(holder.textView.context, R.color.textMain))
                holder.textView.animate().alpha(1f).scaleX(1.1f).scaleY(1.1f).setDuration(200).start()
            } else {
                holder.textView.setTypeface(null, android.graphics.Typeface.NORMAL)
                holder.textView.setTextColor(ContextCompat.getColor(holder.textView.context, R.color.textSec))
                holder.textView.animate().alpha(0.5f).scaleX(1f).scaleY(1f).setDuration(200).start()
            }

            holder.textView.setOnClickListener {
                val pos = holder.bindingAdapterPosition
                if (pos == androidx.recyclerview.widget.RecyclerView.NO_POSITION) return@setOnClickListener
                lastLyricItemClickedTime = System.currentTimeMillis()
                MusicPlayerManager.player?.seekTo(lyrics[pos].first)
            }
        }

        override fun getItemCount() = lyrics.size

        fun updateTime(timeInMillis: Long, recyclerView: androidx.recyclerview.widget.RecyclerView?) {
            var newIndex = -1
            // Use binary search for efficiency if list is large
            for (i in lyrics.indices) {
                if (lyrics[i].first <= timeInMillis) {
                    newIndex = i
                } else {
                    break
                }
            }
            
            if (newIndex != activeIndex) {
                val oldIndex = activeIndex
                activeIndex = newIndex
                
                if (oldIndex != -1) notifyItemChanged(oldIndex)
                if (activeIndex != -1) {
                    notifyItemChanged(activeIndex)
                    
                    // Keep the active item centered
                    val layoutManager = recyclerView?.layoutManager as? androidx.recyclerview.widget.LinearLayoutManager
                    if (layoutManager != null) {
                        val smoothScroller = object : androidx.recyclerview.widget.LinearSmoothScroller(recyclerView.context) {
                            override fun calculateDtToFit(viewStart: Int, viewEnd: Int, boxStart: Int, boxEnd: Int, snapPreference: Int): Int {
                                return (boxStart + (boxEnd - boxStart) / 2) - (viewStart + (viewEnd - viewStart) / 2)
                            }
                            
                            override fun calculateSpeedPerPixel(displayMetrics: android.util.DisplayMetrics): Float {
                                return 100f / displayMetrics.densityDpi
                            }
                        }
                        smoothScroller.targetPosition = activeIndex
                        layoutManager.startSmoothScroll(smoothScroller)
                    }
                }
            }
        }
    }

    private var artistsList: MutableList<SongResponse.Artist> = ArrayList()
    private val isDebugMode = false

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        showData()
    }

    // @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMusicOverviewBinding.inflate(layoutInflater)
        setContentView(binding!!.getRoot())

        binding!!.title.isSelected = true
        binding!!.description.isSelected = true
        binding!!.headerTitle?.isSelected = true

        val toggleLyrics = {
            lastLyricsToggledTime = System.currentTimeMillis()
            val parent = binding!!.root as android.view.ViewGroup
            val transition = android.transition.Fade()
            transition.duration = 300
            android.transition.TransitionManager.beginDelayedTransition(parent, transition)

            if (binding!!.lyricsRecycler.isVisible) {
                binding!!.lyricsRecycler.visibility = View.GONE
                binding!!.coverImageCard.visibility = View.VISIBLE
            } else {
                binding!!.lyricsRecycler.visibility = View.GONE
                binding!!.coverImageCard.visibility = View.GONE
                binding!!.lyricsRecycler.visibility = View.VISIBLE

                val p = MusicPlayerManager.player
                if (p != null) {
                    lyricsAdapter?.updateTime(p.currentPosition, currentLyricsRecyclerView)
                }
            }
        }

        val handleLyricsToggleRequest = {
            if (currentLyricsList.isNullOrEmpty()) {
                Toast.makeText(this, "Lyrics unavailable for this song", Toast.LENGTH_SHORT).show()
            } else {
                toggleLyrics()
            }
        }

        binding!!.coverImageCard.setOnClickListener {
            handleLyricsToggleRequest()
        }

        binding!!.coverArtFrame?.setOnClickListener {
            handleLyricsToggleRequest()
        }

        // Swipe left → next track, swipe right → previous track on the album-art area
        val swipeGestureDetector = android.view.GestureDetector(
            this,
            object : android.view.GestureDetector.SimpleOnGestureListener() {
                private val SWIPE_THRESHOLD = 80
                private val SWIPE_VELOCITY_THRESHOLD = 100

                override fun onDown(e: android.view.MotionEvent): Boolean {
                    return true
                }

                override fun onFling(
                    e1: android.view.MotionEvent?,
                    e2: android.view.MotionEvent,
                    velocityX: Float,
                    velocityY: Float
                ): Boolean {
                    val diffX = e2.x - (e1?.x ?: e2.x)
                    val diffY = e2.y - (e1?.y ?: e2.y)
                    if (kotlin.math.abs(diffX) > kotlin.math.abs(diffY) &&
                        kotlin.math.abs(diffX) > SWIPE_THRESHOLD &&
                        kotlin.math.abs(velocityX) > SWIPE_VELOCITY_THRESHOLD
                    ) {
                        if (diffX < 0) {
                            // Swipe left → next
                            HapticUtil.tap(binding?.root)
                            binding!!.nextIcon.alpha = 0.5f
                            binding!!.nextIcon.animate().alpha(1.0f).setDuration(200).start()
                            pendingTrackId = null
                            MusicPlayerManager.nextTrack()
                            currentRequestedId = MusicPlayerManager.MUSIC_ID
                        } else {
                            // Swipe right → previous
                            HapticUtil.tap(binding?.root)
                            binding!!.prevIcon.alpha = 0.5f
                            binding!!.prevIcon.animate().alpha(1.0f).setDuration(200).start()
                            pendingTrackId = null
                            MusicPlayerManager.prevTrack()
                            currentRequestedId = MusicPlayerManager.MUSIC_ID
                        }
                        return true
                    }
                    return false
                }

                override fun onSingleTapConfirmed(e: android.view.MotionEvent): Boolean {
                    val now = System.currentTimeMillis()
                    if (now - lastLyricItemClickedTime < 500) return false
                    if (now - lastLyricsToggledTime < 500) return false
                    handleLyricsToggleRequest()
                    return true
                }
            }
        )

        binding!!.coverArtFrame?.setOnTouchListener { v, event ->
            swipeGestureDetector.onTouchEvent(event)
            false
        }

        binding!!.lyricsRecycler.addOnItemTouchListener(object : androidx.recyclerview.widget.RecyclerView.SimpleOnItemTouchListener() {
            override fun onInterceptTouchEvent(rv: androidx.recyclerview.widget.RecyclerView, e: android.view.MotionEvent): Boolean {
                swipeGestureDetector.onTouchEvent(e)
                return false
            }
        })

        binding!!.queueIcon?.setOnClickListener {
            HapticUtil.tap(it)
            dev.melodify.uranophilelab.utils.MiniPlayerHelper.showQueueBottomSheet(this)
        }

        updateShuffleButtonState()

        binding!!.playPauseImage.setOnClickListener(View.OnClickListener { v: View? ->
            HapticUtil.tap(v)
            try {
                if (MusicPlayerManager.player == null) {
                    Log.e(TAG, "Player is null, cannot toggle playback")
                    Toast.makeText(this, "Media player not ready. Try again.", Toast.LENGTH_SHORT)
                        .show()
                    return@OnClickListener
                }

                // Toggle play/pause using MusicPlayerManager
                Log.i(TAG, "Play/Pause button clicked")
                MusicPlayerManager.togglePlayPause()

                // Update UI based on new state
                if (MusicPlayerManager.player?.isPlaying == true) {
                    binding!!.playPauseImage.setImageResource(R.drawable.baseline_pause_24)
                } else {
                    binding!!.playPauseImage.setImageResource(R.drawable.play_arrow_24px)
                }
                updateSeekbar()
            } catch (e: Exception) {
                Log.e(TAG, "Error toggling playback", e)
                Toast.makeText(this, "Error controlling playback. Try again.", Toast.LENGTH_SHORT)
                    .show()
            }
        })

        binding!!.seekbar.max = 100

        var lastHapticSeekProgress = -1
        binding!!.seekbar.setOnSeekBarChangeListener(object : OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, i: Int, b: Boolean) {
                if (b) {
                    val p = MusicPlayerManager.player
                    if (p != null && p.duration > 0) {
                        val previewPos = (p.duration * i) / 100L
                        binding?.elapsedDuration?.text = convertDuration(previewPos)
                    }
                    if (kotlin.math.abs(i - lastHapticSeekProgress) >= 5) {
                        HapticUtil.tick(seekBar)
                        lastHapticSeekProgress = i
                    }
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                isUserSeeking = true
                HapticUtil.tick(seekBar)
                lastHapticSeekProgress = seekBar?.progress ?: -1
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                isUserSeeking = false
                HapticUtil.tap(seekBar)
                val p = MusicPlayerManager.player
                if (p != null && p.duration > 0) {
                    val progress = seekBar?.progress ?: binding?.seekbar?.progress ?: 0
                    val playPosition = (p.duration * progress) / 100L
                    p.seekTo(playPosition)
                    binding?.elapsedDuration?.text = convertDuration(playPosition)
                }
            }
        })

        // val baseApplicationClass = getApplicationContext() as BaseApplicationClass

        binding!!.nextIcon.setOnClickListener(View.OnClickListener { v ->
            HapticUtil.tap(v)
            try {
                Log.i(TAG, "Next button clicked")
                if (MusicPlayerManager.player == null) {
                    Log.e(TAG, "Player is null, cannot skip to next track")
                    Toast.makeText(
                        this@MusicOverviewActivity,
                        "Media player not ready",
                        Toast.LENGTH_SHORT
                    ).show()
                    return@OnClickListener
                }

                // Add visual feedback
                binding!!.nextIcon.alpha = 0.5f
                binding!!.nextIcon.animate().alpha(1.0f).setDuration(200).start()

                // Call next track method
                pendingTrackId = null
                MusicPlayerManager.nextTrack()
                currentRequestedId = MusicPlayerManager.MUSIC_ID

                // Update UI state
                updateSeekbar()
                updateTrackInfo()

                // Make sure play icon reflects current state
                if (MusicPlayerManager.player?.isPlaying == true) {
                    binding!!.playPauseImage.setImageResource(R.drawable.baseline_pause_24)
                } else {
                    binding!!.playPauseImage.setImageResource(R.drawable.play_arrow_24px)
                }

                if (isDebugMode) Toast.makeText(
                    this@MusicOverviewActivity,
                    "Playing next track",
                    Toast.LENGTH_SHORT
                ).show()
            } catch (e: Exception) {
                Log.e(TAG, "Error skipping to next track", e)
                Toast.makeText(
                    this@MusicOverviewActivity,
                    "Error skipping to next track",
                    Toast.LENGTH_SHORT
                ).show()
            }
        })

        binding!!.prevIcon.setOnClickListener(View.OnClickListener { v ->
            HapticUtil.tap(v)
            try {
                Log.i(TAG, "Previous button clicked")
                if (MusicPlayerManager.player == null) {
                    Log.e(TAG, "Player is null, cannot skip to previous track")
                    Toast.makeText(
                        this@MusicOverviewActivity,
                        "Media player not ready",
                        Toast.LENGTH_SHORT
                    ).show()
                    return@OnClickListener
                }

                // Add visual feedback
                binding!!.prevIcon.alpha = 0.5f
                binding!!.prevIcon.animate().alpha(1.0f).setDuration(200).start()

                // If we're already at the beginning of the track, go to previous track
                // Otherwise just restart the current track
                val player = MusicPlayerManager.player
                if (player != null && player.currentPosition > 3000) {
                    player.seekTo(0)
                    if (isDebugMode) Toast.makeText(
                        this@MusicOverviewActivity,
                        "Restarting current track",
                        Toast.LENGTH_SHORT
                    )
                        .show()
                } else {
                    // Call previous track method
                    pendingTrackId = null
                    MusicPlayerManager.prevTrack()
                    currentRequestedId = MusicPlayerManager.MUSIC_ID
                    if (isDebugMode) Toast.makeText(
                        this@MusicOverviewActivity,
                        "Playing previous track",
                        Toast.LENGTH_SHORT
                    ).show()
                }

                // Update UI state
                updateSeekbar()
                updateTrackInfo()

                // Make sure play icon reflects current state
                if (MusicPlayerManager.player?.isPlaying == true) {
                    binding!!.playPauseImage.setImageResource(R.drawable.baseline_pause_24)
                } else {
                    binding!!.playPauseImage.setImageResource(R.drawable.play_arrow_24px)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error going to previous track", e)
                Toast.makeText(
                    this@MusicOverviewActivity,
                    "Error going to previous track",
                    Toast.LENGTH_SHORT
                ).show()
            }
        })

        binding!!.repeatIcon.setOnClickListener(View.OnClickListener { v ->
            HapticUtil.tap(v)
            try {
                // Cycle through all three repeat modes
                val player = MusicPlayerManager.player ?: return@OnClickListener
                val currentMode: Int = player.repeatMode
                val newMode: Int
                val modeMessage: String?
                when (currentMode) {
                    Player.REPEAT_MODE_OFF -> {
                        newMode = Player.REPEAT_MODE_ONE
                        modeMessage = "Repeat One"
                    }

                    Player.REPEAT_MODE_ONE -> {
                        newMode = Player.REPEAT_MODE_ALL
                        modeMessage = "Repeat All"
                    }

                    Player.REPEAT_MODE_ALL -> {
                        newMode = Player.REPEAT_MODE_OFF
                        modeMessage = "Repeat Off"
                    }

                    else -> {
                        newMode = Player.REPEAT_MODE_OFF
                        modeMessage = "Repeat Off"
                    }
                }

                player.repeatMode = newMode

                // Update UI to reflect the current mode
                updateRepeatButtonUI()

                if (isDebugMode) Toast.makeText(
                    this@MusicOverviewActivity,
                    modeMessage,
                    Toast.LENGTH_SHORT
                ).show()

                Log.i(TAG, "Repeat mode changed to: $newMode")
            } catch (e: Exception) {
                Log.e(TAG, "Error changing repeat mode", e)
                Toast.makeText(
                    this@MusicOverviewActivity,
                    "Error changing repeat mode",
                    Toast.LENGTH_SHORT
                ).show()
            }
        })

        binding!!.shuffleIcon.setOnClickListener { v ->
            HapticUtil.tap(v)
            val player = MusicPlayerManager.player
            if (player != null) {
                val newShuffleState = !player.shuffleModeEnabled
                player.shuffleModeEnabled = newShuffleState
                if (newShuffleState) {
                    val queue = MusicPlayerManager.trackQueue?.filterNotNull()
                    if (!queue.isNullOrEmpty()) {
                        val currentId = MusicPlayerManager.MUSIC_ID
                        val currentSong = mSongResponse?.data?.firstOrNull()
                        val artistMap = mutableMapOf<String, String>()
                        if (currentId != null && currentSong != null) {
                            val primaryArtist = currentSong.artists?.primary?.firstOrNull()
                            val artist = primaryArtist?.id ?: primaryArtist?.name() ?: ""
                            artistMap[currentId] = artist
                        }
                        val shuffled = ShuffleUtil.shuffleTrackIds(queue, artistMap)
                        MusicPlayerManager.trackQueue = shuffled.toMutableList()
                        if (currentId != null) {
                            val newPos = MusicPlayerManager.trackQueue?.indexOf(currentId) ?: -1
                            if (newPos != -1) MusicPlayerManager.track_position = newPos
                        }
                    }
                    binding!!.shuffleIcon.imageTintList =
                        ColorStateList.valueOf(getResources().getColor(R.color.spotify_green))
                } else {
                    binding!!.shuffleIcon.imageTintList = ColorStateList.valueOf(
                        getResources().getColor(
                            R.color.textSec
                        )
                    )
                }
            }
            if (isDebugMode) Toast.makeText(
                this@MusicOverviewActivity,
                "Shuffle Mode Changed.",
                Toast.LENGTH_SHORT
            ).show()
        }

        binding?.favoriteIcon?.setOnClickListener { v ->
            HapticUtil.confirm(v)
            val songId = activeTrackId()
            if (songId.isNullOrEmpty()) return@setOnClickListener

            val (finalTitle, primaryArtist, coverUrl) = getCurrentTrackMetadata()
            val songItem = SongHistoryItem(
                id = songId,
                title = finalTitle,
                artist = primaryArtist,
                imageUrl = coverUrl
            )
            val prefs = SharedPreferenceManager.getInstance(this)
            val added = prefs.toggleFavorite(songItem)
            if (added) {
                ListeningEventTracker.onTrackLiked(songId)
            } else {
                ListeningEventTracker.onTrackUnliked(songId)
            }
            updateFavoriteStatus()
            val msg = if (added) "Added to Favorites" else "Removed from Favorites"
            Snackbar.make(binding!!.root, msg, Snackbar.LENGTH_SHORT).show()
        }

        binding!!.shareIcon.setOnClickListener(View.OnClickListener { v ->
            HapticUtil.tap(v)
            if (SHARE_URL.isBlank()) return@OnClickListener
            activeTrackId()?.let { ListeningEventTracker.onTrackShared(it) }
            val sendIntent = Intent()
            sendIntent.action = Intent.ACTION_SEND
            sendIntent.putExtra(Intent.EXTRA_TEXT, SHARE_URL)
            sendIntent.type = "text/plain"
            startActivity(sendIntent)
        })

        binding!!.collapseIcon?.setOnClickListener { v ->
            HapticUtil.tap(v)
            finish()
        }

        binding!!.moreIcon.setOnClickListener(View.OnClickListener { v ->
            HapticUtil.tap(v)
            val song = mSongResponse?.data?.getOrNull(0)
            if (song == null) {
                Toast.makeText(this@MusicOverviewActivity, "Track info still loading...", Toast.LENGTH_SHORT).show()
                return@OnClickListener
            }
            val bottomSheetDialog = BottomSheetDialog(
                this@MusicOverviewActivity,
                R.style.MyBottomSheetDialogTheme
            )
            val _binding = MusicOverviewMoreInfoBottomSheetBinding
                .inflate(layoutInflater)
            val (metaTitle, metaArtist, metaCover) = getCurrentTrackMetadata()
            _binding.albumTitle.text = metaTitle
            _binding.albumSubTitle.text = metaArtist
            if (!metaCover.isBlank() && metaCover != "<shimmer>") {
                Glide.with(_binding.coverImage.context).load(metaCover.toUri()).into(_binding.coverImage)
            } else {
                _binding.coverImage.setImageResource(R.drawable.headphone)
            }
            val linearLayout = _binding.main

            _binding.goToAlbum.setOnClickListener(View.OnClickListener {
                if (song.album == null) return@OnClickListener
                val album = song.album
                startActivity(
                    Intent(this@MusicOverviewActivity, ListActivity::class.java)
                        .putExtra("type", "album")
                        .putExtra("id", album.id)
                        .putExtra("data", Gson().toJson(AlbumItem(album.name(), "", "", album.id)))
                )
            })

            _binding.addToLibrary.setOnClickListener(View.OnClickListener {
                bottomSheetDialog.dismiss()
                val songId = activeTrackId()
                if (songId.isNullOrEmpty()) return@OnClickListener
                val (finalTitle, primaryArtist, coverUrl) = getCurrentTrackMetadata()
                AnimatedMenuHelper.showAddToPlaylistDialog(
                    activity = this@MusicOverviewActivity,
                    songId = songId,
                    songTitle = finalTitle,
                    artist = primaryArtist,
                    coverUrl = coverUrl
                )
            })

            if (TrackDownloader.isAlreadyDownloaded(song.name(), song.id)) {
                _binding.download.titleTextView?.text = "Download Manager"
            }

            _binding.download.setOnClickListener(View.OnClickListener { _: View? ->
                if (TrackDownloader.isAlreadyDownloaded(song.name(), song.id)) {
                    startActivity(
                        Intent(
                            this@MusicOverviewActivity,
                            DownloadManagerActivity::class.java
                        )
                    )
                    return@OnClickListener
                }
                val downloadBindingRef = java.lang.ref.WeakReference(_binding)
                val dialogRef = java.lang.ref.WeakReference(bottomSheetDialog)
                runWithStoragePermission {
                    val progressDialog = ProgressDialog(this@MusicOverviewActivity)
                    progressDialog.setMessage("Downloading...")
                    progressDialog.setCancelable(false)
                    progressDialog.setCanceledOnTouchOutside(false)
                    val settingsMgr = SettingsActivity.SettingsSharedPrefManager(this@MusicOverviewActivity)
                    val downloadFormat = TrackDownloader.DownloadFormat.fromExtension(
                        settingsMgr.downloadFormat
                    )
                    TrackDownloader.downloadAndEmbedMetadata(
                        this@MusicOverviewActivity,
                        song,
                        downloadFormat,
                        object : TrackDownloadListener {
                        override fun onStarted() {
                            if (isFinishing || isDestroyed) return
                            runCatching { progressDialog.show() }
                        }

                        override fun onFinished() {
                            runCatching { if (progressDialog.isShowing) progressDialog.dismiss() }
                            if (isFinishing || isDestroyed) return
                            if (TrackDownloader.isAlreadyDownloaded(song.name(), song.id)) {
                                Toast.makeText(
                                    this@MusicOverviewActivity, "Successfully Downloaded.",
                                    Toast.LENGTH_SHORT
                                ).show()
                                if (dialogRef.get()?.isShowing == true) {
                                    downloadBindingRef.get()?.download?.titleTextView?.text = "Download Manager"
                                }
                            }
                        }

                        override fun onError(errorMessage: String?) {
                            runCatching { if (progressDialog.isShowing) progressDialog.dismiss() }
                            if (isFinishing || isDestroyed) return
                            Toast.makeText(
                                this@MusicOverviewActivity,
                                errorMessage,
                                Toast.LENGTH_SHORT
                            ).show()
                            val alertDialogBuilder = MaterialAlertDialogBuilder(
                                this@MusicOverviewActivity
                            )
                            alertDialogBuilder.setTitle("Error")
                            alertDialogBuilder.setMessage(errorMessage)
                            alertDialogBuilder.setPositiveButton(
                                "OK"
                            ) { dialogInterface: DialogInterface?, _: Int -> dialogInterface?.dismiss() }
                            alertDialogBuilder.show()
                        }
                    })
                }
            })

            _binding.playbackOptions.setOnClickListener {
                bottomSheetDialog.dismiss()
                showPlaybackOptionsBottomSheet()
            }

            for (artist in artistsList) {
                try {
                    val images = artist.image
                    val imgUrl = if (images.isNullOrEmpty())
                        ""
                    else
                        images.get(images.size - 1)?.url ?: ""
                    val bottomSheetItemView = BottomSheetItemView(
                        this@MusicOverviewActivity,
                        artist.name(), imgUrl, artist.id
                    )
                    bottomSheetItemView.setFocusable(true)
                    bottomSheetItemView.isClickable = true
                    bottomSheetItemView.setOnClickListener {
                        Log.i(TAG, "BottomSheetItemView: onCLicked!")
                        startActivity(
                            Intent(this@MusicOverviewActivity, ArtistProfileActivity::class.java)
                                .putExtra(
                                    "data", Gson().toJson(
                                        BasicDataRecord(artist.id, artist.name(), "", imgUrl)
                                    )
                                )
                        )
                    }
                    linearLayout.addView(bottomSheetItemView)
                } catch (e: Exception) {
                    Log.e(TAG, "BottomSheetDialog: ", e)
                }
            }
            bottomSheetDialog.setContentView(_binding.getRoot())
            bottomSheetDialog.create()
            bottomSheetDialog.show()
        })

        showData()

        updateTrackInfo()
    }

    override fun onResume() {
        super.onResume()

        // Bind to the service
        val intent = Intent(this, MusicService::class.java)
        bindService(intent, this, BIND_AUTO_CREATE)

        updateFavoriteStatus()

        // Update UI with current playback state
        if (MusicPlayerManager.player != null) {
            updateTrackInfo()
            updateSeekbar()
        }
    }

    override fun onPause() {
        super.onPause()

        // Remove callbacks to prevent leaks
        handler.removeCallbacks(runnable)
        mHandler.removeCallbacks(mUpdateTimeTask)

        musicService?.setCallback(null)

        // Unbind from service
        try {
            unbindService(this)
        } catch (e: Exception) {
            Log.e(TAG, "Error unbinding service", e)
        }
    }

    override fun onStop() {
        super.onStop()
        // Ensure we're not updating UI when activity is in background
        handler.removeCallbacks(runnable)
        mHandler.removeCallbacks(mUpdateTimeTask)
    }

    override fun onDestroy() {
        pendingDownloadAction = null
        lyricsJob?.cancel()
        musicService?.setCallback(null)
        musicService = null
        handler.removeCallbacksAndMessages(null)
        mHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
        binding = null
    }

    override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
        val binder = service as MyBinder
        musicService = binder.service
        musicService?.setCallback(this@MusicOverviewActivity)
        Log.i(TAG, "onServiceConnected: ")
    }

    override fun onServiceDisconnected(name: ComponentName?) {
        Log.e(TAG, "onServiceDisconnected: ")
        musicService = null
    }

    private var SHARE_URL = ""

    fun showData() {
        val apiManager = ApiManager(this)
        val ID = intent.getStringExtra("id") ?: intent.extras?.getString("id", "") ?: ""
        if (ID.isEmpty()) {
            pendingTrackId = null
            currentRequestedId = null
            return
        }
        ID_FROM_EXTRA = ID
        currentRequestedId = ID
        val isTargetAlreadyLoaded = MusicPlayerManager.MUSIC_ID == ID &&
            MusicPlayerManager.player != null &&
            MusicPlayerManager.player?.playbackState != Player.STATE_IDLE
        pendingTrackId = if (isTargetAlreadyLoaded) null else ID

        updateFavoriteStatus()
        if (isTargetAlreadyLoaded) {
            updateSeekbar()
            if (MusicPlayerManager.player?.isPlaying == true) binding!!.playPauseImage.setImageResource(
                R.drawable.baseline_pause_24
            )
            else binding!!.playPauseImage.setImageResource(R.drawable.play_arrow_24px)
        }

        val prepareLoadingUiForPendingTrack = {
            mSongResponse = null
            SHARE_URL = ""
            artistsList.clear()
            lyricsJob?.cancel()
            lastTrackIdForLyrics = null
            currentLyricsList = null
            lyricsAdapter = null
            currentLyricsRecyclerView = null
            currentLoadedImageUrl = null
            binding?.lyricsRecycler?.visibility = View.GONE
            binding?.coverImageCard?.visibility = View.VISIBLE
            binding?.title?.text = "loading..."
            binding?.description?.text = ""
            binding?.headerTitle?.text = getString(R.string.app_name)
        }

        val requestListener: RequestNetwork.RequestListener =
            object : RequestNetwork.RequestListener {
                override fun onResponse(
                    tag: String?,
                    response: String?,
                    responseHeaders: HashMap<String?, Any?>?
                ) {
                    lifecycleScope.launch(Dispatchers.IO) {
                        val songResponse = try {
                            Gson().fromJson(response, SongResponse::class.java)
                        } catch (e: Exception) { null }

                        if (songResponse != null && songResponse.success) {
                            SharedPreferenceManager.getInstance(applicationContext)
                                .setSongResponseById(ID, songResponse)
                        }

                        withContext(Dispatchers.Main) {
                            if (isFinishing || isDestroyed || binding == null) return@withContext
                            if (currentRequestedId != null && currentRequestedId != ID) return@withContext
                            if (songResponse != null && songResponse.success) {
                                onSongFetched(songResponse)
                            } else {
                                val cached = SharedPreferenceManager.getInstance(this@MusicOverviewActivity).getSongResponseById(ID)
                                if (cached != null) {
                                    onSongFetched(cached)
                                } else {
                                    if (pendingTrackId == ID) pendingTrackId = null
                                    finish()
                                }
                            }
                        }
                    }
                }

                override fun onErrorResponse(tag: String?, message: String?) {
                    if (isFinishing || isDestroyed || binding == null) return
                    if (currentRequestedId != null && currentRequestedId != ID) return
                    val cached = SharedPreferenceManager.getInstance(this@MusicOverviewActivity).getSongResponseById(ID)
                    if (cached != null) {
                        onSongFetched(cached)
                    } else {
                        if (pendingTrackId == ID) pendingTrackId = null
                        Toast.makeText(this@MusicOverviewActivity, message, Toast.LENGTH_SHORT).show()
                    }
                }
            }

        if (intent.getStringExtra("type") == "clear") {
            MusicPlayerManager.trackQueue = ArrayList(mutableListOf<String?>(ID))
        }
        if ((ID.startsWith("http") || ID.startsWith("www")) && ID.contains("jiosaavn.com")) {
            if (!isTargetAlreadyLoaded) prepareLoadingUiForPendingTrack()
            apiManager.retrieveSongByLink(ID, requestListener)
        } else {
            val cached = SharedPreferenceManager.getInstance(this@MusicOverviewActivity).getSongResponseById(ID)
            if (cached != null) {
                pendingTrackId = null
                onSongFetched(cached)
            } else {
                if (!isTargetAlreadyLoaded) prepareLoadingUiForPendingTrack()
                apiManager.retrieveSongById(ID, null, requestListener)
            }
        }
    }

    private var mSongResponse: SongResponse? = null

    private fun onSongFetched(songResponse: SongResponse, forced: Boolean = false) {
        if (isFinishing || isDestroyed || binding == null) return
        pendingTrackId = null
        mSongResponse = songResponse
        MusicPlayerManager.CURRENT_TRACK = mSongResponse
        val song = songResponse.data?.getOrNull(0) ?: return
        val targetSongId = song.id?.takeIf { it.isNotBlank() } ?: ID_FROM_EXTRA
        ID_FROM_EXTRA = targetSongId
        currentRequestedId = targetSongId
        
        val primaryArtistName = song.artists?.primary?.firstOrNull()?.name()
        val albumName = song.album?.name()

        binding!!.title.text = song.name()
        binding!!.description.text = if (!primaryArtistName.isNullOrEmpty()) primaryArtistName else song.copyright ?: ""
        
        binding!!.title.isSelected = true
        binding!!.description.isSelected = true
        binding!!.headerTitle?.isSelected = true
        binding!!.headerTitle?.text = if (!albumName.isNullOrEmpty()) albumName else (primaryArtistName ?: getString(R.string.app_name))
        binding!!.headerTitle?.isSelected = true
        val image = song.image
        IMAGE_URL = if (!image.isNullOrEmpty()) image[image.size - 1]?.url ?: "" else ""
        SHARE_URL = song.url ?: ""
        if (!IMAGE_URL.isNullOrEmpty()) {
            loadArtworkAndApplyDynamicTheme(IMAGE_URL)
        }
        val downloadUrls = song.downloadUrl

        artistsList = song.artists?.primary?.filterNotNull()?.toMutableList() ?: mutableListOf()

        val primaryArtist = if (artistsList.size > 0) artistsList[0].name() else ""
        SharedPreferenceManager.getInstance(this).addSongToHistory(
            SongHistoryItem(
                id = targetSongId,
                title = song.name(),
                artist = primaryArtist,
                imageUrl = IMAGE_URL
            )
        )

        updateFavoriteStatus()

        val isSameTrackAlreadyLoaded = MusicPlayerManager.MUSIC_ID == targetSongId &&
            MusicPlayerManager.player != null &&
            MusicPlayerManager.player?.playbackState != Player.STATE_IDLE

        if (!isSameTrackAlreadyLoaded || forced) {
            MusicPlayerManager.setMusicDetails(
                IMAGE_URL, binding!!.title.text.toString(),
                binding!!.description.text.toString(), targetSongId
            )
            MusicPlayerManager.resolveStreamAndPlay(song, this)
        }

        if (lastTrackIdForLyrics != targetSongId || currentLyricsList == null) {
            fetchLyricsForCurrentSong(song)
        }
    }

    private fun fetchLyricsForCurrentSong(song: SongResponse.Song) {
        if (isFinishing || isDestroyed || binding == null) return
        lastTrackIdForLyrics = song.id ?: ID_FROM_EXTRA
        val wasVisible = binding?.lyricsRecycler?.isVisible == true

        val recView = binding!!.lyricsRecycler
        recView.visibility = View.GONE
        binding!!.coverImageCard.visibility = View.VISIBLE
        
        currentLyricsList = null
        lyricsAdapter = null
        currentLyricsRecyclerView = null
        
        val durationInSecs = (song.duration ?: -1.0).toInt()
        val artistName = if (!song.artists?.primary.isNullOrEmpty()) song.artists.primary[0]?.name() ?: "" else ""
        
        lyricsJob?.cancel()
        lyricsJob = lifecycleScope.launch(Dispatchers.IO) {
            try {
                val fetchedLyrics = com.samyak.lrclib.LrcLib.getLyrics(
                    title = song.name(),
                    artist = artistName,
                    duration = durationInSecs
                ).getOrNull()

                withContext(Dispatchers.Main) {
                    if (isFinishing || isDestroyed || binding == null) return@withContext
                    if (!fetchedLyrics.isNullOrEmpty()) {
                        val sentencesMap = com.samyak.lrclib.LrcLib.Lyrics(fetchedLyrics).sentences
                        if (!sentencesMap.isNullOrEmpty()) {
                            val list = sentencesMap.toList()
                            currentLyricsList = list
                            Log.i(TAG, "Fetched ${list.size} lyric lines")

                            val rv = binding?.lyricsRecycler ?: return@withContext
                            lyricsAdapter = LyricsAdapter(list)
                            rv.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(this@MusicOverviewActivity)
                            rv.adapter = lyricsAdapter
                            currentLyricsRecyclerView = rv

                            if (wasVisible) {
                                rv.visibility = View.VISIBLE
                                binding?.coverImageCard?.visibility = View.GONE
                            }
                        }
                    } else {
                        Log.i(TAG, "No lyrics found for this song")
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to fetch lyrics", e)
            }
        }
    }



    private var currentLoadedImageUrl: String? = null

    private fun loadArtworkAndApplyDynamicTheme(imageUrl: String?) {
        val b = binding ?: return
        if (imageUrl.isNullOrBlank() || imageUrl == "<shimmer>") return
        if (imageUrl == currentLoadedImageUrl) return
        currentLoadedImageUrl = imageUrl

        Glide.with(this)
            .asBitmap()
            .load(imageUrl.toUri())
            .into(object : CustomTarget<Bitmap>() {
                override fun onResourceReady(
                    resource: Bitmap,
                    transition: Transition<in Bitmap>?
                ) {
                    if (isFinishing || isDestroyed || binding == null) return
                    b.coverImage.setImageBitmap(resource)

                    Palette.from(resource).generate { palette ->
                        if (isFinishing || isDestroyed || binding == null || palette == null) return@generate

                        val vibrant = palette.getVibrantColor(0)
                        val darkVibrant = palette.getDarkVibrantColor(0)
                        val muted = palette.getMutedColor(0)
                        val darkMuted = palette.getDarkMutedColor(0)
                        val dominant = palette.getDominantColor(0)

                        val primaryColor = when {
                            vibrant != 0 -> vibrant
                            darkVibrant != 0 -> darkVibrant
                            muted != 0 -> muted
                            darkMuted != 0 -> darkMuted
                            dominant != 0 -> dominant
                            else -> 0xFF2A150D.toInt()
                        }

                        val isNight = isNightMode()
                        val dynamicGradient = if (isNight) {
                            val topColor = adjustColorDarkness(primaryColor, 0.70f)
                            val centerColor = adjustColorDarkness(primaryColor, 0.22f)
                            val bottomColor = Color.parseColor("#121212")
                            GradientDrawable(
                                GradientDrawable.Orientation.TOP_BOTTOM,
                                intArrayOf(topColor, centerColor, bottomColor)
                            )
                        } else {
                            val topColor = adjustColorLightness(primaryColor, 0.25f, 0.95f)
                            val centerColor = adjustColorLightness(primaryColor, 0.10f, 0.98f)
                            val bottomColor = Color.parseColor("#FFFFFF")
                            GradientDrawable(
                                GradientDrawable.Orientation.TOP_BOTTOM,
                                intArrayOf(topColor, centerColor, bottomColor)
                            )
                        }

                        b.main.background = dynamicGradient
                    }
                }

                override fun onLoadCleared(placeholder: Drawable?) {}
            })
    }

    private fun isNightMode(): Boolean {
        val nightModeFlags = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return nightModeFlags == Configuration.UI_MODE_NIGHT_YES
    }

    private fun adjustColorDarkness(color: Int, factor: Float): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        hsv[2] = (hsv[2] * factor).coerceIn(0f, 1f)
        return Color.HSVToColor(hsv)
    }

    private fun adjustColorLightness(color: Int, saturationFactor: Float, valueFactor: Float): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        hsv[1] = (hsv[1] * saturationFactor).coerceIn(0.05f, 0.40f)
        hsv[2] = valueFactor.coerceIn(0.85f, 1.0f)
        return Color.HSVToColor(hsv)
    }

    fun backPress(view: View?) {
        finish()
    }

    @OptIn(markerClass = [UnstableApi::class])
    fun prepareMediaPLayer() {
        try {
            MusicPlayerManager.prepareMediaPlayer()
            prepareRetryCount = 0

            // Wait until player is actually ready
            val p = MusicPlayerManager.player
            if (p != null && p.duration > 0) {
                binding?.totalDuration?.text = convertDuration(p.duration)
            } else {
                // If duration is not yet available, set a default or retry
                binding?.totalDuration?.text = "00:00"
                // Schedule a retry to get the duration
                handler.postDelayed({
                    if (!isFinishing && !isDestroyed && binding != null) {
                        val p2 = MusicPlayerManager.player
                        if (p2 != null && p2.duration > 0) {
                            binding?.totalDuration?.text = convertDuration(p2.duration)
                        }
                    }
                }, 500)
            }

            // Set play state
            if (MusicPlayerManager.player?.isPlaying == true) {
                binding?.playPauseImage?.setImageResource(R.drawable.baseline_pause_24)
            } else {
                binding?.playPauseImage?.setImageResource(R.drawable.play_arrow_24px)
            }
            updateSeekbar()
        } catch (e: Exception) {
            Log.e(TAG, "Error preparing media player", e)
            if (prepareRetryCount < 3) {
                prepareRetryCount++
                Toast.makeText(this, "Error playing track. Retrying...", Toast.LENGTH_SHORT).show()
                handler.postDelayed({
                    if (!isFinishing && !isDestroyed) {
                        this.prepareMediaPLayer()
                    }
                }, 1000)
            } else {
                prepareRetryCount = 0
                Toast.makeText(this, "Unable to play this track.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private val runnable = Runnable { this.updateSeekbar() }

    fun updateSeekbar() {
        handler.removeCallbacks(runnable)
        if (isFinishing || isDestroyed || binding == null) return
        try {
            if (MusicPlayerManager.player == null) {
                Log.e(TAG, "Player is null in updateSeekbar")
                return
            }

            val p = MusicPlayerManager.player ?: return

            val duration: Long = p.duration
            val currentPosition: Long = p.currentPosition

            if (duration > 0) {
                if (!isUserSeeking) {
                    val progress = ((currentPosition.toFloat() / duration) * 100).toInt().coerceIn(0, 100)
                    binding?.seekbar?.progress = progress
                    binding?.elapsedDuration?.text = convertDuration(currentPosition)
                }

                lyricsAdapter?.updateTime(currentPosition, currentLyricsRecyclerView)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Exception in updateSeekbar", e)
        }
        if (!isFinishing && !isDestroyed) {
            val isPlaying = MusicPlayerManager.player?.isPlaying == true
            handler.postDelayed(runnable, if (isPlaying) 250L else 1000L)
        }
    }

    private val mHandler = Handler(Looper.getMainLooper())
    private val mUpdateTimeTask = Runnable { this.updateTrackInfo() }

    private fun getCurrentTrackMetadata(): Triple<String, String, String> {
        val currentTrackData = MusicPlayerManager.CURRENT_TRACK?.data?.firstOrNull()
        val managerImage = MusicPlayerManager.IMAGE_URL
        val localImage = IMAGE_URL
        val managerTitle = MusicPlayerManager.MUSIC_TITLE
        val managerDesc = MusicPlayerManager.MUSIC_DESCRIPTION
        val bindingTitle = binding?.title?.text?.toString()
        val bindingDesc = binding?.description?.text?.toString()

        // 1. Cover URL
        val coverUrl = when {
            !managerImage.isNullOrBlank() && managerImage != "<shimmer>" -> managerImage
            !localImage.isNullOrBlank() && localImage != "<shimmer>" -> localImage
            !currentTrackData?.image.isNullOrEmpty() -> currentTrackData?.image?.lastOrNull()?.url ?: ""
            !mSongResponse?.data.isNullOrEmpty() -> mSongResponse?.data?.firstOrNull()?.image?.lastOrNull()?.url ?: ""
            else -> ""
        }

        // 2. Title
        val title = when {
            !bindingTitle.isNullOrBlank() && bindingTitle != "loading..." -> bindingTitle
            !managerTitle.isNullOrBlank() -> managerTitle
            currentTrackData != null -> currentTrackData.name()
            !mSongResponse?.data.isNullOrEmpty() -> mSongResponse?.data?.firstOrNull()?.name() ?: "Unknown Track"
            else -> "Unknown Track"
        }

        // 3. Artist
        val artist = when {
            !managerDesc.isNullOrBlank() -> managerDesc
            !bindingDesc.isNullOrBlank() -> bindingDesc
            !currentTrackData?.artists?.primary.isNullOrEmpty() -> currentTrackData?.artists?.primary?.firstOrNull()?.name() ?: ""
            artistsList.isNotEmpty() -> artistsList[0].name()
            else -> ""
        }

        return Triple(title, artist, coverUrl)
    }

    private fun updateTrackInfo() {
        mHandler.removeCallbacks(mUpdateTimeTask)
        if (isFinishing || isDestroyed || binding == null) return

        val awaitingId = pendingTrackId
        if (!awaitingId.isNullOrBlank()) {
            if (MusicPlayerManager.MUSIC_ID != awaitingId) {
                if (!isFinishing && !isDestroyed) {
                    mHandler.postDelayed(mUpdateTimeTask, 1000)
                }
                return
            }
            pendingTrackId = null
        }

        val playerImage = MusicPlayerManager.IMAGE_URL
        if (!playerImage.isNullOrBlank() && playerImage != "<shimmer>") {
            IMAGE_URL = playerImage
        }
        val playerId = MusicPlayerManager.MUSIC_ID
        if (!playerId.isNullOrBlank()) {
            ID_FROM_EXTRA = playerId
        }

        val currentTrackData = MusicPlayerManager.CURRENT_TRACK?.data?.getOrNull(0)
        if (currentTrackData != null) {
            mSongResponse = MusicPlayerManager.CURRENT_TRACK
            SHARE_URL = currentTrackData.url ?: SHARE_URL
            artistsList = currentTrackData.artists?.primary?.filterNotNull()?.toMutableList() ?: artistsList
        }
        updateShuffleButtonState()

        updateFavoriteStatus()

        val currentTitle = binding?.title?.text?.toString() ?: ""
        if (currentTitle != MusicPlayerManager.MUSIC_TITLE) {
            binding?.title?.text = MusicPlayerManager.MUSIC_TITLE
            loadArtworkAndApplyDynamicTheme(MusicPlayerManager.IMAGE_URL)
        }
        if (currentTrackData != null && !playerId.isNullOrBlank() && lastTrackIdForLyrics != playerId) {
            fetchLyricsForCurrentSong(currentTrackData)
        }

        if (binding?.description?.text?.toString() != MusicPlayerManager.MUSIC_DESCRIPTION) {
            binding?.description?.text = MusicPlayerManager.MUSIC_DESCRIPTION
        }
        val p = MusicPlayerManager.player ?: return
        if (p.duration > 0) {
            if (!isUserSeeking) {
                val progress = ((p.currentPosition.toFloat() / p.duration) * 100).toInt().coerceIn(0, 100)
                binding?.seekbar?.progress = progress
                binding?.elapsedDuration?.text = convertDuration(p.currentPosition)
            }
            val secondaryProgress = ((p.bufferedPosition.toFloat() / p.duration) * 100).toInt().coerceIn(0, 100)
            binding?.seekbar?.secondaryProgress = secondaryProgress
            binding?.totalDuration?.text = convertDuration(p.duration)
        } else {
            if (!isUserSeeking) {
                binding?.seekbar?.progress = 0
                binding?.elapsedDuration?.text = "00:00"
            }
            binding?.seekbar?.secondaryProgress = 0
            binding?.totalDuration?.text = "00:00"
        }

        val isPlaying = p.isPlaying
        if (isPlaying) binding?.playPauseImage?.setImageResource(
            R.drawable.baseline_pause_24
        )
        else binding?.playPauseImage?.setImageResource(R.drawable.play_arrow_24px)

        binding?.nowPlayingEqualizer?.let { eq ->
            eq.visibility = if (isPlaying) View.VISIBLE else View.GONE
            eq.isAnimating = isPlaying
        }

        // Update repeat and shuffle button UI
        updateRepeatButtonUI()

        if (p.shuffleModeEnabled) binding?.shuffleIcon?.imageTintList = ColorStateList.valueOf(getResources().getColor(R.color.spotify_green))
        else binding?.shuffleIcon?.imageTintList = ColorStateList.valueOf(getResources().getColor(R.color.textSec))

        if (!isFinishing && !isDestroyed) {
            mHandler.postDelayed(mUpdateTimeTask, 1000)
        }
    }

    private fun updateShuffleButtonState() {
        val shuffleIcon = binding?.shuffleIcon ?: return
        val canShuffle = (MusicPlayerManager.trackQueue?.size ?: 0) > 1
        shuffleIcon.visibility = View.VISIBLE
        shuffleIcon.isEnabled = canShuffle
        shuffleIcon.isClickable = canShuffle
        shuffleIcon.alpha = if (canShuffle) 1f else 0.35f
    }

    private fun updateRepeatButtonUI() {
        val b = binding ?: return
        val p = MusicPlayerManager.player ?: return
        val repeatMode: Int = p.repeatMode

        val tintColor: Int
        when (repeatMode) {
            Player.REPEAT_MODE_ONE -> {
                tintColor = getResources().getColor(R.color.spotify_green, theme)
                try {
                    b.repeatIcon.setImageResource(R.drawable.repeat_one_24px)
                } catch (e: Exception) {
                    Log.e(TAG, "Error setting repeat_one icon: " + e.message)
                    b.repeatIcon.setImageResource(R.drawable.repeat_24px)
                }
            }

            Player.REPEAT_MODE_ALL -> {
                tintColor = getResources().getColor(R.color.spotify_green, theme)
                b.repeatIcon.setImageResource(R.drawable.repeat_24px)
            }

            Player.REPEAT_MODE_OFF -> {
                tintColor = getResources().getColor(R.color.textSec, theme)
                b.repeatIcon.setImageResource(R.drawable.repeat_24px)
            }

            else -> {
                tintColor = getResources().getColor(R.color.textSec, theme)
                b.repeatIcon.setImageResource(R.drawable.repeat_24px)
            }
        }

        b.repeatIcon.imageTintList = ColorStateList.valueOf(tintColor)
    }

    override fun nextClicked() {
        Log.i(TAG, "nextClicked called from service")
        try {
            if (MusicPlayerManager.player == null) {
                Log.e(TAG, "Player is null in nextClicked")
                return
            }

            runOnUiThread {
                val b = binding ?: return@runOnUiThread
                pendingTrackId = null
                currentRequestedId = MusicPlayerManager.MUSIC_ID
                b.nextIcon.alpha = 0.5f
                b.nextIcon.animate().alpha(1.0f).setDuration(200).start()

                updateTrackInfo()
                updateSeekbar()

                if (MusicPlayerManager.player?.isPlaying == true) {
                    b.playPauseImage.setImageResource(R.drawable.baseline_pause_24)
                } else {
                    b.playPauseImage.setImageResource(R.drawable.play_arrow_24px)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error in nextClicked", e)
        }
    }

    override fun prevClicked() {
        Log.i(TAG, "prevClicked called from service")
        try {
            if (MusicPlayerManager.player == null) {
                Log.e(TAG, "Player is null in prevClicked")
                return
            }

            runOnUiThread {
                val b = binding ?: return@runOnUiThread
                pendingTrackId = null
                currentRequestedId = MusicPlayerManager.MUSIC_ID
                b.prevIcon.alpha = 0.5f
                b.prevIcon.animate().alpha(1.0f).setDuration(200).start()

                updateTrackInfo()
                updateSeekbar()

                if (MusicPlayerManager.player?.isPlaying == true) {
                    b.playPauseImage.setImageResource(R.drawable.baseline_pause_24)
                } else {
                    b.playPauseImage.setImageResource(R.drawable.play_arrow_24px)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error in prevClicked", e)
        }
    }

    override fun playClicked() {
//        Log.i(TAG, "playClicked called from service")
//        runOnUiThread {
//            // Retrieve application class to toggle playback
//            MusicPlayerManager.togglePlayPause()
//
//            if (MusicPlayerManager.player?.isPlaying == true) {
//                binding!!.playPauseImage.setImageResource(R.drawable.baseline_pause_24)
//            } else {
//                binding!!.playPauseImage.setImageResource(R.drawable.play_arrow_24px)
//            }
//        }
    }

    override fun onProgressChanged(progress: Int) {
    }

    fun showNotification(playPauseButton: Int) {
        MusicPlayerManager.showNotification()
    }

    private fun activeTrackId(): String? {
        return when {
            !pendingTrackId.isNullOrBlank() -> pendingTrackId
            !MusicPlayerManager.MUSIC_ID.isNullOrEmpty() -> MusicPlayerManager.MUSIC_ID
            else -> ID_FROM_EXTRA
        }
    }

    private fun updateFavoriteStatus() {
        val songId = activeTrackId()
        if (songId.isNullOrEmpty() || binding == null) return
        val prefs = SharedPreferenceManager.getInstance(this)
        val isFav = prefs.isFavorite(songId)
        if (isFav) {
            binding?.favoriteIcon?.setImageResource(R.drawable.favorite_24px)
            binding?.favoriteIcon?.imageTintList = ColorStateList.valueOf(resources.getColor(R.color.red, theme))
        } else {
            binding?.favoriteIcon?.setImageResource(R.drawable.favorite_outline_24px)
            binding?.favoriteIcon?.imageTintList = ColorStateList.valueOf(resources.getColor(R.color.text_light, theme))
        }
    }

    private fun showPlaybackOptionsBottomSheet() {
        val bottomSheetDialog = BottomSheetDialog(
            this@MusicOverviewActivity,
            R.style.MyBottomSheetDialogTheme
        )
        val dialogView = layoutInflater.inflate(R.layout.playback_options_bottom_sheet, null)

        val speedItem = dialogView.findViewById<dev.melodify.uranophilelab.utils.customview.BottomSheetItemView>(R.id.playback_speed_item)
        val sleepItem = dialogView.findViewById<dev.melodify.uranophilelab.utils.customview.BottomSheetItemView>(R.id.sleep_timer_item)
        val eqItem = dialogView.findViewById<dev.melodify.uranophilelab.utils.customview.BottomSheetItemView>(R.id.equalizer_item)

        fun updateItemLabels() {
            val currentSpeed = MusicPlayerManager.PLAYBACK_SPEED
            val speedText = if (currentSpeed == 1.0f) "1.0x (Normal)" else "${currentSpeed}x"
            speedItem?.titleTextView?.text = "Playback Speed ($speedText)"

            val remainingTime = SleepTimerManager.getFormattedRemainingTime()
            sleepItem?.titleTextView?.text = "Sleep Timer ($remainingTime)"

            val presetName = dev.melodify.uranophilelab.model.EqPresets.getPresetById(dev.melodify.uranophilelab.utils.EqualizerManager.currentPresetId)?.name ?: "Custom"
            val eqStatus = if (dev.melodify.uranophilelab.utils.EqualizerManager.isEnabled) "On • $presetName" else "Off"
            eqItem?.titleTextView?.text = "Equalizer ($eqStatus)"
        }

        updateItemLabels()

        eqItem?.setOnClickListener {
            bottomSheetDialog.dismiss()
            dev.melodify.uranophilelab.dialogs.EqualizerBottomSheetDialog(this@MusicOverviewActivity).show()
        }

        speedItem?.setOnClickListener {
            val speeds = arrayOf("0.5x", "0.75x", "1.0x (Normal)", "1.25x", "1.5x", "1.75x", "2.0x")
            val speedValues = floatArrayOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f)

            MaterialAlertDialogBuilder(this@MusicOverviewActivity)
                .setTitle("Playback Speed")
                .setItems(speeds) { speedDialog, which ->
                    val chosenSpeed = speedValues[which]
                    MusicPlayerManager.setPlaybackSpeed(chosenSpeed)
                    Toast.makeText(this@MusicOverviewActivity, "Playback speed set to ${speeds[which]}", Toast.LENGTH_SHORT).show()
                    updateItemLabels()
                    speedDialog.dismiss()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        sleepItem?.setOnClickListener {
            val options = arrayOf("15 Minutes", "30 Minutes", "45 Minutes", "60 Minutes", "End of Track", "Custom Time...", "Turn Off Timer")
            MaterialAlertDialogBuilder(this@MusicOverviewActivity)
                .setTitle("Sleep Timer")
                .setItems(options) { sleepDialog, which ->
                    when (which) {
                        0 -> SleepTimerManager.startTimer(this@MusicOverviewActivity, 15)
                        1 -> SleepTimerManager.startTimer(this@MusicOverviewActivity, 30)
                        2 -> SleepTimerManager.startTimer(this@MusicOverviewActivity, 45)
                        3 -> SleepTimerManager.startTimer(this@MusicOverviewActivity, 60)
                        4 -> SleepTimerManager.startEndOfTrackTimer(this@MusicOverviewActivity)
                        5 -> showCustomSleepTimerDialogForPlayer { updateItemLabels() }
                        6 -> {
                            SleepTimerManager.cancelTimer()
                            Toast.makeText(this@MusicOverviewActivity, "Sleep timer turned off", Toast.LENGTH_SHORT).show()
                        }
                    }
                    updateItemLabels()
                    sleepDialog.dismiss()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        bottomSheetDialog.setContentView(dialogView)
        bottomSheetDialog.show()
    }

    private fun showCustomSleepTimerDialogForPlayer(onSet: (() -> Unit)? = null) {
        val input = android.widget.EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            hint = "Minutes (e.g. 20)"
            setPadding(48, 24, 48, 24)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Custom Sleep Timer")
            .setMessage("Enter timer duration in minutes:")
            .setView(input)
            .setPositiveButton("Set") { dialog, _ ->
                val text = input.text.toString().trim()
                val mins = text.toIntOrNull()
                if (mins != null && mins > 0) {
                    SleepTimerManager.startTimer(this, mins)
                    onSet?.invoke()
                } else {
                    Toast.makeText(this, "Please enter a valid number of minutes", Toast.LENGTH_SHORT).show()
                }
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    companion object {
        fun convertPlayCount(playCount: Int): String {
            if (playCount < 1000) return playCount.toString() + ""
            if (playCount < 1000000) return (playCount / 1000).toString() + "K"
            return (playCount / 1000000).toString() + "M"
        }

        fun convertDuration(duration: Long): String {
            if (duration <= 0) return "00:00"
            var timeString = ""
            val hours = (duration / (1000 * 60 * 60)).toInt()
            val minutes = (duration % (1000 * 60 * 60)).toInt() / (1000 * 60)
            val seconds = ((duration % (1000 * 60 * 60)) % (1000 * 60) / 1000).toInt()
            if (hours > 0) {
                timeString = "$hours:"
            }
            val secondString = if (seconds < 10) "0$seconds" else "$seconds"
            timeString = "$timeString$minutes:$secondString"
            return timeString
        }
    }
}
