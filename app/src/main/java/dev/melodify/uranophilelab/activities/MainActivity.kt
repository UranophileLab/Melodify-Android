package dev.melodify.uranophilelab.activities

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.snackbar.Snackbar
import com.google.gson.Gson
import dev.melodify.uranophilelab.BaseApplicationClass
import dev.melodify.uranophilelab.R
import dev.melodify.uranophilelab.adapters.ActivityListSongsItemAdapter
import dev.melodify.uranophilelab.adapters.ActivityMainAlbumItemAdapter
import dev.melodify.uranophilelab.adapters.ActivityMainArtistsItemAdapter
import dev.melodify.uranophilelab.adapters.ActivityMainHeroAdapter
import dev.melodify.uranophilelab.adapters.ActivityMainPlaylistAdapter
import dev.melodify.uranophilelab.adapters.ActivityMainPopularSongs
import dev.melodify.uranophilelab.adapters.ActivityMainTrendingAdapter
import dev.melodify.uranophilelab.adapters.SavedLibrariesAdapter
import dev.melodify.uranophilelab.databinding.ActivityMainBinding
import dev.melodify.uranophilelab.databinding.RecommendationsBottomSheetBinding
import dev.melodify.uranophilelab.model.AlbumItem
import dev.melodify.uranophilelab.utils.HapticUtil
import dev.melodify.uranophilelab.network.ApiManager
import dev.melodify.uranophilelab.network.NetworkChangeReceiver
import dev.melodify.uranophilelab.network.NetworkChangeReceiver.NetworkStatusListener
import dev.melodify.uranophilelab.network.utility.RequestNetwork
import dev.melodify.uranophilelab.records.AlbumsSearch
import dev.melodify.uranophilelab.records.ArtistsSearch
import dev.melodify.uranophilelab.records.PlaylistsSearch
import dev.melodify.uranophilelab.records.SongResponse
import dev.melodify.uranophilelab.records.SongSearch
import dev.melodify.uranophilelab.utils.AnimatedMenuHelper
import dev.melodify.uranophilelab.utils.MiniPlayerHelper
import dev.melodify.uranophilelab.utils.MusicCategories
import dev.melodify.uranophilelab.utils.MusicCategory
import dev.melodify.uranophilelab.utils.MusicPlayerManager
import dev.melodify.uranophilelab.utils.RecommendationManager
import dev.melodify.uranophilelab.utils.TasteProfileEngine
import dev.melodify.uranophilelab.utils.SharedPreferenceManager
import dev.melodify.uranophilelab.utils.SongTextUtils
import dev.melodify.uranophilelab.utils.attachSafeHorizontalOverScroll
import dev.melodify.uranophilelab.utils.attachSnapHelper
import org.json.JSONException
import org.json.JSONObject
import java.util.Calendar
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

class MainActivity : AppCompatActivity() {
    private val TAG = "MainActivity"
    private var binding: ActivityMainBinding? = null
    private var baseApplicationClass: BaseApplicationClass? = null
    val songs: MutableList<AlbumItem?> = ArrayList<AlbumItem?>()
    val newReleaseSongs: MutableList<AlbumItem?> = ArrayList<AlbumItem?>()
    val localNewReleases: MutableList<AlbumItem> = ArrayList()
    val countryNewReleases: MutableList<AlbumItem> = ArrayList()
    val globalNewReleases: MutableList<AlbumItem> = ArrayList()
    val allNewReleases: MutableList<AlbumItem> = ArrayList()
    val artists: MutableList<ArtistsSearch.Data.Results?> = ArrayList<ArtistsSearch.Data.Results?>()
    val albums: MutableList<AlbumItem?> = ArrayList<AlbumItem?>()
    val playlists: MutableList<AlbumItem?> = ArrayList<AlbumItem?>()
    val recommendedSongs: MutableList<AlbumItem?> = ArrayList<AlbumItem?>()
    private var recommendationTitle: String = "Recommended For You"
    private var recommendationSubtitle: String = "Tailored track recommendations"
    private val homeCategories = MusicCategories.homeFeatured
    private val categorySongCache: MutableMap<String, List<AlbumItem>> = HashMap()
    private var activeCategoryId: String = homeCategories.first().id
    private var pendingHomeRequests: Int = 0
    private var isFetchingHomeData: Boolean = false
    private val backgroundExecutor = Executors.newSingleThreadExecutor()
    private val gson = Gson()
    private var lastSavedLibrariesRef: Any? = null

    private val backdropRefreshRunnable = Runnable {
        val currentBinding = binding
        if (!isFinishing && !isDestroyed && currentBinding != null) {
            currentBinding.bottomNavBar.refreshBackdrop()
            MiniPlayerHelper.refreshBackdrop(this)
        }
    }

    private fun runInBackground(block: () -> Unit) {
        if (isFinishing || isDestroyed || backgroundExecutor.isShutdown) return
        try {
            backgroundExecutor.execute(block)
        } catch (_: RejectedExecutionException) {
        }
    }

    private fun onHomeRequestFinished() {
        if (pendingHomeRequests > 0) {
            pendingHomeRequests--
        }
        if (pendingHomeRequests <= 0) {
            isFetchingHomeData = false
            binding?.refreshLayout?.isRefreshing = false
            binding?.bottomNavBar?.removeCallbacks(backdropRefreshRunnable)
            binding?.bottomNavBar?.postDelayed(backdropRefreshRunnable, 350L)
        }
    }

    var networkChangeReceiver: NetworkChangeReceiver =
        NetworkChangeReceiver(object : NetworkStatusListener {
            override fun onNetworkConnected() {
                if (!isFetchingHomeData && (songs.isEmpty() || newReleaseSongs.isEmpty() || artists.isEmpty() || albums.isEmpty() || playlists.isEmpty())) {
                    showData()
                }
            }

            override fun onNetworkDisconnected() {
                if (songs.isEmpty() || newReleaseSongs.isEmpty() || artists.isEmpty() || albums.isEmpty() || playlists.isEmpty()) showOfflineData()
                val currentBinding = binding ?: return
                Snackbar.make(currentBinding.getRoot(), "No Internet Connection", Snackbar.LENGTH_LONG)
                    .show()
            }
        })

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val inflatedBinding = ActivityMainBinding.inflate(layoutInflater)
        binding = inflatedBinding
        setContentView(inflatedBinding.getRoot())

        baseApplicationClass = applicationContext as? BaseApplicationClass
        BaseApplicationClass.updateTheme(this)

        val initialToolbarPaddingTop = inflatedBinding.toolbar.paddingTop
        val initialContentPaddingBottom = inflatedBinding.homeContentContainer.paddingBottom
        val initialBottomNavBarMarginBottom = (inflatedBinding.bottomNavBar?.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin ?: 0
        val topBlurExtraHeightPx = (40f * resources.displayMetrics.density).toInt()

        ViewCompat.setOnApplyWindowInsetsListener(inflatedBinding.main) { _, insets ->
            val statusBarInset = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
            val navBarInset = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom

            inflatedBinding.toolbar.setPadding(
                inflatedBinding.toolbar.paddingLeft,
                initialToolbarPaddingTop + statusBarInset,
                inflatedBinding.toolbar.paddingRight,
                inflatedBinding.toolbar.paddingBottom
            )

            inflatedBinding.topBlurOverlay.layoutParams = inflatedBinding.topBlurOverlay.layoutParams.apply {
                height = statusBarInset + topBlurExtraHeightPx
            }

            inflatedBinding.homeContentContainer.let { container ->
                container.setPadding(
                    container.paddingLeft,
                    container.paddingTop,
                    container.paddingRight,
                    initialContentPaddingBottom + navBarInset
                )
            }

            inflatedBinding.bottomNavBar?.let { bar ->
                val lp = bar.layoutParams as? ViewGroup.MarginLayoutParams
                if (lp != null) {
                    lp.bottomMargin = initialBottomNavBarMarginBottom + navBarInset
                    bar.layoutParams = lp
                }
            }

            insets
        }

        inflatedBinding.topBlurOverlay.attachToScrollView(
            inflatedBinding.nestedScrollView,
            inflatedBinding.homeContentContainer
        )
        inflatedBinding.bottomNavBar.attachBackdrop(
            inflatedBinding.nestedScrollView,
            inflatedBinding.homeContentContainer
        )
        MiniPlayerHelper.attachBackdrop(
            this,
            inflatedBinding.nestedScrollView,
            inflatedBinding.homeContentContainer
        )
        inflatedBinding.bottomNavBar.removeCallbacks(backdropRefreshRunnable)
        inflatedBinding.bottomNavBar.postDelayed(backdropRefreshRunnable, 400L)

        setupGreeting()
        setupBottomNavigation()

        inflatedBinding.historyButton?.setOnClickListener {
            startActivity(Intent(this, HistoryActivity::class.java))
        }

        inflatedBinding.settingsButton?.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        inflatedBinding.profileButton?.setOnClickListener {
            AnimatedMenuHelper.showAnimatedHomeMenu(this)
        }

        val openRecommendationsSheet = { showRecommendationsBottomSheet() }
        inflatedBinding.recommendationsSeeAll?.setOnClickListener { openRecommendationsSheet() }
        inflatedBinding.recommendationsTitle?.setOnClickListener { openRecommendationsSheet() }

        val openAllCategories = { startActivity(Intent(this, SearchActivity::class.java)) }
        inflatedBinding.categoriesSeeAll?.setOnClickListener { openAllCategories() }
        inflatedBinding.categoriesTitle?.setOnClickListener { openAllCategories() }

        inflatedBinding.popularSongsHeader.setOnClickListener {
            showSongsBottomSheet("Popular Songs", "Top ranked hits & chart picks", songs)
        }

        val span: Int = calculateNoOfColumns(this, 200f)
        inflatedBinding.playlistRecyclerView.layoutManager = GridLayoutManager(this, span)
        inflatedBinding.trendingRecyclerView?.layoutManager = GridLayoutManager(this, 2)

        inflatedBinding.recommendationsRecyclerView?.layoutManager =
            LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        inflatedBinding.categoriesRecyclerView?.layoutManager =
            LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        setupCategoryChips(inflatedBinding)
        inflatedBinding.newReleasesRecyclerView?.layoutManager =
            LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        inflatedBinding.popularSongsRecyclerView.layoutManager =
            LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        inflatedBinding.popularAlbumsRecyclerView.layoutManager =
            LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        inflatedBinding.savedRecyclerView.layoutManager =
            LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)

        inflatedBinding.newReleasesChipGroup?.setOnCheckedStateChangeListener { _, _ ->
            val checkedId = inflatedBinding.newReleasesChipGroup?.checkedChipId ?: R.id.new_releases_chip_all
            updateNewReleasesDisplay(checkedId)
        }

        // Snap helpers — smooth magnetic scroll on all horizontal lists
        inflatedBinding.recommendationsRecyclerView?.attachSnapHelper()
        inflatedBinding.categoriesRecyclerView?.attachSnapHelper()
        inflatedBinding.newReleasesRecyclerView?.attachSnapHelper()
        inflatedBinding.popularSongsRecyclerView.attachSnapHelper()
        inflatedBinding.popularAlbumsRecyclerView.attachSnapHelper()
        inflatedBinding.savedRecyclerView.attachSnapHelper()

        inflatedBinding.recommendationsRecyclerView?.attachSafeHorizontalOverScroll()
        inflatedBinding.categoriesRecyclerView?.attachSafeHorizontalOverScroll()
        inflatedBinding.newReleasesRecyclerView?.attachSafeHorizontalOverScroll()
        inflatedBinding.popularSongsRecyclerView.attachSafeHorizontalOverScroll()
        inflatedBinding.popularAlbumsRecyclerView.attachSafeHorizontalOverScroll()
        inflatedBinding.savedRecyclerView.attachSafeHorizontalOverScroll()

        inflatedBinding.refreshLayout.setOnRefreshListener {
            showShimmerData()
            showData()
            val activeCategory = homeCategories.firstOrNull { it.id == activeCategoryId }
                ?: homeCategories.firstOrNull()
            val previousActive = activeCategory?.let { categorySongCache[it.id] }
            categorySongCache.clear()
            if (activeCategory != null && previousActive != null) {
                categorySongCache[activeCategory.id] = previousActive
            }
            activeCategory?.let { loadHomeCategory(it, forceRefresh = true) }
        }

        MiniPlayerHelper.initMiniPlayer(this)

        showShimmerData()
        showData()

        showSavedLibrariesData()

        askNotificationPermission()
    }

    private fun showSavedLibrariesData() {
        if (isFinishing || isDestroyed || binding == null) return
        val appContext = applicationContext
        runInBackground {
            val prefs = SharedPreferenceManager.getInstance(appContext)
            prefs.syncLikedSongsLibrary()
            val savedLibraries = prefs.savedLibrariesData
            runOnUiThread {
                val currentBinding = binding ?: return@runOnUiThread
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (savedLibraries === lastSavedLibrariesRef && currentBinding.savedRecyclerView.adapter != null) {
                    return@runOnUiThread
                }
                lastSavedLibrariesRef = savedLibraries
                val hasItems = savedLibraries?.lists?.any { it != null } == true
                currentBinding.savedLibrariesSection.visibility =
                    if (hasItems) View.VISIBLE else View.GONE
                if (savedLibraries != null) {
                    currentBinding.savedRecyclerView.adapter = SavedLibrariesAdapter(
                        savedLibraries.lists ?: mutableListOf(),
                        isHorizontalCard = true
                    )
                }
            }
        }
    }



    override fun onResume() {
        super.onResume()
        NetworkChangeReceiver.registerReceiver(this, networkChangeReceiver)
        showSavedLibrariesData()
        binding?.bottomNavBar?.selectTab(R.id.nav_home, animate = false)
        MiniPlayerHelper.onActivityResume(this)
    }

    override fun onPause() {
        super.onPause()
        binding?.bottomNavBar?.removeCallbacks(backdropRefreshRunnable)
        NetworkChangeReceiver.unregisterReceiver(this, networkChangeReceiver)
        MiniPlayerHelper.onActivityPause(this)
    }

    override fun onDestroy() {
        super.onDestroy()
        binding?.bottomNavBar?.removeCallbacks(backdropRefreshRunnable)
        backgroundExecutor.shutdownNow()
        binding = null
    }

    private fun showData() {
        songs.clear()
        newReleaseSongs.clear()
        artists.clear()
        albums.clear()
        playlists.clear()

        RecommendationManager.getHomePersonalizedRecommendations(this) { title, subtitle, items ->
            val currentBinding = binding ?: return@getHomePersonalizedRecommendations
            recommendedSongs.clear()
            recommendedSongs.addAll(items)
            recommendationTitle = title
            recommendationSubtitle = subtitle

            currentBinding.recommendationsTitle?.text = title
            currentBinding.recommendationsSubtitle?.text = subtitle

            val recAdapter = ActivityMainHeroAdapter(recommendedSongs)
            currentBinding.recommendationsRecyclerView?.adapter = recAdapter
            recAdapter.notifyDataSetChanged()
        }

        localNewReleases.clear()
        countryNewReleases.clear()
        globalNewReleases.clear()
        allNewReleases.clear()
        newReleaseSongs.clear()

        val currentYear = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
        val currentYearStr = currentYear.toString()
        val userLocale = java.util.Locale.getDefault()
        val countryName = userLocale.displayCountry.takeIf { it.isNotBlank() } ?: "India"
        val languageName = userLocale.displayLanguage.takeIf { it.isNotBlank() && !it.equals("English", ignoreCase = true) }

        val localQueries = listOf(
            "$currentYearStr ${languageName ?: "Hindi"} latest songs",
            "$currentYearStr regional hits",
            "$currentYearStr local new releases",
            "$currentYearStr Punjabi new songs"
        )
        val countryQueries = listOf(
            "$currentYearStr $countryName hits",
            "$currentYearStr Bollywood new",
            "$currentYearStr national new releases",
            "$currentYearStr top $countryName"
        )
        val globalQueries = listOf(
            "$currentYearStr Global new releases",
            "$currentYearStr Global top hits",
            "$currentYearStr Billboard new",
            "$currentYearStr International pop hits"
        )

        val artistSeeds = listOf("Arijit", "Taylor", "Drake", "BTS", "Ed Sheeran", "Shreya", "Justin", "Badshah")
        val albumSeeds = listOf(currentYearStr, "Hits", "Latest", "New", "Sad", "Lo-Fi", "Romantic", "Rock", "Pop", "Classic", "Party")
        val playlistSeeds = listOf(currentYearStr, "Hits", "Latest", "Trending", "Party", "Devotional", "Chill", "Love", "Sad", "Top", "Classic")

        val artistQuery = artistSeeds.random()
        val albumQuery = albumSeeds.random()
        val playlistQuery = playlistSeeds.random()

        val apiManager = ApiManager(this)
        isFetchingHomeData = true
        pendingHomeRequests = 7

        fun syncAndDisplayNewReleases() {
            val currentBinding = binding ?: return
            val merged = SongTextUtils.interleaveLists(
                listOf(localNewReleases.toList(), countryNewReleases.toList(), globalNewReleases.toList())
            )
            val deduped = SongTextUtils.deduplicate(
                items = merged,
                idOf = { it.id },
                titleOf = { it.albumTitle.orEmpty() },
                artistOf = { it.albumSubTitle.orEmpty() }
            )
            val diverse = SongTextUtils.limitPerArtist(
                items = deduped,
                artistOf = { it.albumSubTitle.orEmpty() },
                maxTotal = 24,
                maxPerArtist = 2
            )
            allNewReleases.clear()
            allNewReleases.addAll(diverse)

            val checkedId = currentBinding.newReleasesChipGroup?.checkedChipId ?: R.id.new_releases_chip_all
            updateNewReleasesDisplay(checkedId)
        }

        val localLang = languageName?.lowercase(java.util.Locale.ROOT) ?: "hindi"
        val countryLangs = "hindi,punjabi,tamil,telugu"
        val globalLangs = "english"

        fun fetchCategoryReleases(languages: String, fallbackQuery: String, targetList: MutableList<AlbumItem>) {
            apiManager.fetchNewReleases(languages, 40, fallbackQuery, object : RequestNetwork.RequestListener {
                override fun onResponse(tag: String?, response: String?, responseHeaders: HashMap<String?, Any?>?) {
                    if (isFinishing || isDestroyed || binding == null) {
                        onHomeRequestFinished()
                        return
                    }
                    runInBackground {
                        try {
                            val songSearch = gson.fromJson(response, SongSearch::class.java)
                            if (songSearch?.success == true) {
                                val resultsList = songSearch.data?.results ?: emptyList()
                                val thisYearSongs = resultsList.filterNotNull().filter { isFromThisYear(it, currentYear) }
                                val candidates = if (thisYearSongs.isNotEmpty()) thisYearSongs else resultsList.filterNotNull()
                                val parsedItems = ArrayList<AlbumItem>(candidates.size)
                                val seenIds = HashSet<String?>()
                                for (results in candidates) {
                                    if (!seenIds.add(results.id)) continue
                                    val imageList = results.image
                                    val imageUrl = if (!imageList.isNullOrEmpty()) imageList[imageList.size - 1]?.url ?: "" else ""
                                    val artistName = results.artists?.primary?.firstOrNull()?.name().orEmpty()
                                    val subtitle = if (artistName.isNotBlank()) artistName else "${results.language ?: ""} ${results.year ?: currentYearStr}".trim()
                                    parsedItems.add(
                                        AlbumItem(
                                            results.name(),
                                            subtitle,
                                            imageUrl,
                                            results.id,
                                            "song"
                                        )
                                    )
                                }
                                BaseApplicationClass.sharedPreferenceManager?.homeNewReleasesRecommended = songSearch
                                runOnUiThread {
                                    try {
                                        if (!isFinishing && !isDestroyed && binding != null) {
                                            targetList.clear()
                                            targetList.addAll(parsedItems)
                                            syncAndDisplayNewReleases()
                                        }
                                    } finally {
                                        onHomeRequestFinished()
                                    }
                                }
                            } else {
                                runOnUiThread {
                                    try {
                                        if (!isFinishing && !isDestroyed && binding != null && allNewReleases.isEmpty()) {
                                            showOfflineData("newReleases")
                                        }
                                    } finally {
                                        onHomeRequestFinished()
                                    }
                                }
                            }
                        } catch (e: Exception) {
                            Log.e(TAG, "onResponse category new release error: ", e)
                            runOnUiThread {
                                try {
                                    if (!isFinishing && !isDestroyed && binding != null && allNewReleases.isEmpty()) {
                                        showOfflineData("newReleases")
                                    }
                                } finally {
                                    onHomeRequestFinished()
                                }
                            }
                        }
                    }
                }

                override fun onErrorResponse(tag: String?, message: String?) {
                    if (isFinishing || isDestroyed || binding == null) {
                        onHomeRequestFinished()
                        return
                    }
                    if (allNewReleases.isEmpty()) showOfflineData("newReleases")
                    onHomeRequestFinished()
                }
            })
        }

        fetchCategoryReleases(localLang, localQueries.random(), localNewReleases)
        fetchCategoryReleases(countryLangs, countryQueries.random(), countryNewReleases)
        fetchCategoryReleases(globalLangs, globalQueries.random(), globalNewReleases)

        RecommendationManager.getPopularSongs(this, limit = 20) { _, items ->
            val currentBinding = binding
            if (isFinishing || isDestroyed || currentBinding == null) {
                onHomeRequestFinished()
                return@getPopularSongs
            }
            try {
                if (items.isNotEmpty()) {
                    songs.clear()
                    songs.addAll(items)
                    val adapter = ActivityMainPopularSongs(songs)
                    currentBinding.popularSongsRecyclerView.adapter = adapter
                    adapter.notifyDataSetChanged()
                    updateTrendingGrid()
                } else {
                    showOfflineData("songs")
                }
            } finally {
                onHomeRequestFinished()
            }
        }

        apiManager.searchArtists(artistQuery, 0, 15, object : RequestNetwork.RequestListener {
            override fun onResponse(
                tag: String?,
                response: String?,
                responseHeaders: HashMap<String?, Any?>?
            ) {
                if (isFinishing || isDestroyed || binding == null) {
                    onHomeRequestFinished()
                    return
                }
                runInBackground {
                    try {
                        val artistSearch = gson.fromJson(response, ArtistsSearch::class.java)
                        if (artistSearch?.success == true) {
                            val parsedArtists = artistSearch.data?.results?.filterNotNull().orEmpty()
                            BaseApplicationClass.sharedPreferenceManager?.homeArtistsRecommended = artistSearch
                            runOnUiThread {
                                try {
                                    val currentBinding = binding
                                    if (!isFinishing && !isDestroyed && currentBinding != null) {
                                        artists.clear()
                                        artists.addAll(parsedArtists)
                                        val adapter = ActivityMainArtistsItemAdapter(artists)
                                        currentBinding.popularArtistsRecyclerView?.adapter = adapter
                                        adapter.notifyDataSetChanged()
                                    }
                                } finally {
                                    onHomeRequestFinished()
                                }
                            }
                        } else {
                            runOnUiThread {
                                try {
                                    if (!isFinishing && !isDestroyed && binding != null) {
                                        showOfflineData("artists")
                                    }
                                } finally {
                                    onHomeRequestFinished()
                                }
                            }
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "onResponse artist parse error: ", e)
                        runOnUiThread {
                            try {
                                if (!isFinishing && !isDestroyed && binding != null) {
                                    showOfflineData("artists")
                                }
                            } finally {
                                onHomeRequestFinished()
                            }
                        }
                    }
                }
            }

            override fun onErrorResponse(tag: String?, message: String?) {
                if (isFinishing || isDestroyed || binding == null) {
                    onHomeRequestFinished()
                    return
                }
                showOfflineData("artists")
                onHomeRequestFinished()
            }
        })

        apiManager.searchAlbums(albumQuery, 0, 15, object : RequestNetwork.RequestListener {
            override fun onResponse(
                tag: String?,
                response: String?,
                responseHeaders: HashMap<String?, Any?>?
            ) {
                if (isFinishing || isDestroyed || binding == null) {
                    onHomeRequestFinished()
                    return
                }
                runInBackground {
                    try {
                        val albumsSearch = gson.fromJson(response, AlbumsSearch::class.java)
                        if (albumsSearch?.success == true) {
                            val resultsList = albumsSearch.data?.results ?: emptyList()
                            val parsedAlbums = ArrayList<AlbumItem>(resultsList.size)
                            for (results in resultsList) {
                                if (results == null) continue
                                val imageList = results.image
                                val imageUrl =
                                    if (!imageList.isNullOrEmpty()) imageList[imageList.size - 1]?.url ?: "" else ""
                                parsedAlbums.add(
                                    AlbumItem(
                                        results.name(), results.language + " " + results.year,
                                        imageUrl, results.id, "album"
                                    )
                                )
                            }
                            BaseApplicationClass.sharedPreferenceManager?.homeAlbumsRecommended = albumsSearch
                            runOnUiThread {
                                try {
                                    val currentBinding = binding
                                    if (!isFinishing && !isDestroyed && currentBinding != null) {
                                        albums.clear()
                                        albums.addAll(parsedAlbums)
                                        val adapter = ActivityMainAlbumItemAdapter(albums)
                                        currentBinding.popularAlbumsRecyclerView.adapter = adapter
                                        adapter.notifyDataSetChanged()
                                        updateTrendingGrid()
                                    }
                                } finally {
                                    onHomeRequestFinished()
                                }
                            }
                        } else {
                            runOnUiThread {
                                try {
                                    if (!isFinishing && !isDestroyed && binding != null) {
                                        showOfflineData("albums")
                                    }
                                } finally {
                                    onHomeRequestFinished()
                                }
                            }
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "onResponse album parse error: ", e)
                        runOnUiThread {
                            try {
                                if (!isFinishing && !isDestroyed && binding != null) {
                                    showOfflineData("albums")
                                }
                            } finally {
                                onHomeRequestFinished()
                            }
                        }
                    }
                }
            }

            override fun onErrorResponse(tag: String?, message: String?) {
                if (isFinishing || isDestroyed || binding == null) {
                    onHomeRequestFinished()
                    return
                }
                showOfflineData("albums")
                onHomeRequestFinished()
            }
        })

        apiManager.searchPlaylists(
            playlistQuery, null, null,
            object : RequestNetwork.RequestListener {
                override fun onResponse(
                    tag: String?,
                    response: String?,
                    responseHeaders: HashMap<String?, Any?>?
                ) {
                    if (isFinishing || isDestroyed || binding == null) {
                        onHomeRequestFinished()
                        return
                    }
                    runInBackground {
                        try {
                            val playlistsSearch = gson.fromJson(response, PlaylistsSearch::class.java)
                            if (playlistsSearch?.success == true) {
                                val resultsList = playlistsSearch.data?.results ?: emptyList()
                                val parsedPlaylists = ArrayList<AlbumItem>(resultsList.size)
                                for (results in resultsList) {
                                    if (results == null) continue
                                    val imageList = results.image
                                    val imageUrl =
                                        if (!imageList.isNullOrEmpty()) imageList[imageList.size - 1]?.url ?: "" else ""
                                    parsedPlaylists.add(
                                        AlbumItem(
                                            results.name(), "",
                                            imageUrl, results.id, "playlist"
                                        )
                                    )
                                }
                                BaseApplicationClass.sharedPreferenceManager?.homePlaylistRecommended = playlistsSearch
                                runOnUiThread {
                                    try {
                                        val currentBinding = binding
                                        if (!isFinishing && !isDestroyed && currentBinding != null) {
                                            playlists.clear()
                                            playlists.addAll(parsedPlaylists)
                                            val adapter = ActivityMainPlaylistAdapter(playlists)
                                            currentBinding.playlistRecyclerView.adapter = adapter
                                            adapter.notifyDataSetChanged()
                                        }
                                    } finally {
                                        onHomeRequestFinished()
                                    }
                                }
                            } else {
                                runOnUiThread {
                                    try {
                                        if (!isFinishing && !isDestroyed && binding != null) {
                                            showOfflineData("playlists")
                                        }
                                    } finally {
                                        onHomeRequestFinished()
                                    }
                                }
                            }
                        } catch (e: Exception) {
                            Log.e(TAG, "onResponse playlist parse error: ", e)
                            runOnUiThread {
                                try {
                                    if (!isFinishing && !isDestroyed && binding != null) {
                                        showOfflineData("playlists")
                                    }
                                } finally {
                                    onHomeRequestFinished()
                                }
                            }
                        }
                    }
                }

                override fun onErrorResponse(tag: String?, message: String?) {
                    if (isFinishing || isDestroyed || binding == null) {
                        onHomeRequestFinished()
                        return
                    }
                    showOfflineData("playlists")
                    onHomeRequestFinished()
                }
            })
    }

    private fun showShimmerData() {
        val currentBinding = binding ?: return
        val dataShimmer: MutableList<AlbumItem?> = ArrayList()
        val artistsShimmer: MutableList<ArtistsSearch.Data.Results?> = ArrayList()
        for (i in 0..9) {
            dataShimmer.add(AlbumItem("<shimmer>", "<shimmer>", "<shimmer>", "<shimmer>"))
            artistsShimmer.add(
                ArtistsSearch.Data.Results(
                    "<shimmer>",
                    "<shimmer>",
                    "<shimmer>",
                    "<shimmer>",
                    "<shimmer>",
                    null
                )
            )
        }
        currentBinding.recommendationsRecyclerView?.adapter = ActivityMainHeroAdapter(dataShimmer)
        currentBinding.categoriesRecyclerView?.adapter = ActivityMainAlbumItemAdapter(dataShimmer)
        currentBinding.newReleasesRecyclerView?.adapter = ActivityMainAlbumItemAdapter(dataShimmer)
        currentBinding.popularSongsRecyclerView.adapter = ActivityMainAlbumItemAdapter(dataShimmer)
        currentBinding.popularAlbumsRecyclerView.adapter = ActivityMainAlbumItemAdapter(dataShimmer)
        currentBinding.popularArtistsRecyclerView?.adapter = ActivityMainArtistsItemAdapter(artistsShimmer)
        currentBinding.playlistRecyclerView.adapter = ActivityMainPlaylistAdapter(dataShimmer.take(6).toMutableList())
    }

    private fun setupCategoryChips(inflatedBinding: ActivityMainBinding) {
        val chipGroup = inflatedBinding.categoriesChipGroup
        chipGroup.removeAllViews()
        var initialChipId = View.NO_ID
        val categoryByChipId = HashMap<Int, MusicCategory>()

        homeCategories.forEachIndexed { index, category ->
            val chip = layoutInflater.inflate(
                R.layout.item_category_chip,
                chipGroup,
                false
            ) as com.google.android.material.chip.Chip
            val viewId = View.generateViewId()
            chip.id = viewId
            chip.text = category.title
            categoryByChipId[viewId] = category
            if (index == 0) {
                initialChipId = viewId
                activeCategoryId = category.id
            }
            chipGroup.addView(chip)
        }

        if (initialChipId != View.NO_ID) {
            chipGroup.check(initialChipId)
            homeCategories.firstOrNull()?.let { loadHomeCategory(it) }
        }

        chipGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            val id = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            val category = categoryByChipId[id] ?: return@setOnCheckedStateChangeListener
            if (category.id == activeCategoryId && categorySongCache.containsKey(category.id)) {
                return@setOnCheckedStateChangeListener
            }
            activeCategoryId = category.id
            loadHomeCategory(category)
        }
    }

    private fun loadHomeCategory(category: MusicCategory, forceRefresh: Boolean = false) {
        val currentBinding = binding ?: return
        currentBinding.categoriesSubtitle?.text = "${category.title} picks"

        val previousCached = categorySongCache[category.id]
        if (!forceRefresh && previousCached != null) {
            currentBinding.categoriesRecyclerView?.adapter = ActivityMainPopularSongs(previousCached.toMutableList())
            currentBinding.categoriesRecyclerView?.scrollToPosition(0)
            return
        }

        val shimmer = MutableList<AlbumItem?>(8) {
            AlbumItem("<shimmer>", "<shimmer>", "<shimmer>", "<shimmer>")
        }
        currentBinding.categoriesRecyclerView?.adapter = ActivityMainAlbumItemAdapter(shimmer)

        ApiManager(this).searchSongs(category.query, 1, 24, object : RequestNetwork.RequestListener {
            override fun onResponse(
                tag: String?,
                response: String?,
                responseHeaders: HashMap<String?, Any?>?
            ) {
                if (isFinishing || isDestroyed || binding == null) return
                runInBackground {
                    try {
                        val songSearch = gson.fromJson(response, SongSearch::class.java)
                        val songsList = songSearch?.data?.results.orEmpty()
                            .filterNotNull()
                            .filter { MusicCategories.isPlayableMusicTrack(it) }
                        val deduped = SongTextUtils.deduplicate(
                            items = songsList,
                            idOf = { it.id },
                            titleOf = { it.name() },
                            artistOf = { it.artists?.primary?.firstOrNull()?.name().orEmpty() }
                        )
                        val diverse = SongTextUtils.limitPerArtist(
                            items = deduped,
                            artistOf = { it.artists?.primary?.firstOrNull()?.name().orEmpty() },
                            maxTotal = 16,
                            maxPerArtist = 2
                        )
                        val items = diverse.map { song ->
                            val imageUrl = song.image?.lastOrNull()?.url.orEmpty()
                            val artist = song.artists?.primary?.firstOrNull()?.name().orEmpty()
                            val subtitle = artist.ifBlank { "${song.language.orEmpty()} ${song.year.orEmpty()}".trim() }
                            AlbumItem(song.name(), subtitle, imageUrl, song.id, "song")
                        }
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            val activeBinding = binding ?: return@runOnUiThread
                            if (items.isNotEmpty()) {
                                categorySongCache[category.id] = items
                            }
                            if (activeCategoryId == category.id) {
                                val finalItems = if (items.isNotEmpty()) items else previousCached.orEmpty()
                                activeBinding.categoriesRecyclerView?.adapter = ActivityMainPopularSongs(finalItems.toMutableList())
                                activeBinding.categoriesRecyclerView?.scrollToPosition(0)
                            }
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "loadHomeCategory error for '${category.title}'", e)
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            val activeBinding = binding ?: return@runOnUiThread
                            if (activeCategoryId == category.id) {
                                activeBinding.categoriesRecyclerView?.adapter = ActivityMainPopularSongs(previousCached.orEmpty().toMutableList())
                            }
                        }
                    }
                }
            }

            override fun onErrorResponse(tag: String?, message: String?) {
                Log.w(TAG, "loadHomeCategory failed for '${category.title}': $message")
                if (isFinishing || isDestroyed) return
                val activeBinding = binding ?: return
                if (activeCategoryId == category.id) {
                    activeBinding.categoriesRecyclerView?.adapter = ActivityMainPopularSongs(previousCached.orEmpty().toMutableList())
                }
            }
        })
    }

    private fun isFromThisYear(song: SongResponse.Song?, targetYear: Int): Boolean {
        if (song == null) return false
        val targetYearStr = targetYear.toString()
        val yearStr = song.year?.trim()
        val releaseDate = song.releaseDate?.trim()

        if (yearStr == targetYearStr) return true
        if (!releaseDate.isNullOrEmpty() && releaseDate.contains(targetYearStr)) return true

        val parsedYear = yearStr?.toIntOrNull()
        if (parsedYear != null && parsedYear >= targetYear) return true

        return false
    }

    private fun updateNewReleasesDisplay(checkedId: Int) {
        val currentBinding = binding ?: return
        val currentYear = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
        newReleaseSongs.clear()
        when (checkedId) {
            R.id.new_releases_chip_local -> {
                newReleaseSongs.addAll(localNewReleases)
                currentBinding.newReleasesSubtitle?.text = "Local & regional fresh releases ($currentYear)"
            }
            R.id.new_releases_chip_country -> {
                newReleaseSongs.addAll(countryNewReleases)
                currentBinding.newReleasesSubtitle?.text = "Country-wide top fresh releases ($currentYear)"
            }
            R.id.new_releases_chip_global -> {
                newReleaseSongs.addAll(globalNewReleases)
                currentBinding.newReleasesSubtitle?.text = "Global international fresh releases ($currentYear)"
            }
            else -> {
                newReleaseSongs.addAll(allNewReleases)
                currentBinding.newReleasesSubtitle?.text = "This year's fresh tracks • Local, Country & Global ($currentYear)"
            }
        }
        val adapter = ActivityMainPopularSongs(newReleaseSongs)
        currentBinding.newReleasesRecyclerView?.adapter = adapter
        adapter.notifyDataSetChanged()
        updateTrendingGrid()
    }

    private fun showOfflineData(section: String? = null) {
        val currentBinding = binding ?: return
        val prefManager = BaseApplicationClass.sharedPreferenceManager ?: return
        val currentYear = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)

        if ((section == null || section == "newReleases") && allNewReleases.isEmpty()) {
            newReleaseSongs.clear()
            localNewReleases.clear()
            countryNewReleases.clear()
            globalNewReleases.clear()
            val newReleasesSearch: SongSearch? = prefManager.homeNewReleasesRecommended
            if (newReleasesSearch?.success == true) {
                val resultsList = newReleasesSearch.data?.results ?: emptyList()
                for (results in resultsList) {
                    if (results == null || !isFromThisYear(results, currentYear)) continue
                    val imageList = results.image
                    val imageUrl =
                        if (!imageList.isNullOrEmpty()) imageList[imageList.size - 1]?.url ?: "" else ""
                    newReleaseSongs.add(
                        AlbumItem(
                            results.name(), "${results.language ?: ""} ${results.year ?: currentYear}".trim(),
                            imageUrl, results.id, "song"
                        )
                    )
                }
                allNewReleases.addAll(newReleaseSongs.filterNotNull())
                val adapter = ActivityMainPopularSongs(newReleaseSongs)
                currentBinding.newReleasesRecyclerView?.adapter = adapter
                adapter.notifyDataSetChanged()
            }
        }

        if ((section == null || section == "songs") && songs.isEmpty()) {
            val songSearch: SongSearch? = prefManager.homeSongsRecommended
            if (songSearch?.success == true) {
                val resultsList = songSearch.data?.results ?: emptyList()
                for (results in resultsList) {
                    if (results == null) continue
                    val imageList = results.image
                    val imageUrl =
                        if (!imageList.isNullOrEmpty()) imageList[imageList.size - 1]?.url ?: "" else ""
                    songs.add(
                        AlbumItem(
                            results.name(),
                            TasteProfileEngine.formatSongSubtitle(results),
                            imageUrl,
                            results.id,
                            "song"
                        )
                    )
                }
                val adapter = ActivityMainPopularSongs(songs)
                currentBinding.popularSongsRecyclerView.adapter = adapter
                adapter.notifyDataSetChanged()
            }
        }

        if ((section == null || section == "artists") && artists.isEmpty()) {
            val artistsSearch: ArtistsSearch? = prefManager.homeArtistsRecommended
            if (artistsSearch?.success == true) {
                val resultsList = artistsSearch.data?.results ?: emptyList()
                for (results in resultsList) {
                    if (results == null) continue
                    artists.add(results)
                }
                val adapter = ActivityMainArtistsItemAdapter(artists)
                currentBinding.popularArtistsRecyclerView?.adapter = adapter
                adapter.notifyDataSetChanged()
            }
        }

        if ((section == null || section == "albums") && albums.isEmpty()) {
            val albumsSearch: AlbumsSearch? = prefManager.homeAlbumsRecommended
            if (albumsSearch?.success == true) {
                val resultsList = albumsSearch.data?.results ?: emptyList()
                for (results in resultsList) {
                    if (results == null) continue
                    val imageList = results.image
                    val imageUrl =
                        if (!imageList.isNullOrEmpty()) imageList[imageList.size - 1]?.url ?: "" else ""
                    albums.add(
                        AlbumItem(
                            results.name(), "${results.language ?: ""} ${results.year}".trim(),
                            imageUrl, results.id, "album"
                        )
                    )
                }
                val adapter = ActivityMainAlbumItemAdapter(albums)
                currentBinding.popularAlbumsRecyclerView.adapter = adapter
                adapter.notifyDataSetChanged()
                updateTrendingGrid()
            }
        }

        if ((section == null || section == "playlists") && playlists.isEmpty()) {
            val playlistsSearch: PlaylistsSearch? = prefManager.homePlaylistRecommended
            if (playlistsSearch?.success == true) {
                val resultsList = playlistsSearch.data?.results ?: emptyList()
                for (results in resultsList) {
                    if (results == null) continue
                    val imageList = results.image
                    val imageUrl =
                        if (!imageList.isNullOrEmpty()) imageList[imageList.size - 1]?.url ?: "" else ""
                    playlists.add(
                        AlbumItem(
                            results.name(), "", imageUrl,
                            results.id, "playlist"
                        )
                    )
                }
                val adapter = ActivityMainPlaylistAdapter(playlists)
                currentBinding.playlistRecyclerView.adapter = adapter
                adapter.notifyDataSetChanged()
            }
        }
    }

    fun openSearch(view: View?) {
        startActivity(Intent(this, SearchActivity::class.java))
    }

    private val requestPermissionLauncher = registerForActivityResult(RequestPermission()) { _: Boolean? -> }

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                requestPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    companion object {
        fun calculateNoOfColumns(
            context: Context,
            columnWidthDp: Float
        ): Int {
            val displayMetrics = context.resources.displayMetrics
            val screenWidthDp = displayMetrics.widthPixels / displayMetrics.density
            return (screenWidthDp / columnWidthDp + 0.5).toInt()
        }
    }

    private fun updateTrendingGrid() {
        val currentBinding = binding ?: return
        val trendingItems = mutableListOf<AlbumItem?>()
        val combined = ArrayList<AlbumItem?>()
        combined.addAll(albums.filterNotNull())
        combined.addAll(songs.filterNotNull())
        combined.addAll(newReleaseSongs.filterNotNull())
        combined.shuffle()
        for (item in combined) {
            if (item != null && item.id != "<shimmer>" && trendingItems.size < 6) {
                trendingItems.add(item)
            }
        }
        if (trendingItems.isNotEmpty()) {
            currentBinding.trendingRecyclerView?.adapter =
                ActivityMainTrendingAdapter(trendingItems)
        }
    }

    private fun setupBottomNavigation() {
        binding?.bottomNavBar?.onTabSelectedListener = { tabId ->
            when (tabId) {
                R.id.nav_home -> {
                    binding?.nestedScrollView?.smoothScrollTo(0, 0)
                }
                R.id.nav_favorites -> {
                    startActivity(Intent(this, FavoritesActivity::class.java))
                }
                R.id.nav_radio -> {
                    startActivity(Intent(this, RadioActivity::class.java))
                }
                R.id.nav_search -> {
                    startActivity(Intent(this, SearchActivity::class.java))
                }
                R.id.nav_library -> {
                    startActivity(Intent(this, SavedLibrariesActivity::class.java))
                }
            }
        }
    }

    private fun setupGreeting() {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val greeting = when (hour) {
            in 4..11 -> "Good Morning"
            in 12..16 -> "Good Afternoon"
            in 17..22 -> "Good Evening"
            else -> "Good Night"
        }
        binding?.greetingText?.text = "Home"
        binding?.subGreetingText?.text = greeting
    }

    private fun showRecommendationsBottomSheet() {
        showSongsBottomSheet(recommendationTitle, recommendationSubtitle, recommendedSongs)
    }

    private fun showSongsBottomSheet(
        title: String,
        subtitle: String,
        items: List<AlbumItem?>
    ) {
        val validItems = items.filterNotNull().filter { !it.id.isNullOrBlank() && it.id != "<shimmer>" }
        if (validItems.isEmpty()) return
        try {
            val bottomSheetDialog = BottomSheetDialog(this, R.style.MyBottomSheetDialogTheme)
            val sheetBinding = RecommendationsBottomSheetBinding.inflate(layoutInflater)

            sheetBinding.sheetTitle.text = title
            sheetBinding.sheetSubtitle.text = subtitle

            sheetBinding.closeSheetBtn.setOnClickListener {
                bottomSheetDialog.dismiss()
            }

            sheetBinding.playAllRecommended.setOnClickListener {
                val trackIds = validItems.mapNotNull { it.id }
                if (trackIds.isNotEmpty()) {
                    MusicPlayerManager.trackQueue = trackIds.toMutableList()
                    MusicPlayerManager.track_position = 0
                    MusicPlayerManager.MUSIC_ID = trackIds[0]
                    MusicPlayerManager.playTrack()
                    startActivity(Intent(this, MusicOverviewActivity::class.java))
                    bottomSheetDialog.dismiss()
                }
            }

            sheetBinding.queueAllRecommended.setOnClickListener {
                val trackIds = validItems.mapNotNull { it.id }
                val currentQueue = MusicPlayerManager.trackQueue ?: mutableListOf()
                var addedCount = 0
                trackIds.forEach { id ->
                    if (!currentQueue.contains(id)) {
                        currentQueue.add(id)
                        addedCount++
                    }
                }
                MusicPlayerManager.trackQueue = currentQueue
                Toast.makeText(this, "Added $addedCount songs to queue", Toast.LENGTH_SHORT).show()
                bottomSheetDialog.dismiss()
            }

            sheetBinding.recommendationsSheetRecyclerView.layoutManager = LinearLayoutManager(this)
            val adapter = ActivityListSongsItemAdapter(
                validItems.map { item ->
                    val cleanArtist = item.albumSubTitle().substringBefore(" · ").trim()
                    val artistObj = cleanArtist.takeIf { it.isNotBlank() }?.let {
                        SongResponse.Artist(null, it, null, null, null, null)
                    }
                    val artistList = artistObj?.let { mutableListOf<SongResponse.Artist?>(it) }
                    SongResponse.Song(
                        id = item.id,
                        name = item.albumTitle,
                        type = "song",
                        year = null,
                        releaseDate = null,
                        duration = null,
                        label = null,
                        explicitContent = false,
                        playCount = null,
                        language = null,
                        hasLyrics = false,
                        lyricsId = null,
                        lyrics = null,
                        url = null,
                        copyright = null,
                        album = null,
                        artists = artistList?.let { SongResponse.Artists(it, null, it) },
                        image = mutableListOf(SongResponse.Image("high", item.albumCover)),
                        downloadUrl = null
                    )
                }.toMutableList()
            )
            sheetBinding.recommendationsSheetRecyclerView.adapter = adapter

            bottomSheetDialog.setContentView(sheetBinding.root)
            bottomSheetDialog.show()
        } catch (e: Exception) {
            Log.e(TAG, "Error showing songs bottom sheet: ", e)
        }
    }


}
