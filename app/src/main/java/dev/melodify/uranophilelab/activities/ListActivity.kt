package dev.melodify.uranophilelab.activities

import android.Manifest
import android.annotation.SuppressLint
import android.content.DialogInterface
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.content.res.ColorStateList
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.core.content.ContextCompat
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.net.toUri
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.gson.Gson
import dev.melodify.uranophilelab.R
import dev.melodify.uranophilelab.adapters.ActivityListSongsItemAdapter
import dev.melodify.uranophilelab.adapters.UserCreatedSongsListAdapter
import dev.melodify.uranophilelab.databinding.ActivityListBinding
import dev.melodify.uranophilelab.databinding.ActivityListMoreInfoBottomSheetBinding
import dev.melodify.uranophilelab.databinding.UserCreatedListActivityMoreBottomSheetBinding
import dev.melodify.uranophilelab.model.AlbumItem
import dev.melodify.uranophilelab.model.BasicDataRecord
import dev.melodify.uranophilelab.model.history.AlbumHistoryItem
import dev.melodify.uranophilelab.network.ApiManager
import dev.melodify.uranophilelab.network.utility.RequestNetwork
import dev.melodify.uranophilelab.records.AlbumSearch
import dev.melodify.uranophilelab.records.PlaylistSearch
import dev.melodify.uranophilelab.records.SongResponse
import dev.melodify.uranophilelab.records.SongResponse.Song
import dev.melodify.uranophilelab.records.sharedpref.SavedLibraries
import dev.melodify.uranophilelab.records.sharedpref.SavedLibraries.Library
import dev.melodify.uranophilelab.utils.MiniPlayerHelper
import dev.melodify.uranophilelab.utils.MusicPlayerManager
import dev.melodify.uranophilelab.utils.SharedPreferenceManager
import dev.melodify.uranophilelab.utils.attachSnapHelper
import dev.melodify.uranophilelab.utils.customview.BottomSheetItemView
import com.bumptech.glide.Glide
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.widget.Button
import android.widget.ImageView
import androidx.palette.graphics.Palette
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.transition.Transition
import dev.melodify.uranophilelab.utils.TrackDownloader
import dev.melodify.uranophilelab.utils.ShuffleUtil

class ListActivity : AppCompatActivity() {
    var binding: ActivityListBinding? = null

    private val trackQueue: MutableList<String?> = ArrayList()
    private val loadedArtistMap: HashMap<String, String> = HashMap()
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityListBinding.inflate(layoutInflater)
        setContentView(binding!!.getRoot())
        MiniPlayerHelper.initMiniPlayer(this)
        val listScroll = binding?.nestedScrollView
        val listContent = binding?.listContentContainer
        if (listScroll != null && listContent != null) {
            MiniPlayerHelper.attachBackdrop(this, listScroll, listContent)
            listContent.postDelayed({ MiniPlayerHelper.refreshBackdrop(this) }, 350L)
        }

        binding!!.recyclerView.setLayoutManager(LinearLayoutManager(this))
        binding!!.recyclerView.attachSnapHelper()
        binding?.addMoreSongs?.visibility = View.GONE

        Log.i("ListActivity", "onCreate: reached ListActivity")

        showShimmerData()

        val playAction = View.OnClickListener {
            val validQueue = trackQueue.filterNotNull().filter { it.isNotBlank() && it != "<shimmer>" }
            if (validQueue.isEmpty()) {
                Toast.makeText(this@ListActivity, "Loading songs...", Toast.LENGTH_SHORT).show()
                return@OnClickListener
            }

            val player = MusicPlayerManager.player
            val currentMusicId = MusicPlayerManager.MUSIC_ID
            val currentQueue = MusicPlayerManager.trackQueue.orEmpty().filterNotNull()
            val isAlbumPlaying = !currentMusicId.isNullOrBlank() &&
                validQueue.contains(currentMusicId) &&
                currentQueue.containsAll(validQueue)

            if (isAlbumPlaying && player != null) {
                MusicPlayerManager.togglePlayPause()
                updatePlayerControlsState()
            } else {
                MusicPlayerManager.trackQueue = ArrayList(validQueue)
                MusicPlayerManager.track_position = 0
                Log.i(TAG, "trackQueueSet: ${MusicPlayerManager.trackQueue}")
                startActivity(
                    Intent(this@ListActivity, MusicOverviewActivity::class.java).putExtra(
                        "id",
                        validQueue[0]
                    )
                )
            }
        }

        binding?.playAllBtn?.setOnClickListener(playAction)
        binding?.playAllCard?.setOnClickListener(playAction)

        val shuffleAction = View.OnClickListener {
            val validQueue = trackQueue.filterNotNull().filter { it.isNotBlank() && it != "<shimmer>" }
            if (validQueue.isEmpty()) {
                Toast.makeText(this@ListActivity, "Loading songs...", Toast.LENGTH_SHORT).show()
                return@OnClickListener
            }

            val shuffledQueue = ShuffleUtil.shuffleTrackIds(validQueue, loadedArtistMap)
            MusicPlayerManager.trackQueue = ArrayList(shuffledQueue)
            MusicPlayerManager.track_position = 0
            val player = MusicPlayerManager.player
            if (player != null) {
                player.shuffleModeEnabled = true
            }
            startActivity(
                Intent(this@ListActivity, MusicOverviewActivity::class.java).putExtra(
                    "id",
                    shuffledQueue[0]
                )
            )
        }
        binding?.shufflePillContainer?.setOnClickListener(shuffleAction)
        if (binding?.shufflePillContainer == null) {
            binding?.shuffleBtn?.setOnClickListener(shuffleAction)
        }

        val shareAction = View.OnClickListener {
            val title = binding?.albumTitle?.text?.toString() ?: ""
            val subTitle = binding?.albumSubTitle?.text?.toString() ?: ""
            val shareText = "Check out $title ($subTitle) on Melodify!"
            val sendIntent = Intent().apply {
                action = Intent.ACTION_SEND
                putExtra(Intent.EXTRA_TEXT, shareText)
                type = "text/plain"
            }
            startActivity(Intent.createChooser(sendIntent, "Share"))
        }
        binding?.shareBtn?.setOnClickListener(shareAction)
        binding?.shareIcon?.setOnClickListener(shareAction)

        binding?.downloadBtn?.setOnClickListener {
            runWithStoragePermission {
                val validQueue = trackQueue.filterNotNull().filter { it.isNotBlank() && it != "<shimmer>" }
                if (validQueue.isEmpty()) {
                    Toast.makeText(this@ListActivity, "Loading songs...", Toast.LENGTH_SHORT).show()
                    return@runWithStoragePermission
                }
                Toast.makeText(this@ListActivity, "Starting download for ${validQueue.size} tracks...", Toast.LENGTH_SHORT).show()
                val idsString = validQueue.joinToString(",")
                ApiManager(this@ListActivity).retrieveSongsByIds(idsString, object : RequestNetwork.RequestListener {
                    override fun onResponse(tag: String?, response: String?, responseHeaders: HashMap<String?, Any?>?) {
                        if (isFinishing || isDestroyed) return
                        try {
                            val songResponse = Gson().fromJson(response, SongResponse::class.java)
                            val songsToDownload = songResponse?.data?.filterNotNull().orEmpty()
                            if (songResponse?.success == true && songsToDownload.isNotEmpty()) {
                                val downloadedCount = java.util.concurrent.atomic.AtomicInteger(0)
                                val failedCount = java.util.concurrent.atomic.AtomicInteger(0)
                                val totalCount = songsToDownload.size
                                val settingsMgr = SettingsActivity.SettingsSharedPrefManager(this@ListActivity)
                                val downloadFormat = TrackDownloader.DownloadFormat.fromExtension(
                                    settingsMgr.downloadFormat
                                )
                                for (song in songsToDownload) {
                                    TrackDownloader.downloadAndEmbedMetadata(
                                        this@ListActivity, song, downloadFormat, object : TrackDownloader.TrackDownloadListener {
                                            override fun onStarted() {}
                                            override fun onFinished() {
                                                val done = downloadedCount.incrementAndGet()
                                                val failed = failedCount.get()
                                                if (done + failed == totalCount && !isFinishing && !isDestroyed) {
                                                    val msg = if (failed == 0) {
                                                        "Downloaded $done tracks!"
                                                    } else {
                                                        "Downloaded $done tracks ($failed failed)"
                                                    }
                                                    Toast.makeText(this@ListActivity, msg, Toast.LENGTH_SHORT).show()
                                                }
                                            }
                                            override fun onError(errorMessage: String?) {
                                                val failed = failedCount.incrementAndGet()
                                                val done = downloadedCount.get()
                                                if (done + failed == totalCount && !isFinishing && !isDestroyed) {
                                                    val msg = if (done > 0) {
                                                        "Downloaded $done tracks ($failed failed)"
                                                    } else {
                                                        errorMessage ?: "Download failed"
                                                    }
                                                    Toast.makeText(this@ListActivity, msg, Toast.LENGTH_SHORT).show()
                                                }
                                            }
                                        }
                                    )
                                }
                            } else {
                                Toast.makeText(this@ListActivity, "Failed to load tracks for download", Toast.LENGTH_SHORT).show()
                            }
                        } catch (e: Exception) {
                            Log.e(TAG, "Download error", e)
                            if (!isFinishing && !isDestroyed) {
                                Toast.makeText(this@ListActivity, "Failed to start download", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    override fun onErrorResponse(tag: String?, message: String?) {
                        if (!isFinishing && !isDestroyed) {
                            Toast.makeText(this@ListActivity, message ?: "Failed to fetch tracks for download", Toast.LENGTH_SHORT).show()
                        }
                    }
                })
            }
        }
        val sharedPreferenceManager: SharedPreferenceManager =
            SharedPreferenceManager.getInstance(this@ListActivity)

        binding!!.addToLibrary.setOnClickListener(View.OnClickListener {
            val currentAlbum = albumItem ?: return@OnClickListener
            if (isAlbumInLibrary(currentAlbum, sharedPreferenceManager.savedLibrariesData)) {
                MaterialAlertDialogBuilder(this@ListActivity)
                    .setTitle("Are you sure?")
                    .setMessage("Do you want to remove this album from your library?")
                    .setPositiveButton(
                        "Yes",
                        DialogInterface.OnClickListener { _: DialogInterface?, _: Int ->
                            val index = getAlbumIndexInLibrary(
                                currentAlbum,
                                sharedPreferenceManager.savedLibrariesData
                            )
                            if (index == -1) return@OnClickListener
                            sharedPreferenceManager.removeLibraryFromSavedLibraries(index)
                            Snackbar.make(
                                binding!!.getRoot(),
                                "Removed from Library",
                                Snackbar.LENGTH_SHORT
                            ).show()
                            updateAlbumInLibraryStatus()
                            finish()
                        })
                    .setNegativeButton(
                        "No"
                    ) { _: DialogInterface?, _: Int -> }
                    .show()
            } else {
                val library = Library(
                    currentAlbum.id,
                    false,
                    isAlbum,
                    binding!!.albumTitle.text.toString(),
                    currentAlbum.albumCover,
                    binding!!.albumSubTitle.text.toString(),
                    ArrayList()
                )
                sharedPreferenceManager.addLibraryToSavedLibraries(library)
                Snackbar.make(binding!!.getRoot(), "Added to Library", Snackbar.LENGTH_SHORT).show()
            }
            updateAlbumInLibraryStatus()
        })

        binding?.addMoreSongs?.setOnClickListener {
            startActivity(Intent(this@ListActivity, SearchActivity::class.java))
        }

        binding!!.moreIcon.setOnClickListener { onMoreIconClicked() }

        showData()
    }

    fun updatePlayerControlsState() {
        val b = binding ?: return
        val player = MusicPlayerManager.player
        val isPlaying = player != null && player.isPlaying
        val currentMusicId = MusicPlayerManager.MUSIC_ID
        val validQueue = trackQueue.filterNotNull().filter { it.isNotBlank() && it != "<shimmer>" }
        val currentQueue = MusicPlayerManager.trackQueue.orEmpty().filterNotNull()
        val isAlbumPlaying = !currentMusicId.isNullOrBlank() &&
            validQueue.contains(currentMusicId) &&
            currentQueue.containsAll(validQueue)

        val btn = b.playAllBtn
        val isActivePlaying = isAlbumPlaying && isPlaying
        if (btn is ImageView) {
            btn.setImageResource(if (isActivePlaying) R.drawable.baseline_pause_24 else R.drawable.play_arrow_24px)
            btn.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.apple_red))
        } else if (btn is Button) {
            btn.text = if (isActivePlaying) "Pause" else "Play"
            btn.setCompoundDrawablesRelativeWithIntrinsicBounds(
                if (isActivePlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                0, 0, 0
            )
        }
        b.playAllLabel?.text = if (isActivePlaying) "Pause" else "Play"

        val isShuffle = player?.shuffleModeEnabled ?: false
        val redColor = ContextCompat.getColor(this, R.color.apple_red)
        b.shuffleBtn?.imageTintList = ColorStateList.valueOf(redColor)
        b.shufflePillContainer?.setCardBackgroundColor(
            if (isShuffle) 0x33FA2D48 else ContextCompat.getColor(this, R.color.apple_surface_pill)
        )
    }

    override fun onResume() {
        super.onResume()
        if (intent.getBooleanExtra("createdByUser", false)) {
            onUserCreatedFetch()
        }
        updatePlayerControlsState()
        binding?.recyclerView?.adapter?.notifyDataSetChanged()
        MiniPlayerHelper.onActivityResume(this)
        MiniPlayerHelper.refreshBackdrop(this)
    }

    override fun onPause() {
        super.onPause()
        MiniPlayerHelper.onActivityPause(this)
    }

    private fun onMoreIconClicked() {
        if (albumItem == null) return

        if (isUserCreated) {
            onMoreIconClickedUserCreated()
            return
        }

        val bottomSheetDialog =
            BottomSheetDialog(this@ListActivity, R.style.MyBottomSheetDialogTheme)
        val _binding = ActivityListMoreInfoBottomSheetBinding.inflate(layoutInflater)

        _binding.albumTitle.text = binding!!.albumTitle.text.toString()
        _binding.albumSubTitle.text = binding!!.albumSubTitle.text.toString()
        val coverUrl = albumItem?.albumCover
        if (!coverUrl.isNullOrBlank() && coverUrl != "<shimmer>") {
            Glide.with(_binding.coverImage.context).load(coverUrl.toUri()).into(_binding.coverImage)
        }

        val sharedPreferenceManager: SharedPreferenceManager =
            SharedPreferenceManager.getInstance(this@ListActivity)
        val savedLibraries: SavedLibraries? = sharedPreferenceManager.savedLibrariesData
        val currentItem = albumItem
        if (savedLibraries == null || savedLibraries.lists == null || currentItem == null) {
            _binding.addToLibrary.titleTextView?.text = "Add to library"
            _binding.addToLibrary.iconImageView?.setImageResource(R.drawable.round_add_24)
        } else {
            if (isAlbumInLibrary(currentItem, savedLibraries)) {
                _binding.addToLibrary.titleTextView?.text = "Remove from library"
                _binding.addToLibrary.iconImageView?.setImageResource(R.drawable.round_close_24)
            } else {
                _binding.addToLibrary.titleTextView?.text = "Add to library"
                _binding.addToLibrary.iconImageView?.setImageResource(R.drawable.round_add_24)
            }
        }
        _binding.addToLibrary.setOnClickListener {
            bottomSheetDialog.dismiss()
            binding!!.addToLibrary.performClick()
        }

        for (artist in artistData) {
            try {
                val imgUrl = artist.image ?: ""
                val bottomSheetItemView =
                    BottomSheetItemView(this@ListActivity, artist.name, imgUrl, artist.id)
                bottomSheetItemView.setFocusable(true)
                bottomSheetItemView.isClickable = true
                bottomSheetItemView.setOnClickListener {
                    Log.i("ListActivity", "BottomSheetItemView: onCLicked!")
                    startActivity(
                        Intent(this@ListActivity, ArtistProfileActivity::class.java)
                            .putExtra(
                                "data", Gson().toJson(
                                    BasicDataRecord(artist.id, artist.name, "", imgUrl)
                                )
                            )
                    )
                }
                _binding.main.addView(bottomSheetItemView)
            } catch (e: Exception) {
                Log.e("ListActivity", "BottomSheetDialog: ", e)
            }
        }

        bottomSheetDialog.setContentView(_binding.getRoot())
        bottomSheetDialog.create()
        bottomSheetDialog.show()
    }

    private fun onMoreIconClickedUserCreated() {
        val bottomSheetDialog =
            BottomSheetDialog(this@ListActivity, R.style.MyBottomSheetDialogTheme)
        val _binding = UserCreatedListActivityMoreBottomSheetBinding.inflate(layoutInflater)

        _binding.albumTitle.text = binding!!.albumTitle.text.toString()
        _binding.albumSubTitle.text = binding!!.albumSubTitle.text.toString()
        val userCoverUrl = albumItem?.albumCover
        if (!userCoverUrl.isNullOrBlank() && userCoverUrl != "<shimmer>") {
            Glide.with(_binding.coverImage.context).load(userCoverUrl.toUri()).into(_binding.coverImage)
        }

        _binding.removeLibrary.setOnClickListener {
            bottomSheetDialog.dismiss()
            binding!!.addToLibrary.performClick()
        }

        bottomSheetDialog.setContentView(_binding.getRoot())
        bottomSheetDialog.create()
        bottomSheetDialog.show()
    }

    private fun updateAlbumInLibraryStatus() {
        val sharedPreferenceManager: SharedPreferenceManager =
            SharedPreferenceManager.getInstance(this@ListActivity)
        val item = albumItem
        val savedLibraries = sharedPreferenceManager.savedLibrariesData
        if (item == null || savedLibraries == null || savedLibraries.lists == null) {
            binding?.addToLibrary?.setImageResource(R.drawable.round_add_24)
        } else {
            binding?.addToLibrary?.setImageResource(
                if (isAlbumInLibrary(item, savedLibraries)) R.drawable.round_done_24 else R.drawable.round_add_24
            )
        }
    }

    @SuppressLint("NewApi")
    private fun isAlbumInLibrary(albumItem: AlbumItem?, savedLibraries: SavedLibraries?): Boolean {
        if (albumItem == null || savedLibraries == null || savedLibraries.lists.isNullOrEmpty()) {
            return false
        }
        val lists = savedLibraries.lists ?: return false
        return lists.any { library: Library? -> library?.id == albumItem.id }
    }

    @SuppressLint("NewApi")
    private fun getAlbumIndexInLibrary(albumItem: AlbumItem?, savedLibraries: SavedLibraries?): Int {
        if (albumItem == null || savedLibraries == null || savedLibraries.lists.isNullOrEmpty()) {
            return -1
        }
        val lists = savedLibraries.lists ?: return -1
        return lists.indexOfFirst { library -> library?.id == albumItem.id }
    }

    private fun showShimmerData() {
        val data: MutableList<Song?> = ArrayList()
        for (i in 0..10) {
            data.add(
                Song(
                    "<shimmer>",
                    "",
                    "",
                    "",
                    "",
                    0.0,
                    "",
                    false,
                    0,
                    "",
                    false,
                    "",
                    null,
                    "",
                    "",
                    null,
                    null, null, null
                )
            )
        }
        binding!!.recyclerView.setAdapter(
            ActivityListSongsItemAdapter(
                data.filterNotNull().toMutableList()
            )
        )
    }

    private var albumItem: AlbumItem? = null
    private var isAlbum = false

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
                    b.albumCover.setImageBitmap(resource)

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
                            val topColor = adjustColorDarkness(primaryColor, 0.65f)
                            val centerColor = adjustColorDarkness(primaryColor, 0.20f)
                            val bottomColor = Color.BLACK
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
                        MiniPlayerHelper.refreshBackdrop(this@ListActivity)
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

    private fun showData() {
        if (intent.extras == null) return
        val dataExtra = intent.extras?.getString("data")
        if (!dataExtra.isNullOrEmpty()) {
            try {
                albumItem = Gson().fromJson(dataExtra, AlbumItem::class.java)
            } catch (e: Exception) {
                Log.e(TAG, "Error parsing albumItem data", e)
            }
        }
        updateAlbumInLibraryStatus()
        if (albumItem != null) {
            binding!!.albumTitle.text = albumItem!!.albumTitle()
            binding!!.albumSubTitle.text = albumItem!!.albumSubTitle()
            if (albumItem!!.albumCover?.isNotBlank() == true) loadArtworkAndApplyDynamicTheme(albumItem!!.albumCover)
        }

        val apiManager = ApiManager(this)
        val sharedPreferenceManager: SharedPreferenceManager =
            SharedPreferenceManager.getInstance(this)
        val intentId = intent.extras?.getString("id", "") ?: ""
        val targetId = albumItem?.id?.takeIf { it.isNotBlank() } ?: intentId

        if (intent.extras?.getBoolean("createdByUser", false) == true) {
            onUserCreatedFetch()
            return
        }

        val checkIfUrlData =
            (targetId.startsWith("http") || targetId.startsWith("www")) && targetId.contains("jiosaavn.com")
        if (intent.extras?.getString("type", "") == "album") {
            isAlbum = true
            if (albumItem != null && !albumItem!!.id.isNullOrBlank()) {
                val cached = sharedPreferenceManager.getAlbumResponseById(albumItem!!.id)
                if (cached != null) {
                    onAlbumFetched(cached)
                    return
                }
            }
            val requestListener: RequestNetwork.RequestListener =
                object : RequestNetwork.RequestListener {
                    override fun onResponse(
                        tag: String?,
                        response: String?,
                        responseHeaders: HashMap<String?, Any?>?
                    ) {
                        if (isFinishing || isDestroyed || binding == null) return
                        try {
                            val albumSearch =
                                Gson().fromJson(response, AlbumSearch::class.java)
                            Log.i("ListActivity", "onResponse: $albumSearch")
                            if (albumSearch?.success == true) {
                                val data = albumSearch.data ?: return
                                sharedPreferenceManager.setAlbumResponseById(
                                    data.id ?: "",
                                    albumSearch
                                )
                                onAlbumFetched(albumSearch)
                            }
                        } catch (e: Exception) {
                            Log.e(TAG, "onResponse album parse error", e)
                        }
                    }

                    override fun onErrorResponse(tag: String?, message: String?) {
                        if (isFinishing || isDestroyed || binding == null) return
                        Log.e("ListActivity", "onErrorResponse: $message")
                        Toast.makeText(
                            this@ListActivity,
                            "Failed to fetch Album",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }

            if (checkIfUrlData) {
                apiManager.retrieveAlbumByLink(targetId, requestListener)
            } else {
                apiManager.retrieveAlbumById(targetId, requestListener)
            }
            return
        }

        val responseListener: RequestNetwork.RequestListener =
            object : RequestNetwork.RequestListener {
                override fun onResponse(
                    tag: String?,
                    response: String?,
                    responseHeaders: HashMap<String?, Any?>?
                ) {
                    if (isFinishing || isDestroyed || binding == null) return
                    Log.i("API_RESPONSE", "onResponse: $response")
                    try {
                        val playlistSearch =
                            Gson().fromJson(response, PlaylistSearch::class.java)
                        if (playlistSearch?.success == true) {
                            val data = playlistSearch.data ?: return
                            sharedPreferenceManager.setPlaylistResponseById(
                                data.id ?: "",
                                playlistSearch
                            )
                            onPlaylistFetched(playlistSearch)
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "onResponse playlist parse error", e)
                    }
                }

                override fun onErrorResponse(tag: String?, message: String?) {
                    if (isFinishing || isDestroyed || binding == null) return
                    Toast.makeText(this@ListActivity, message ?: "Failed to fetch Playlist", Toast.LENGTH_SHORT).show()
                }
            }
        if (checkIfUrlData) {
            apiManager.retrievePlaylistByLink(targetId, null, null, responseListener)
        } else {
            val cached = sharedPreferenceManager.getPlaylistResponseById(targetId)
            if (cached != null && !cached.data?.songs.isNullOrEmpty()) {
                onPlaylistFetched(cached)
            }
            apiManager.retrievePlaylistById(targetId, null, null, responseListener)
        }
    }

    private var isUserCreated = false

    private fun onUserCreatedFetch() {
        isUserCreated = true

        binding!!.shareIcon.visibility = View.GONE
        // binding.moreIcon.setVisibility(View.INVISIBLE);
        binding!!.addToLibrary.visibility = View.GONE
        findViewById<View>(R.id.add_to_library_card)?.visibility = View.GONE
        if (albumItem?.id == "liked_songs") {
            binding?.addMoreSongs?.visibility = View.GONE
        } else {
            binding?.addMoreSongs?.visibility = View.VISIBLE
        }

        val sharedPreferenceManager: SharedPreferenceManager =
            SharedPreferenceManager.getInstance(this)
        val savedLibraries = sharedPreferenceManager.savedLibrariesData
        if (savedLibraries == null || savedLibraries.lists.isNullOrEmpty()) {
            finish()
            return
        }
        var library: Library? = null
        val targetId = albumItem?.id ?: intent.getStringExtra("id") ?: ""
        for (l in savedLibraries.lists ?: emptyList()) {
            if (l?.id == targetId) {
                library = l
                break
            }
        }
        if (library == null) {
            finish()
            return
        }
        binding?.albumTitle?.text = library.name
        binding?.albumSubTitle?.text = library.description
        val playlistCover = library.songs?.firstOrNull { !it?.image.isNullOrBlank() && it?.image != "<shimmer>" }?.image
            ?: library.image?.takeIf { it.isNotBlank() && it != "<shimmer>" }
        if (!playlistCover.isNullOrBlank()) {
            binding?.albumCover?.clearColorFilter()
            loadArtworkAndApplyDynamicTheme(playlistCover)
        } else if (library.id == "liked_songs") {
            binding?.albumCover?.setImageResource(R.drawable.favorite_24px)
            binding?.albumCover?.setColorFilter(resources.getColor(R.color.spotify_green, theme))
        } else {
            binding?.albumCover?.setImageResource(R.drawable.baseline_album_24)
            binding?.albumCover?.clearColorFilter()
        }

        if (!library.name.isNullOrBlank()) {
            SharedPreferenceManager.getInstance(this).addPlaylistToHistory(
                AlbumHistoryItem(
                    id = library.id,
                    title = library.name,
                    subtitle = library.description ?: "Playlist",
                    imageUrl = library.image
                )
            )
        }

        val songs = library.songs ?: mutableListOf()
        binding?.recyclerView?.setAdapter(
            UserCreatedSongsListAdapter(
                songs.filterNotNull().toMutableList()
            )
        )
        trackQueue.clear()
        for (song in songs) {
            if (song != null && !song.id.isNullOrBlank()) {
                trackQueue.add(song.id)
                val artist = song.description?.split("|")?.firstOrNull()?.trim() ?: ""
                loadedArtistMap[song.id] = artist
            }
        }
    }

    private fun onAlbumFetched(albumSearch: AlbumSearch) {
        if (isFinishing || isDestroyed || binding == null) return
        val data = albumSearch.data ?: return
        artistData.clear()

        val title = if (data.name().isNotBlank()) data.name() else albumItem?.albumTitle() ?: ""
        val subtitle = if (data.description().isNotBlank() && !data.description().startsWith("0 ·")) data.description() else albumItem?.albumSubTitle() ?: ""

        binding!!.albumTitle.text = title
        binding!!.albumSubTitle.text = subtitle
        val imageList = data.image
        val coverUrl = if (!imageList.isNullOrEmpty()) imageList[imageList.size - 1]?.url ?: "" else albumItem?.albumCover ?: ""
        if (coverUrl.isNotEmpty() && coverUrl != "<shimmer>") {
            loadArtworkAndApplyDynamicTheme(coverUrl)
        }
        if (albumItem == null) {
            val resolvedId = if (!data.id.isNullOrBlank()) data.id else intent.getStringExtra("id") ?: ""
            albumItem = AlbumItem(
                title,
                subtitle,
                coverUrl,
                resolvedId
            )
            updateAlbumInLibraryStatus()
        }
        if (title.isNotBlank()) {
            val isPlaylist = intent.getStringExtra("type") == "playlist" ||
                    albumItem?.type == "playlist" ||
                    intent.getBooleanExtra("createdByUser", false)
            val historyItem = AlbumHistoryItem(
                id = if (!data.id.isNullOrBlank()) data.id else albumItem?.id,
                title = title,
                subtitle = subtitle,
                imageUrl = coverUrl
            )
            if (isPlaylist) {
                SharedPreferenceManager.getInstance(this).addPlaylistToHistory(historyItem)
            } else {
                SharedPreferenceManager.getInstance(this).addAlbumToHistory(historyItem)
            }
        }
        val rawSongs = data.songs ?: mutableListOf()
        val songs = rawSongs.filterNotNull().filter { it.id != "dsf7m88e" && it.name != "This is a sample trailer - testing" }.toMutableList()
        SharedPreferenceManager.getInstance(this).cacheSongsIfAbsent(songs)
        binding!!.recyclerView.setAdapter(
            ActivityListSongsItemAdapter(songs)
        )
        trackQueue.clear()
        for (song in songs) {
            if (!song.id.isNullOrBlank()) {
                trackQueue.add(song.id)
                val primaryArtist = song.artists?.primary?.firstOrNull()
                val artist = primaryArtist?.id ?: primaryArtist?.name() ?: ""
                loadedArtistMap[song.id] = artist
            }
        }

        binding!!.shareIcon.setOnClickListener(View.OnClickListener {
            if (data.url.isNullOrBlank()) return@OnClickListener
            val sendIntent = Intent()
            sendIntent.action = Intent.ACTION_SEND
            sendIntent.putExtra(Intent.EXTRA_TEXT, data.url)
            sendIntent.type = "text/plain"
            startActivity(sendIntent)
        })

        for (artist in data.artist?.all ?: emptyList()) {
            if (artist == null) continue
            val aImgList = artist.image
            artistData.add(
                ArtistData(
                    artist.name(), artist.id,
                    if (!aImgList.isNullOrEmpty())
                        aImgList[aImgList.size - 1]?.url ?: ""
                    else
                        ""
                )
            )
        }
    }

    private fun onPlaylistFetched(playlistSearch: PlaylistSearch) {
        if (isFinishing || isDestroyed || binding == null) return
        val data = playlistSearch.data ?: return
        artistData.clear()

        val title = if (data.name().isNotBlank()) data.name() else albumItem?.albumTitle() ?: ""
        val subtitle = if (data.description().isNotBlank()) data.description() else albumItem?.albumSubTitle() ?: ""

        binding!!.albumTitle.text = title
        binding!!.albumSubTitle.text = subtitle
        val imageList = data.image
        val coverUrl = if (!imageList.isNullOrEmpty()) imageList[imageList.size - 1]?.url ?: "" else albumItem?.albumCover ?: ""
        if (coverUrl.isNotEmpty() && coverUrl != "<shimmer>") {
            loadArtworkAndApplyDynamicTheme(coverUrl)
        }
        if (albumItem == null) {
            val resolvedId = if (!data.id.isNullOrBlank()) data.id else intent.getStringExtra("id") ?: ""
            albumItem = AlbumItem(
                title,
                subtitle,
                coverUrl,
                resolvedId
            )
            updateAlbumInLibraryStatus()
        }
        if (title.isNotBlank()) {
            SharedPreferenceManager.getInstance(this).addPlaylistToHistory(
                AlbumHistoryItem(
                    id = if (!data.id.isNullOrBlank()) data.id else albumItem?.id,
                    title = title,
                    subtitle = subtitle,
                    imageUrl = coverUrl
                )
            )
        }
        val rawSongs = data.songs ?: mutableListOf()
        val songs = rawSongs.filterNotNull().filter { it.id != "dsf7m88e" && it.name != "This is a sample trailer - testing" }.toMutableList()
        SharedPreferenceManager.getInstance(this).cacheSongsIfAbsent(songs)
        binding!!.recyclerView.setAdapter(
            ActivityListSongsItemAdapter(songs)
        )
        trackQueue.clear()
        for (song in songs) {
            if (!song.id.isNullOrBlank()) {
                trackQueue.add(song.id)
                val primaryArtist = song.artists?.primary?.firstOrNull()
                val artist = primaryArtist?.id ?: primaryArtist?.name() ?: ""
                loadedArtistMap[song.id] = artist
            }
        }

        binding!!.shareIcon.setOnClickListener(View.OnClickListener {
            if (data.url.isNullOrBlank()) return@OnClickListener
            val sendIntent = Intent()
            sendIntent.action = Intent.ACTION_SEND
            sendIntent.putExtra(Intent.EXTRA_TEXT, data.url)
            sendIntent.type = "text/plain"
            startActivity(sendIntent)
        })

        for (artist in data.artists ?: emptyList()) {
            if (artist == null) continue
            val aImgList = artist.image
            artistData.add(
                ArtistData(
                    artist.name(), artist.id,
                    if (!aImgList.isNullOrEmpty())
                        aImgList[aImgList.size - 1]?.url ?: ""
                    else
                        ""
                )
            )
        }
    }

    private val artistData: MutableList<ArtistData> = ArrayList<ArtistData>()

    fun backPress(view: View?) {
        finish()
    }

    override fun onDestroy() {
        super.onDestroy()
        binding = null
    }


    internal data class ArtistData(
        val name: String?,
        val id: String?,
        val image: String?
    )

    companion object {
        private const val TAG = "ListActivity"
    }
}
