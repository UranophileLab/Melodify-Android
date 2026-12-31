package dev.melodify.uranophilelab.activities

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.TextView
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.gson.Gson
import dev.melodify.uranophilelab.R
import dev.melodify.uranophilelab.adapters.ActivitySearchListItemAdapter
import dev.melodify.uranophilelab.adapters.MusicCategoryAdapter
import dev.melodify.uranophilelab.databinding.ActivitySearchBinding
import dev.melodify.uranophilelab.model.SearchListItem
import dev.melodify.uranophilelab.network.ApiManager
import dev.melodify.uranophilelab.network.utility.RequestNetwork
import dev.melodify.uranophilelab.records.GlobalSearch
import dev.melodify.uranophilelab.records.GlobalSearch.Data.TopQuery
import dev.melodify.uranophilelab.records.SongSearch
import dev.melodify.uranophilelab.records.AlbumsSearch
import dev.melodify.uranophilelab.records.PlaylistsSearch
import dev.melodify.uranophilelab.records.ArtistsSearch
import dev.melodify.uranophilelab.utils.MiniPlayerHelper
import dev.melodify.uranophilelab.utils.MusicCategories
import dev.melodify.uranophilelab.utils.MusicCategory
import dev.melodify.uranophilelab.utils.SearchResultRanker
import dev.melodify.uranophilelab.utils.SharedPreferenceManager
import dev.melodify.uranophilelab.utils.SongTextUtils
import me.everything.android.ui.overscroll.OverScrollDecoratorHelper
import java.util.Locale
import androidx.core.net.toUri

class SearchActivity : AppCompatActivity() {
    var binding: ActivitySearchBinding? = null
    private val TAG = "SearchActivity"
    var globalSearch: GlobalSearch? = null
    var songSearch: SongSearch? = null
    var albumsSearch: AlbumsSearch? = null
    var playlistsSearch: PlaylistsSearch? = null
    var artistsSearch: ArtistsSearch? = null
    private var searchAdapter: ActivitySearchListItemAdapter? = null
    private val searchHandler = Handler(Looper.getMainLooper())
    private var searchRunnable: Runnable? = null
    private var currentQuery: String = ""
    private var suppressTextWatcher: Boolean = false

    // ── Search history ────────────────────────────────────────────────────────
    private val HISTORY_PREFS = "search_history"
    private val HISTORY_KEY   = "queries"
    private val MAX_HISTORY   = 8

    private fun loadHistory(): ArrayDeque<String> {
        val prefs = getSharedPreferences(HISTORY_PREFS, Context.MODE_PRIVATE)
        val set   = prefs.getStringSet(HISTORY_KEY, emptySet()) ?: emptySet()
        // The set is unordered – we store order as "0:query" prefixes
        return set
            .mapNotNull { entry ->
                val idx = entry.indexOf(':')
                if (idx < 0) null else Pair(entry.substring(0, idx).toIntOrNull() ?: 0, entry.substring(idx + 1))
            }
            .sortedByDescending { it.first }
            .map { it.second }
            .let { ArrayDeque(it) }
    }

    private fun saveHistory(history: ArrayDeque<String>) {
        val prefs = getSharedPreferences(HISTORY_PREFS, Context.MODE_PRIVATE)
        val set = history.mapIndexed { idx, q -> "${history.size - idx}:$q" }.toSet()
        prefs.edit().putStringSet(HISTORY_KEY, set).apply()
    }

    private fun addToHistory(query: String) {
        if (query.isBlank()) return
        val history = loadHistory()
        history.remove(query)          // de-dupe
        history.addFirst(query)        // most recent first
        while (history.size > MAX_HISTORY) history.removeLast()
        saveHistory(history)
    }

    private fun clearHistory() {
        saveHistory(ArrayDeque())
    }

    /** Rebuild history chips from SharedPreferences */
    private fun refreshHistoryPanel() {
        val currentBinding = binding ?: return
        val history = loadHistory()
        val chipGroup = currentBinding.historyChipGroup
        val container = currentBinding.searchHistoryContainer
        chipGroup?.removeAllViews()
        if (history.isEmpty()) {
            container?.visibility = View.GONE
            return
        }
        history.forEach { query ->
            val chip = Chip(this)
            chip.text = query
            chip.isCheckable = false
            chip.chipBackgroundColor = ContextCompat.getColorStateList(this, R.color.chip_background_color)
            chip.setTextColor(ContextCompat.getColorStateList(this, R.color.chip_text_color))
            chip.chipStrokeColor = ContextCompat.getColorStateList(this, R.color.chip_stroke_color)
            chip.chipStrokeWidth = 1f
            chip.setOnClickListener {
                addToHistory(query)
                setQuerySilently(query)
                hideHistoryPanel()
                showData(query)
            }
            chipGroup?.addView(chip)
        }
        // Only show if the edit field is currently empty and focused
        val isEmpty = currentBinding.edittext.text.isNullOrEmpty()
        container?.visibility = if (isEmpty) View.VISIBLE else View.GONE
    }

    private fun showHistoryPanel() {
        refreshHistoryPanel()
    }

    private fun hideHistoryPanel() {
        binding?.searchHistoryContainer?.visibility = View.GONE
    }

    private fun showBrowseCategories() {
        binding?.categoriesContainer?.visibility = View.VISIBLE
        binding?.recyclerView?.visibility = View.GONE
        binding?.emptyStateContainer?.visibility = View.GONE
    }

    private fun showSearchResults() {
        binding?.categoriesContainer?.visibility = View.GONE
        binding?.recyclerView?.visibility = View.VISIBLE
        binding?.emptyStateContainer?.visibility = View.GONE
    }

    private fun showEmptyState(query: String) {
        val b = binding ?: return
        b.categoriesContainer.visibility = View.GONE
        b.recyclerView.visibility = View.GONE
        b.emptyStateContainer.visibility = View.VISIBLE
        b.emptyStateTitle.text = if (query.isNotBlank()) {
            "No results found for \"$query\""
        } else {
            "No results found"
        }
    }

    private fun hideEmptyState() {
        binding?.emptyStateContainer?.visibility = View.GONE
    }

    private fun setQuerySilently(query: String) {
        suppressTextWatcher = true
        binding?.edittext?.setText(query)
        binding?.edittext?.setSelection(query.length)
        binding?.clearIcon?.visibility = if (query.isEmpty()) View.GONE else View.VISIBLE
        suppressTextWatcher = false
    }

    private fun openCategory(category: MusicCategory) {
        searchRunnable?.let { searchHandler.removeCallbacks(it) }
        currentQuery = category.query
        globalSearch = null
        songSearch = null
        albumsSearch = null
        playlistsSearch = null
        artistsSearch = null
        setQuerySilently(category.title)
        hideHistoryPanel()
        binding?.edittext?.clearFocus()
        binding?.edittext?.let { hideKeyboard(it) }
        showSearchResults()
        showShimmerData()

        binding?.chipGroup?.check(R.id.chip_song)
        ApiManager(this).searchSongs(category.query, 1, 40, object : RequestNetwork.RequestListener {
            override fun onResponse(
                tag: String?,
                response: String?,
                responseHeaders: HashMap<String?, Any?>?
            ) {
                if (isFinishing || isDestroyed || binding == null || currentQuery != category.query) return
                lifecycleScope.launch(Dispatchers.Default) {
                    val parsed = try {
                        Gson().fromJson(response, SongSearch::class.java)
                    } catch (_: Exception) {
                        null
                    }
                    val songs = parsed?.data?.results.orEmpty()
                        .filterNotNull()
                        .filter { MusicCategories.isPlayableMusicTrack(it) }
                    val ranked = SearchResultRanker.rankSongs(songs, category.title)
                    withContext(Dispatchers.Main) {
                        if (isFinishing || isDestroyed || binding == null || currentQuery != category.query) return@withContext
                        songSearch = SongSearch(
                            success = parsed?.success == true,
                            data = SongSearch.Data(ranked.size, 0, ranked.toMutableList())
                        )
                        refreshData()
                    }
                }
            }

            override fun onErrorResponse(tag: String?, message: String?) {
                if (isFinishing || isDestroyed || binding == null || currentQuery != category.query) return
                searchAdapter?.updateData(mutableListOf())
                showEmptyState(category.title)
                Toast.makeText(this@SearchActivity, message ?: "Failed to load ${category.title}", Toast.LENGTH_SHORT).show()
            }
        })
    }
    // ─────────────────────────────────────────────────────────────────────────

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySearchBinding.inflate(layoutInflater)
        setContentView(binding!!.getRoot())
        MiniPlayerHelper.initMiniPlayer(this)
        val searchScroll = binding?.searchNestedScroll
        val searchContent = binding?.searchContentContainer
        if (searchScroll != null && searchContent != null) {
            MiniPlayerHelper.attachBackdropView(this, searchScroll, searchContent)
            searchContent.postDelayed({ MiniPlayerHelper.refreshBackdrop(this) }, 350L)
        }

        OverScrollDecoratorHelper.setUpOverScroll(binding!!.hscrollview)
        binding!!.recyclerView.layoutManager = LinearLayoutManager(this)
        binding!!.recyclerView.setHasFixedSize(false)
        binding!!.recyclerView.setItemViewCacheSize(20)

        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        binding!!.categoriesRecyclerView.layoutManager = GridLayoutManager(this, if (isLandscape) 3 else 2)
        binding!!.categoriesRecyclerView.adapter = MusicCategoryAdapter(MusicCategories.all) { category ->
            openCategory(category)
        }

        // Show history when field is focused and empty
        binding!!.edittext.setOnFocusChangeListener { _, hasFocus ->
            val b = binding ?: return@setOnFocusChangeListener
            if (hasFocus && b.edittext.text.isNullOrEmpty()) {
                showHistoryPanel()
            } else if (!hasFocus) {
                hideHistoryPanel()
            }
        }

        // Clear all history
        binding!!.clearHistoryBtn?.setOnClickListener {
            clearHistory()
            hideHistoryPanel()
        }

        binding!!.chipGroup.setOnCheckedStateChangeListener { _: ChipGroup?, checkedIds: MutableList<Int?>? ->
            Log.i("SearchActivity", "checkedIds: $checkedIds")
            if (currentQuery.isBlank()) return@setOnCheckedStateChangeListener
            val checkedChipId = binding?.chipGroup?.checkedChipId ?: return@setOnCheckedStateChangeListener
            val hasData = when (checkedChipId) {
                R.id.chip_all -> globalSearch != null
                R.id.chip_song -> songSearch != null
                R.id.chip_albums -> albumsSearch != null
                R.id.chip_playlists -> playlistsSearch != null
                R.id.chip_artists -> artistsSearch != null
                else -> false
            }
            if (hasData) {
                refreshData()
            } else {
                showSearchResults()
                showShimmerData()
                fetchForCurrentChip(currentQuery, checkedChipId)
            }
        }

        binding!!.edittext.setOnEditorActionListener { textView: TextView?, _: Int, _: KeyEvent? ->
            val q = textView?.text?.toString()?.trim().orEmpty()
            if (q.isNotEmpty()) {
                addToHistory(q)
                showData(q)
            }
            Log.i(TAG, "onCreate: $q")
            binding?.edittext?.let { et ->
                et.clearFocus()
                hideKeyboard(et)
            }
            true
        }

        // Show/hide clear icon, history panel, and categories based on text input
        binding!!.edittext.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable) {
                if (suppressTextWatcher) return
                val b = binding ?: return
                if (s.toString().isEmpty()) {
                    b.clearIcon.visibility = View.GONE
                    showHistoryPanel()
                    showBrowseCategories()
                } else {
                    b.clearIcon.visibility = View.VISIBLE
                    hideHistoryPanel()
                }

                searchRunnable?.let { searchHandler.removeCallbacks(it) }
                val runnable = Runnable {
                    if (isFinishing || isDestroyed || binding == null) return@Runnable
                    val query = s.toString().trim()
                    if (query.isNotEmpty()) {
                        showData(query)
                    } else {
                        currentQuery = ""
                        searchAdapter?.updateData(mutableListOf())
                        showBrowseCategories()
                    }
                }
                searchRunnable = runnable
                searchHandler.postDelayed(runnable, 300)
            }

            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        })

        // Clear input when clear icon is clicked
        binding!!.clearIcon.setOnClickListener {
            binding?.edittext?.setText("")
        }

        // Show history and categories immediately if the field opens empty
        if (binding?.edittext?.text.isNullOrEmpty()) {
            showHistoryPanel()
            showBrowseCategories()
        }
    }

    private fun hideKeyboard(view: View) {
        val inputMethodManager = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager?
        inputMethodManager?.hideSoftInputFromWindow(view.windowToken, 0)
    }

    private fun showData(query: String) {
        currentQuery = query
        globalSearch = null
        songSearch = null
        albumsSearch = null
        playlistsSearch = null
        artistsSearch = null
        showSearchResults()
        showShimmerData()

        if ((query.startsWith("http", ignoreCase = true) || query.startsWith("www", ignoreCase = true)) &&
            (query.contains("jiosaavn.com", ignoreCase = true) || query.contains("saavn.me", ignoreCase = true))
        ) {
            val fixedUrl = if (query.startsWith("http", ignoreCase = true)) query else "https://$query"
            try {
                val intent = Intent(Intent.ACTION_VIEW, fixedUrl.toUri()).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }
                startActivity(intent)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to open URL: $fixedUrl", e)
                Toast.makeText(this, "Unable to open link", Toast.LENGTH_SHORT).show()
            }
            return
        }

        val checkedChipId = binding?.chipGroup?.checkedChipId ?: R.id.chip_all
        fetchForCurrentChip(query, checkedChipId)
    }

    private fun fetchForCurrentChip(query: String, checkedChipId: Int) {
        val apiManager = ApiManager(this)
        val sharedPreferenceManager = SharedPreferenceManager.getInstance(this@SearchActivity)

        when (checkedChipId) {
            R.id.chip_all -> {
                apiManager.globalSearch(query, object : RequestNetwork.RequestListener {
                    override fun onResponse(
                        tag: String?,
                        response: String?,
                        responseHeaders: HashMap<String?, Any?>?
                    ) {
                        if (isFinishing || isDestroyed || binding == null || query != currentQuery) return
                        lifecycleScope.launch(Dispatchers.IO) {
                            val parsed = try { Gson().fromJson(response, GlobalSearch::class.java) } catch (e: Exception) { null }
                            withContext(Dispatchers.Main) {
                                if (isFinishing || isDestroyed || binding == null || query != currentQuery) return@withContext
                                globalSearch = parsed
                                if (globalSearch?.success == true) {
                                    sharedPreferenceManager.setSearchResultCache(query, globalSearch)
                                }
                                refreshData()
                            }
                        }
                    }

                    override fun onErrorResponse(tag: String?, message: String?) {
                        if (isFinishing || isDestroyed || binding == null || query != currentQuery) return
                        lifecycleScope.launch(Dispatchers.IO) {
                            val resultOffline = sharedPreferenceManager.getSearchResult(query)
                            withContext(Dispatchers.Main) {
                                if (isFinishing || isDestroyed || binding == null || query != currentQuery) return@withContext
                                if (resultOffline != null) {
                                    globalSearch = resultOffline
                                } else {
                                    Toast.makeText(this@SearchActivity, message ?: "Search failed", Toast.LENGTH_SHORT).show()
                                }
                                refreshData()
                            }
                        }
                    }
                })
            }
            R.id.chip_song -> {
                apiManager.searchSongs(query, 1, 50, object : RequestNetwork.RequestListener {
                    override fun onResponse(
                        tag: String?,
                        response: String?,
                        responseHeaders: HashMap<String?, Any?>?
                    ) {
                        if (isFinishing || isDestroyed || binding == null || query != currentQuery) return
                        lifecycleScope.launch(Dispatchers.Default) {
                            val parsed = try { Gson().fromJson(response, SongSearch::class.java) } catch (_: Exception) { null }
                            val ranked = SearchResultRanker.rankSongs(parsed?.data?.results?.filterNotNull().orEmpty(), query)
                            withContext(Dispatchers.Main) {
                                if (isFinishing || isDestroyed || binding == null || query != currentQuery) return@withContext
                                songSearch = SongSearch(
                                    success = parsed?.success == true,
                                    data = SongSearch.Data(ranked.size, 0, ranked.toMutableList())
                                )
                                refreshData()
                            }
                        }
                    }

                    override fun onErrorResponse(tag: String?, message: String?) {
                        if (isFinishing || isDestroyed || binding == null || query != currentQuery) return
                        refreshData()
                        Toast.makeText(this@SearchActivity, message ?: "Failed to search songs", Toast.LENGTH_SHORT).show()
                    }
                })
            }
            R.id.chip_albums -> {
                apiManager.searchAlbums(query, 1, 50, object : RequestNetwork.RequestListener {
                    override fun onResponse(
                        tag: String?,
                        response: String?,
                        responseHeaders: HashMap<String?, Any?>?
                    ) {
                        if (isFinishing || isDestroyed || binding == null || query != currentQuery) return
                        lifecycleScope.launch(Dispatchers.IO) {
                            val parsed = try { Gson().fromJson(response, AlbumsSearch::class.java) } catch (e: Exception) { null }
                            withContext(Dispatchers.Main) {
                                if (isFinishing || isDestroyed || binding == null || query != currentQuery) return@withContext
                                albumsSearch = parsed
                                refreshData()
                            }
                        }
                    }

                    override fun onErrorResponse(tag: String?, message: String?) {
                        if (isFinishing || isDestroyed || binding == null || query != currentQuery) return
                        refreshData()
                        Toast.makeText(this@SearchActivity, message ?: "Failed to search albums", Toast.LENGTH_SHORT).show()
                    }
                })
            }
            R.id.chip_playlists -> {
                apiManager.searchPlaylists(query, 1, 50, object : RequestNetwork.RequestListener {
                    override fun onResponse(
                        tag: String?,
                        response: String?,
                        responseHeaders: HashMap<String?, Any?>?
                    ) {
                        if (isFinishing || isDestroyed || binding == null || query != currentQuery) return
                        lifecycleScope.launch(Dispatchers.IO) {
                            val parsed = try { Gson().fromJson(response, PlaylistsSearch::class.java) } catch (e: Exception) { null }
                            withContext(Dispatchers.Main) {
                                if (isFinishing || isDestroyed || binding == null || query != currentQuery) return@withContext
                                playlistsSearch = parsed
                                refreshData()
                            }
                        }
                    }

                    override fun onErrorResponse(tag: String?, message: String?) {
                        if (isFinishing || isDestroyed || binding == null || query != currentQuery) return
                        refreshData()
                        Toast.makeText(this@SearchActivity, message ?: "Failed to search playlists", Toast.LENGTH_SHORT).show()
                    }
                })
            }
            R.id.chip_artists -> {
                apiManager.searchArtists(query, 1, 50, object : RequestNetwork.RequestListener {
                    override fun onResponse(
                        tag: String?,
                        response: String?,
                        responseHeaders: HashMap<String?, Any?>?
                    ) {
                        if (isFinishing || isDestroyed || binding == null || query != currentQuery) return
                        lifecycleScope.launch(Dispatchers.IO) {
                            val parsed = try { Gson().fromJson(response, ArtistsSearch::class.java) } catch (e: Exception) { null }
                            withContext(Dispatchers.Main) {
                                if (isFinishing || isDestroyed || binding == null || query != currentQuery) return@withContext
                                artistsSearch = parsed
                                refreshData()
                            }
                        }
                    }

                    override fun onErrorResponse(tag: String?, message: String?) {
                        if (isFinishing || isDestroyed || binding == null || query != currentQuery) return
                        refreshData()
                        Toast.makeText(this@SearchActivity, message ?: "Failed to search artists", Toast.LENGTH_SHORT).show()
                    }
                })
            }
        }
    }

    private fun refreshData() {
        val checkedChipId = binding?.chipGroup?.checkedChipId ?: R.id.chip_all
        val q = currentQuery
        val globalSnapshot = globalSearch
        val songSnapshot = songSearch
        val albumSnapshot = albumsSearch
        val playlistSnapshot = playlistsSearch
        val artistSnapshot = artistsSearch
        lifecycleScope.launch(Dispatchers.Default) {
            val data: MutableList<SearchListItem?> = ArrayList()
            if (checkedChipId == R.id.chip_all) {
                globalSnapshot?.data?.topQuery?.results?.forEach { item: TopQuery.Results? ->
                    if (item == null) return@forEach
                    val itemType = runCatching {
                        SearchListItem.Type.valueOf(item.type?.uppercase(Locale.ROOT).orEmpty())
                    }.getOrNull() ?: return@forEach

                    val images = item.image
                    val imageUrl = if (!images.isNullOrEmpty()) images[images.size - 1]?.url ?: "" else ""

                    data.add(
                        SearchListItem(
                            item.id,
                            item.title(),
                            item.description(),
                            imageUrl,
                            itemType
                        )
                    )
                }
                addSongsData(data, songSnapshot, globalSnapshot)
                addAlbumsData(data, albumSnapshot, globalSnapshot)
                addPlaylistsData(data, playlistSnapshot, globalSnapshot)
                addArtistsData(data, artistSnapshot, globalSnapshot)
            } else if (checkedChipId == R.id.chip_song) {
                addSongsData(data, songSnapshot, globalSnapshot)
            } else if (checkedChipId == R.id.chip_albums) {
                addAlbumsData(data, albumSnapshot, globalSnapshot)
            } else if (checkedChipId == R.id.chip_playlists) {
                addPlaylistsData(data, playlistSnapshot, globalSnapshot)
            } else if (checkedChipId == R.id.chip_artists) {
                addArtistsData(data, artistSnapshot, globalSnapshot)
            }

            val uniqueData = SongTextUtils.deduplicate(
                items = data.filterNotNull(),
                idOf = { it.id },
                titleOf = { it.title.orEmpty() },
                artistOf = { it.subtitle.orEmpty() }
            ).toMutableList()

            withContext(Dispatchers.Main) {
                if (isFinishing || isDestroyed || binding == null || q != currentQuery) return@withContext
                if (searchAdapter == null || binding?.recyclerView?.adapter == null) {
                    searchAdapter = ActivitySearchListItemAdapter(uniqueData)
                    binding?.recyclerView?.adapter = searchAdapter
                } else {
                    searchAdapter?.updateData(uniqueData)
                }
                if (uniqueData.isEmpty()) {
                    showEmptyState(q)
                } else {
                    hideEmptyState()
                    binding?.categoriesContainer?.visibility = View.GONE
                    binding?.recyclerView?.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun addSongsData(
        data: MutableList<SearchListItem?>,
        songSnapshot: SongSearch?,
        globalSnapshot: GlobalSearch?
    ) {
        val songList = songSnapshot?.data?.results
        if (!songList.isNullOrEmpty()) {
            songList.forEach { item ->
                if (item == null) return@forEach
                val images = item.image
                val imageUrl = if (!images.isNullOrEmpty()) images[images.size - 1]?.url ?: "" else ""
                val desc = item.album?.name()
                    ?: item.artists?.primary?.firstOrNull()?.name()
                    ?: item.year
                    ?: ""
                data.add(
                    SearchListItem(
                        item.id,
                        item.name(),
                        desc,
                        imageUrl,
                        SearchListItem.Type.SONG
                    )
                )
            }
        } else {
            globalSnapshot?.data?.songs?.results?.forEach { item: GlobalSearch.Data.Songs.Results? ->
                if (item == null) return@forEach
                val images = item.image
                val imageUrl = if (!images.isNullOrEmpty()) images[images.size - 1]?.url ?: "" else ""
                data.add(
                    SearchListItem(
                        item.id,
                        item.title(),
                        item.description(),
                        imageUrl,
                        SearchListItem.Type.SONG
                    )
                )
            }
        }
    }

    private fun addAlbumsData(
        data: MutableList<SearchListItem?>,
        albumSnapshot: AlbumsSearch?,
        globalSnapshot: GlobalSearch?
    ) {
        val albumList = albumSnapshot?.data?.results
        if (!albumList.isNullOrEmpty()) {
            albumList.forEach { item ->
                if (item == null) return@forEach
                val images = item.image
                val imageUrl = if (!images.isNullOrEmpty()) images[images.size - 1]?.url ?: "" else ""
                data.add(
                    SearchListItem(
                        item.id,
                        item.name(),
                        item.description(),
                        imageUrl,
                        SearchListItem.Type.ALBUM
                    )
                )
            }
        } else {
            globalSnapshot?.data?.albums?.results?.forEach { item: GlobalSearch.Data.Albums.Results? ->
                if (item == null) return@forEach
                val images = item.image
                val imageUrl = if (!images.isNullOrEmpty()) images[images.size - 1]?.url ?: "" else ""
                data.add(
                    SearchListItem(
                        item.id,
                        item.title(),
                        item.description(),
                        imageUrl,
                        SearchListItem.Type.ALBUM
                    )
                )
            }
        }
    }

    private fun addPlaylistsData(
        data: MutableList<SearchListItem?>,
        playlistSnapshot: PlaylistsSearch?,
        globalSnapshot: GlobalSearch?
    ) {
        val playlistList = playlistSnapshot?.data?.results
        if (!playlistList.isNullOrEmpty()) {
            playlistList.forEach { item ->
                if (item == null) return@forEach
                val images = item.image
                val imageUrl = if (!images.isNullOrEmpty()) images[images.size - 1]?.url ?: "" else ""
                val songCountStr = if (item.songCount > 0) "${item.songCount} Songs" else item.language ?: ""
                data.add(
                    SearchListItem(
                        item.id,
                        item.name(),
                        songCountStr,
                        imageUrl,
                        SearchListItem.Type.PLAYLIST
                    )
                )
            }
        } else {
            globalSnapshot?.data?.playlists?.results?.forEach { item: GlobalSearch.Data.Playlists.Results? ->
                if (item == null) return@forEach
                val images = item.image
                val imageUrl = if (!images.isNullOrEmpty()) images[images.size - 1]?.url ?: "" else ""
                data.add(
                    SearchListItem(
                        item.id,
                        item.title(),
                        item.description(),
                        imageUrl,
                        SearchListItem.Type.PLAYLIST
                    )
                )
            }
        }
    }

    private fun addArtistsData(
        data: MutableList<SearchListItem?>,
        artistSnapshot: ArtistsSearch?,
        globalSnapshot: GlobalSearch?
    ) {
        val artistList = artistSnapshot?.data?.results
        if (!artistList.isNullOrEmpty()) {
            artistList.forEach { item ->
                if (item == null) return@forEach
                val images = item.image
                val imageUrl = if (!images.isNullOrEmpty()) images[images.size - 1]?.url ?: "" else ""
                data.add(
                    SearchListItem(
                        item.id,
                        item.name(),
                        item.role ?: "Artist",
                        imageUrl,
                        SearchListItem.Type.ARTIST
                    )
                )
            }
        } else {
            globalSnapshot?.data?.artists?.results?.forEach { item: GlobalSearch.Data.Artists.Results? ->
                if (item == null) return@forEach
                val images = item.image
                val imageUrl = if (!images.isNullOrEmpty()) images[images.size - 1]?.url ?: "" else ""
                data.add(
                    SearchListItem(
                        item.id,
                        item.title(),
                        item.description(),
                        imageUrl,
                        SearchListItem.Type.ARTIST
                    )
                )
            }
        }
    }

    private fun showShimmerData() {
        hideEmptyState()
        binding?.recyclerView?.visibility = View.VISIBLE
        val shimmerList = List(10) {
            SearchListItem("<shimmer>", "", "", "", SearchListItem.Type.SONG)
        }.toMutableList()

        if (searchAdapter == null || binding?.recyclerView?.adapter == null) {
            searchAdapter = ActivitySearchListItemAdapter(shimmerList)
            binding?.recyclerView?.adapter = searchAdapter
        } else {
            searchAdapter?.updateData(shimmerList)
        }
    }

    override fun onResume() {
        super.onResume()
        MiniPlayerHelper.onActivityResume(this)
        MiniPlayerHelper.refreshBackdrop(this)
    }

    override fun onPause() {
        super.onPause()
        searchRunnable?.let { searchHandler.removeCallbacks(it) }
        binding?.edittext?.let { et ->
            et.clearFocus()
            hideKeyboard(et)
        }
        MiniPlayerHelper.onActivityPause(this)
    }

    override fun onDestroy() {
        searchRunnable?.let { searchHandler.removeCallbacks(it) }
        searchHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
        binding = null
    }

    fun backPress(view: View?) {
        finish()
    }
}
