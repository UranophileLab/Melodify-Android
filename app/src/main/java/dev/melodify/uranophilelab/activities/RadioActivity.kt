package dev.melodify.uranophilelab.activities

import android.content.Intent
import android.os.Bundle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import dev.melodify.uranophilelab.R
import dev.melodify.uranophilelab.adapters.RadioStationAdapter
import dev.melodify.uranophilelab.adapters.RadioStationItem
import dev.melodify.uranophilelab.databinding.ActivityRadioBinding
import dev.melodify.uranophilelab.model.AlbumItem
import dev.melodify.uranophilelab.utils.HapticUtil
import dev.melodify.uranophilelab.utils.MiniPlayerHelper
import dev.melodify.uranophilelab.utils.RecommendationManager

class RadioActivity : AppCompatActivity() {

    private var binding: ActivityRadioBinding? = null
    private val collectedTracks = mutableListOf<AlbumItem>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivityRadioBinding.inflate(layoutInflater)
        val b = binding!!
        setContentView(b.root)

        ViewCompat.setOnApplyWindowInsetsListener(b.main) { _, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            b.radioContentContainer.setPadding(
                b.radioContentContainer.paddingLeft,
                systemBars.top + (12 * resources.displayMetrics.density).toInt(),
                b.radioContentContainer.paddingRight,
                (148 * resources.displayMetrics.density).toInt()
            )
            insets
        }

        MiniPlayerHelper.initMiniPlayer(this)
        MiniPlayerHelper.attachBackdrop(this, b.nestedScrollView, b.radioContentContainer)
        b.bottomNavBar.attachBackdrop(b.nestedScrollView, b.radioContentContainer)
        b.bottomNavBar.selectTab(R.id.nav_radio, animate = false)

        b.radioStationsRecyclerView.layoutManager = LinearLayoutManager(this)

        b.profileButton.setOnClickListener { v ->
            HapticUtil.tap(v)
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        b.refreshLayout.setOnRefreshListener {
            collectedTracks.clear()
            loadStations()
        }

        b.bottomNavBar.onTabSelectedListener = { tabId ->
            when (tabId) {
                R.id.nav_home -> {
                    startActivity(
                        Intent(this, MainActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    )
                    finish()
                }
                R.id.nav_favorites -> {
                    startActivity(Intent(this, FavoritesActivity::class.java))
                    finish()
                }
                R.id.nav_radio -> {
                    b.nestedScrollView.smoothScrollTo(0, 0)
                }
                R.id.nav_library -> {
                    startActivity(Intent(this, SavedLibrariesActivity::class.java))
                    finish()
                }
                R.id.nav_search -> {
                    startActivity(Intent(this, SearchActivity::class.java))
                }
            }
        }

        loadStations()
    }

    override fun onResume() {
        super.onResume()
        binding?.bottomNavBar?.selectTab(R.id.nav_radio, animate = false)
        MiniPlayerHelper.onActivityResume(this)
        MiniPlayerHelper.refreshBackdrop(this)
        binding?.bottomNavBar?.refreshBackdrop()
    }

    override fun onPause() {
        super.onPause()
        MiniPlayerHelper.onActivityPause(this)
    }

    override fun onDestroy() {
        super.onDestroy()
        binding = null
    }

    private fun loadStations() {
        val b = binding ?: return
        var pending = 2

        fun tryRender() {
            if (isFinishing || isDestroyed) return
            val activeBinding = binding ?: return
            val distinct = collectedTracks
                .filter { !it.id.isNullOrBlank() && it.id != "<shimmer>" }
                .distinctBy { it.id }

            if (distinct.isNotEmpty()) {
                val stations = buildStations(distinct)
                activeBinding.radioStationsRecyclerView.adapter =
                    RadioStationAdapter(stations)
                activeBinding.radioContentContainer.post {
                    if (isFinishing || isDestroyed) return@post
                    MiniPlayerHelper.refreshBackdrop(this)
                    binding?.bottomNavBar?.refreshBackdrop()
                }
            }

            pending--
            if (pending <= 0) {
                activeBinding.refreshLayout.isRefreshing = false
            }
        }

        RecommendationManager.getHomePersonalizedRecommendations(this) { _, _, items ->
            collectedTracks.addAll(items)
            tryRender()
        }

        RecommendationManager.getPopularSongs(this, limit = 24) { _, items ->
            collectedTracks.addAll(items)
            tryRender()
        }
    }

    private fun buildStations(tracks: List<AlbumItem>): List<RadioStationItem> {
        val stations = mutableListOf<RadioStationItem>()
        val usedIds = mutableSetOf<String>()

        fun pickFeatured(offset: Int): AlbumItem {
            val candidate = tracks.firstOrNull { it.id != null && it.id !in usedIds }
                ?: tracks[offset % tracks.size]
            candidate.id?.let { usedIds.add(it) }
            return candidate
        }

        stations.add(
            RadioStationItem(
                name = "Melodify 1",
                tagline = "The new music matter",
                schedule = "LIVE • 9:30 - 11:30 PM",
                tracks = tracks,
                featuredTrack = pickFeatured(0)
            )
        )
        if (tracks.size >= 2) {
            stations.add(
                RadioStationItem(
                    name = "Melodify Hits",
                    tagline = "Songs you know and love",
                    schedule = "ON AIR • ALL DAY",
                    tracks = tracks.reversed(),
                    featuredTrack = pickFeatured(1)
                )
            )
        }
        if (tracks.size >= 3) {
            stations.add(
                RadioStationItem(
                    name = "Melodify Chill",
                    tagline = "Late-night grooves & acoustic vibes",
                    schedule = "CURATED • MIX",
                    tracks = tracks.shuffled(),
                    featuredTrack = pickFeatured(2)
                )
            )
        }
        if (tracks.size >= 4) {
            stations.add(
                RadioStationItem(
                    name = "Melodify Discovery",
                    tagline = "Fresh picks curated for you",
                    schedule = "UPDATED DAILY",
                    tracks = tracks.shuffled(),
                    featuredTrack = pickFeatured(3)
                )
            )
        }
        return stations
    }
}
