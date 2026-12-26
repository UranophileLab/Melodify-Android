package dev.melodify.uranophilelab.activities

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.gson.Gson
import dev.melodify.uranophilelab.R
import dev.melodify.uranophilelab.adapters.ActivitySearchListItemAdapter
import dev.melodify.uranophilelab.adapters.SearchCategoryAdapter
import dev.melodify.uranophilelab.databinding.ActivitySearchBinding
import dev.melodify.uranophilelab.model.SearchListItem
import dev.melodify.uranophilelab.network.ApiManager
import dev.melodify.uranophilelab.network.utility.RequestNetwork
import dev.melodify.uranophilelab.records.AlbumsSearch
import dev.melodify.uranophilelab.records.ArtistsSearch
import dev.melodify.uranophilelab.records.GlobalSearch
import dev.melodify.uranophilelab.records.GlobalSearch.Data.TopQuery
import dev.melodify.uranophilelab.records.PlaylistsSearch
import dev.melodify.uranophilelab.records.SongResponse
import dev.melodify.uranophilelab.records.SongSearch
import dev.melodify.uranophilelab.utils.HomeFeedAlgorithm
import dev.melodify.uranophilelab.utils.MiniPlayerHelper
import dev.melodify.uranophilelab.utils.MoodCategoryCurator
import dev.melodify.uranophilelab.utils.MoodGenre
import dev.melodify.uranophilelab.utils.SearchRanking
import dev.melodify.uranophilelab.utils.SharedPreferenceManager
import dev.melodify.uranophilelab.utils.TrackNormalizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.everything.android.ui.overscroll.OverScrollDecoratorHelper
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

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
    private var suppressTextWatcher = false

    // ── Search history ────────────────────────────────────────────────────────
    private val HISTORY_PREFS = "search_history"
    private val HISTORY_KEY = "queries"
    private val MAX_HISTORY = 8

    private fun loadHistory(): ArrayDeque<String> {
        val prefs = getSharedPreferences(HISTORY_PREFS, Context.MODE_PRIVATE)
        val set = prefs.getStringSet(HISTORY_KEY, emptySet()) ?: emptySet()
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
        history.remove(query)
        history.addFirst(query)
        while (history.size > MAX_HISTORY) history.removeLast()
        saveHistory(history)
    }

    private fun clearHistory() {
        saveHistory(ArrayDeque())
    }

    private fun refreshHistoryPanel() {
        val history = loadHistory()
        val chipGroup = binding?.historyChipGroup
        val container = binding?.searchHistoryContainer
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
                setQueryTextSilently(query)
                hideHistoryPanel()
                showData(query)
            }
            chipGroup?.addView(chip)
        }
        val isEmpty = binding?.edittext?.text.isNullOrEmpty()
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
    }

    private fun showSearchResultsView() {
        binding?.categoriesContainer?.visibility = View.GONE
        binding?.recyclerView?.visibility = View.VISIBLE
    }

    private fun setQueryTextSilently(query: String) {
        suppressTextWatcher = true
        binding?.edittext?.setText(query)
        binding?.edittext?.setSelection(query.length)
        binding?.clearIcon?.visibility = if (query.isEmpty()) View.GONE else View.VISIBLE
        suppressTextWatcher = false
    }
    // ─────────────────────────────────────────────────────────────────────────

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySearchBinding.inflate(layoutInflater)
        setContentView(binding!!.getRoot())
        MiniPlayerHelper.initMiniPlayer(this)

        OverScrollDecoratorHelper.setUpOverScroll(binding!!.hscrollview)
        binding!!.recyclerView.layoutManager = LinearLayoutManager(this)
        binding!!.recyclerView.setHasFixedSize(true)
        binding!!.recyclerView.setItemViewCacheSize(20)

        // Curated Browse Categories grid (Obsidian-Music MoodCategoryCurator)
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        binding!!.categoriesRecyclerView?.layoutManager = GridLayoutManager(this, if (isLandscape) 3 else 2)
        binding!!.categoriesRecyclerView?.adapter = SearchCategoryAdapter(MoodCategoryCurator.defaultCategories) { category ->
            onCategorySelected(category)
        }

        binding!!.edittext.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus && binding!!.edittext.text.isNullOrEmpty()) {
                showHistoryPanel()
            } else if (!hasFocus) {
                hideHistoryPanel()
            }
        }

        binding!!.clearHistoryBtn?.setOnClickListener {
            clearHistory()
            hideHistoryPanel()
        }

        binding!!.chipGroup.setOnCheckedStateChangeListener { _: ChipGroup?, checkedIds: MutableList<Int?>? ->
            Log.i("SearchActivity", "checkedIds: $checkedIds")
            if (currentQuery.isBlank()) return@setOnCheckedStateChangeListener
            val checkedChipId = binding!!.chipGroup.checkedChipId
            when (checkedChipId) {
                R.id.chip_all -> if (globalSearch != null) refreshData() else fetchForCurrentChip(currentQuery, checkedChipId)
                R.id.chip_song -> if (songSearch != null) refreshData() else fetchForCurrentChip(currentQuery, checkedChipId)
                R.id.chip_albums -> if (albumsSearch != null) refreshData() else fetchForCurrentChip(currentQuery, checkedChipId)
                R.id.chip_playlists -> if (playlistsSearch != null) refreshData() else fetchForCurrentChip(currentQuery, checkedChipId)
                R.id.chip_artists -> if (artistsSearch != null) refreshData() else fetchForCurrentChip(currentQuery, checkedChipId)
            }
        }

        binding!!.edittext.setOnEditorActionListener { textView: TextView?, _: Int, _: KeyEvent? ->
            val q = textView!!.text.toString().trim()
            if (q.isNotEmpty()) {
                addToHistory(q)
                showData(q)
            }
            binding!!.edittext.clearFocus()
            hideKeyboard(binding!!.edittext)
            true
        }

        binding!!.edittext.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable) {
                if (suppressTextWatcher) return
                if (s.toString().isEmpty()) {
                    binding!!.clearIcon.visibility = View.GONE
                    showHistoryPanel()
                    showBrowseCategories()
                } else {
                    binding!!.clearIcon.visibility = View.VISIBLE
                    hideHistoryPanel()
                }

                searchRunnable?.let { searchHandler.removeCallbacks(it) }
                searchRunnable = Runnable {
                    val query = s.toString().trim()
                    if (query.isNotEmpty()) {
                        showData(query)
                    } else {
                        currentQuery = ""
                        searchAdapter?.updateData(mutableListOf())
                        showBrowseCategories()
                    }
                }
                searchHandler.postDelayed(searchRunnable!!, 300)
            }

            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        })

        binding!!.clearIcon.setOnClickListener {
            binding!!.edittext.setText("")
            showBrowseCategories()
        }

        val initialCategoryTitle = intent.getStringExtra(EXTRA_CATEGORY_TITLE)?.trim()
        val initialCategoryId = intent.getStringExtra(EXTRA_CATEGORY_ID).orEmpty()
        if (!initialCategoryTitle.isNullOrEmpty()) {
            val matchedCategory = MoodCategoryCurator.defaultCategories.firstOrNull {
                it.title.equals(initialCategoryTitle, ignoreCase = true) ||
                    (initialCategoryId.isNotEmpty() && it.browseId == initialCategoryId)
            } ?: MoodGenre(initialCategoryTitle, initialCategoryId)
            binding!!.edittext.clearFocus()
            onCategorySelected(matchedCategory)
        } else {
            binding!!.edittext.requestFocus()
            if (binding!!.edittext.text.isNullOrEmpty()) {
                showHistoryPanel()
                showBrowseCategories()
            }
        }
    }

    /**
     * Port of Obsidian-Music's CategoryViewModel.loadCategory() algorithm:
     * 1. Expands the category into multiple targeted queries via MoodCategoryCurator.buildCategoryQueries().
     * 2. Fetches all queries concurrently.
     * 3. Filters out podcasts/episodes/audiobooks/nursery/kids/junk via MoodCategoryCurator.isMusicTrack().
     * 4. Deduplicates by ID and normalized track key.
     * 5. Ranks results via SearchRanking.rankSongs() and diversifies via HomeFeedAlgorithm.selectDiverse().
     * 6. Falls back to "$name songs" if no music tracks matched.
     */
    private fun onCategorySelected(category: MoodGenre) {
        val curated = MoodCategoryCurator.curate(category)
        val cleanName = category.title.trim()
        searchRunnable?.let { searchHandler.removeCallbacks(it) }
        setQueryTextSilently(curated.title)
        binding?.edittext?.clearFocus()
        binding?.edittext?.let(::hideKeyboard)
        hideHistoryPanel()
        addToHistory(curated.title)

        currentQuery = curated.title
        globalSearch = null
        songSearch = null
        albumsSearch = null
        playlistsSearch = null
        artistsSearch = null
        showSearchResultsView()
        showShimmerData()

        val activeQueryKey = currentQuery
        val queries = MoodCategoryCurator.buildCategoryQueries(cleanName)
        val apiManager = ApiManager(this)
        val resultsPerQuery = Array<List<SongResponse.Song>>(queries.size) { emptyList() }
        val remaining = AtomicInteger(queries.size)

        fun finishCategoryLoad() {
            if (isFinishing || isDestroyed || binding == null || activeQueryKey != currentQuery) return
            lifecycleScope.launch(Dispatchers.Default) {
                val interleaved = HomeFeedAlgorithm.interleave(resultsPerQuery.toList())
                val validMusic = interleaved
                    .filter { MoodCategoryCurator.isMusicTrack(it) }
                val deduped = HomeFeedAlgorithm.deduplicateByTrackKey(
                    items = validMusic,
                    idOf = { it.id },
                    titleOf = { it.name() },
                    artistOf = { it.artists?.primary?.firstOrNull()?.name().orEmpty() }
                )
                val ranked = SearchRanking.rankSongs(deduped, cleanName)
                val diverse = HomeFeedAlgorithm.selectDiverse(
                    candidates = ranked,
                    artistOf = { it.artists?.primary?.firstOrNull()?.name().orEmpty() },
                    maxCount = 50,
                    maxPerArtist = 3
                )

                withContext(Dispatchers.Main) {
                    if (isFinishing || isDestroyed || binding == null || activeQueryKey != currentQuery) return@withContext
                    if (diverse.isNotEmpty()) {
                        songSearch = SongSearch(
                            success = true,
                            data = SongSearch.Data(total = diverse.size, start = 0, results = diverse.toMutableList())
                        )
                        val items = diverse.map(::songToSearchListItem).toMutableList()
                        updateSearchAdapter(items)
                    } else {
                        // CategoryViewModel fallback query
                        fetchCategoryFallback(apiManager, cleanName, activeQueryKey)
                    }
                }
            }
        }

        queries.forEachIndexed { idx, q ->
            apiManager.searchSongs(q, 1, 25, object : RequestNetwork.RequestListener {
                override fun onResponse(tag: String?, response: String?, responseHeaders: HashMap<String?, Any?>?) {
                    try {
                        val parsed = Gson().fromJson(response, SongSearch::class.java)
                        if (parsed?.success == true) {
                            resultsPerQuery[idx] = parsed.data?.results?.filterNotNull().orEmpty()
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Category query '$q' parse failed: ${e.message}")
                    } finally {
                        if (remaining.decrementAndGet() == 0) finishCategoryLoad()
                    }
                }

                override fun onErrorResponse(tag: String?, message: String?) {
                    if (remaining.decrementAndGet() == 0) finishCategoryLoad()
                }
            })
        }
    }

    private fun fetchCategoryFallback(apiManager: ApiManager, cleanName: String, activeQueryKey: String) {
        apiManager.searchSongs("$cleanName songs", 1, 40, object : RequestNetwork.RequestListener {
            override fun onResponse(tag: String?, response: String?, responseHeaders: HashMap<String?, Any?>?) {
                if (isFinishing || isDestroyed || binding == null || activeQueryKey != currentQuery) return
                lifecycleScope.launch(Dispatchers.Default) {
                    val parsed = try { Gson().fromJson(response, SongSearch::class.java) } catch (_: Exception) { null }
                    val valid = parsed?.data?.results?.filterNotNull()
                        .orEmpty()
                        .filter { MoodCategoryCurator.isMusicTrack(it) }
                    val deduped = HomeFeedAlgorithm.deduplicateByTrackKey(
                        items = valid,
                        idOf = { it.id },
                        titleOf = { it.name() },
                        artistOf = { it.artists?.primary?.firstOrNull()?.name().orEmpty() }
                    )
                    val ranked = SearchRanking.rankSongs(deduped, cleanName)
                    withContext(Dispatchers.Main) {
                        if (isFinishing || isDestroyed || binding == null || activeQueryKey != currentQuery) return@withContext
                        songSearch = SongSearch(
                            success = ranked.isNotEmpty(),
                            data = SongSearch.Data(total = ranked.size, start = 0, results = ranked.toMutableList())
                        )
                        updateSearchAdapter(ranked.map(::songToSearchListItem).toMutableList())
                        if (ranked.isEmpty()) {
                            Toast.makeText(this@SearchActivity, "No tracks found for $cleanName", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }

            override fun onErrorResponse(tag: String?, message: String?) {
                if (isFinishing || isDestroyed || binding == null || activeQueryKey != currentQuery) return
                updateSearchAdapter(mutableListOf())
                Toast.makeText(this@SearchActivity, message ?: "Failed to load $cleanName", Toast.LENGTH_SHORT).show()
            }
        })
    }

    private fun songToSearchListItem(item: SongResponse.Song): SearchListItem {
        val images = item.image
        val imageUrl = if (!images.isNullOrEmpty()) images[images.size - 1]?.url ?: "" else ""
        val artist = item.artists?.primary?.firstOrNull()?.name().orEmpty()
        val album = item.album?.name().orEmpty()
        val desc = when {
            artist.isNotBlank() && album.isNotBlank() && !album.equals(item.name(), ignoreCase = true) -> "$artist • $album"
            artist.isNotBlank() -> artist
            album.isNotBlank() -> album
            else -> item.year.orEmpty()
        }
        return SearchListItem(item.id, item.name(), desc, imageUrl, SearchListItem.Type.SONG)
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
        showSearchResultsView()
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
                val pending = AtomicInteger(2)

                fun finalizeAll() {
                    if (isFinishing || isDestroyed || binding == null || query != currentQuery) return
                    val baseSongs = songSearch?.data?.results?.filterNotNull().orEmpty()
                    val rankables = baseSongs.map(SearchRanking::fromSong)
                    val intent = SearchRanking.analyzeQuery(query)
                    if (SearchRanking.needsBroadSupplement(rankables, query) &&
                        intent.coreQuery.isNotBlank() &&
                        !intent.coreQuery.equals(query, ignoreCase = true)
                    ) {
                        apiManager.searchSongs(intent.coreQuery, 1, 30, object : RequestNetwork.RequestListener {
                            override fun onResponse(tag: String?, response: String?, responseHeaders: HashMap<String?, Any?>?) {
                                if (isFinishing || isDestroyed || binding == null || query != currentQuery) return
                                lifecycleScope.launch(Dispatchers.Default) {
                                    val supp = try { Gson().fromJson(response, SongSearch::class.java)?.data?.results?.filterNotNull().orEmpty() } catch (_: Exception) { emptyList() }
                                    val merged = SearchRanking.rankSongs(baseSongs + supp, query)
                                    withContext(Dispatchers.Main) {
                                        if (isFinishing || isDestroyed || binding == null || query != currentQuery) return@withContext
                                        songSearch = SongSearch(true, SongSearch.Data(merged.size, 0, merged.toMutableList()))
                                        refreshData()
                                    }
                                }
                            }

                            override fun onErrorResponse(tag: String?, message: String?) {
                                if (isFinishing || isDestroyed || binding == null || query != currentQuery) return
                                refreshData()
                            }
                        })
                    } else {
                        refreshData()
                    }
                }

                apiManager.globalSearch(query, object : RequestNetwork.RequestListener {
                    override fun onResponse(
                        tag: String?,
                        response: String?,
                        responseHeaders: HashMap<String?, Any?>?
                    ) {
                        if (isFinishing || isDestroyed || binding == null || query != currentQuery) return
                        lifecycleScope.launch(Dispatchers.IO) {
                            val parsed = try { Gson().fromJson(response, GlobalSearch::class.java) } catch (_: Exception) { null }
                            withContext(Dispatchers.Main) {
                                if (isFinishing || isDestroyed || binding == null || query != currentQuery) return@withContext
                                globalSearch = parsed
                                if (globalSearch?.success == true) {
                                    sharedPreferenceManager.setSearchResultCache(query, globalSearch)
                                }
                                if (pending.decrementAndGet() == 0) finalizeAll()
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
                                if (pending.decrementAndGet() == 0) finalizeAll()
                            }
                        }
                    }
                })

                // Parallel ranked song search (Obsidian RankedSongSearch pipeline)
                apiManager.searchSongs(query, 1, 30, object : RequestNetwork.RequestListener {
                    override fun onResponse(
                        tag: String?,
                        response: String?,
                        responseHeaders: HashMap<String?, Any?>?
                    ) {
                        if (isFinishing || isDestroyed || binding == null || query != currentQuery) return
                        lifecycleScope.launch(Dispatchers.Default) {
                            val parsed = try { Gson().fromJson(response, SongSearch::class.java) } catch (_: Exception) { null }
                            val ranked = SearchRanking.rankSongs(parsed?.data?.results?.filterNotNull().orEmpty(), query)
                            withContext(Dispatchers.Main) {
                                if (isFinishing || isDestroyed || binding == null || query != currentQuery) return@withContext
                                songSearch = SongSearch(
                                    success = parsed?.success == true,
                                    data = SongSearch.Data(ranked.size, 0, ranked.toMutableList())
                                )
                                if (pending.decrementAndGet() == 0) finalizeAll()
                            }
                        }
                    }

                    override fun onErrorResponse(tag: String?, message: String?) {
                        if (isFinishing || isDestroyed || binding == null || query != currentQuery) return
                        if (pending.decrementAndGet() == 0) finalizeAll()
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
                            val baseSongs = parsed?.data?.results?.filterNotNull().orEmpty()
                            val intent = SearchRanking.analyzeQuery(query)
                            val rankables = baseSongs.map(SearchRanking::fromSong)
                            val needsSupp = SearchRanking.needsBroadSupplement(rankables, query) &&
                                intent.coreQuery.isNotBlank() &&
                                !intent.coreQuery.equals(query, ignoreCase = true)

                            if (needsSupp) {
                                withContext(Dispatchers.Main) {
                                    if (isFinishing || isDestroyed || binding == null || query != currentQuery) return@withContext
                                    apiManager.searchSongs(intent.coreQuery, 1, 30, object : RequestNetwork.RequestListener {
                                        override fun onResponse(t: String?, suppResp: String?, h: HashMap<String?, Any?>?) {
                                            if (isFinishing || isDestroyed || binding == null || query != currentQuery) return
                                            lifecycleScope.launch(Dispatchers.Default) {
                                                val suppSongs = try { Gson().fromJson(suppResp, SongSearch::class.java)?.data?.results?.filterNotNull().orEmpty() } catch (_: Exception) { emptyList() }
                                                val merged = SearchRanking.rankSongs(baseSongs + suppSongs, query)
                                                withContext(Dispatchers.Main) {
                                                    if (isFinishing || isDestroyed || binding == null || query != currentQuery) return@withContext
                                                    songSearch = SongSearch(true, SongSearch.Data(merged.size, 0, merged.toMutableList()))
                                                    refreshData()
                                                }
                                            }
                                        }

                                        override fun onErrorResponse(t: String?, m: String?) {
                                            if (isFinishing || isDestroyed || binding == null || query != currentQuery) return
                                            lifecycleScope.launch(Dispatchers.Default) {
                                                val ranked = SearchRanking.rankSongs(baseSongs, query)
                                                withContext(Dispatchers.Main) {
                                                    if (isFinishing || isDestroyed || binding == null || query != currentQuery) return@withContext
                                                    songSearch = SongSearch(true, SongSearch.Data(ranked.size, 0, ranked.toMutableList()))
                                                    refreshData()
                                                }
                                            }
                                        }
                                    })
                                }
                            } else {
                                val ranked = SearchRanking.rankSongs(baseSongs, query)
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
                            val parsed = try { Gson().fromJson(response, AlbumsSearch::class.java) } catch (_: Exception) { null }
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
                            val parsed = try { Gson().fromJson(response, PlaylistsSearch::class.java) } catch (_: Exception) { null }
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
                            val parsed = try { Gson().fromJson(response, ArtistsSearch::class.java) } catch (_: Exception) { null }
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
        lifecycleScope.launch(Dispatchers.Default) {
            val data: MutableList<SearchListItem?> = ArrayList()
            if (checkedChipId == R.id.chip_all) {
                globalSearch?.data?.topQuery?.results?.forEach { item: TopQuery.Results? ->
                    if (item == null) return@forEach
                    if (!(item.type == "song" || item.type == "album" || item.type == "playlist" || item.type == "artist")) return@forEach

                    val images = item.image
                    val imageUrl = if (!images.isNullOrEmpty()) images[images.size - 1]?.url ?: "" else ""

                    data.add(
                        SearchListItem(
                            item.id,
                            item.title(),
                            item.description(),
                            imageUrl,
                            SearchListItem.Type.valueOf(item.type.uppercase(Locale.getDefault()))
                        )
                    )
                }
                addSongsData(data)
                addAlbumsData(data)
                addPlaylistsData(data)
                addArtistsData(data)
            } else if (checkedChipId == R.id.chip_song) {
                addSongsData(data)
            } else if (checkedChipId == R.id.chip_albums) {
                addAlbumsData(data)
            } else if (checkedChipId == R.id.chip_playlists) {
                addPlaylistsData(data)
            } else if (checkedChipId == R.id.chip_artists) {
                addArtistsData(data)
            }

            val uniqueData = data.filterNotNull().distinctBy { it.id }.toMutableList()

            withContext(Dispatchers.Main) {
                if (isFinishing || isDestroyed || binding == null || q != currentQuery) return@withContext
                updateSearchAdapter(uniqueData)
            }
        }
    }

    private fun updateSearchAdapter(items: MutableList<SearchListItem>) {
        if (searchAdapter == null || binding?.recyclerView?.adapter == null) {
            searchAdapter = ActivitySearchListItemAdapter(items)
            binding?.recyclerView?.adapter = searchAdapter
        } else {
            searchAdapter?.updateData(items)
        }
    }

    private fun addSongsData(data: MutableList<SearchListItem?>) {
        val songList = songSearch?.data?.results
        if (!songList.isNullOrEmpty()) {
            songList.forEach { item ->
                if (item == null) return@forEach
                data.add(songToSearchListItem(item))
            }
        } else {
            val globalSongs = globalSearch?.data?.songs?.results?.filterNotNull().orEmpty()
            val rankables = globalSongs.map { gs ->
                val rawArtist = gs.primaryArtists().ifBlank { gs.singers() }
                val (cleanArtist, parsedViews) = TrackNormalizer.parseSubtitleArtistAndViews(rawArtist)
                SearchRanking.RankableSong(
                    id = gs.id.orEmpty(),
                    title = gs.title(),
                    artist = cleanArtist.ifBlank { rawArtist },
                    albumName = gs.album(),
                    imageUrl = gs.image?.lastOrNull()?.url.orEmpty(),
                    type = "song",
                    views = parsedViews
                )
            }
            val ranked = SearchRanking.rankResults(rankables, currentQuery)
            ranked.forEach { r ->
                data.add(
                    SearchListItem(
                        r.id,
                        r.title,
                        r.artist.ifBlank { r.albumName.orEmpty() },
                        r.imageUrl,
                        SearchListItem.Type.SONG
                    )
                )
            }
        }
    }

    private fun addAlbumsData(data: MutableList<SearchListItem?>) {
        val albumList = albumsSearch?.data?.results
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
            globalSearch?.data?.albums?.results?.forEach { item: GlobalSearch.Data.Albums.Results? ->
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

    private fun addPlaylistsData(data: MutableList<SearchListItem?>) {
        val playlistList = playlistsSearch?.data?.results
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
            globalSearch?.data?.playlists?.results?.forEach { item: GlobalSearch.Data.Playlists.Results? ->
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

    private fun addArtistsData(data: MutableList<SearchListItem?>) {
        val artistList = artistsSearch?.data?.results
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
            globalSearch?.data?.artists?.results?.forEach { item: GlobalSearch.Data.Artists.Results? ->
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
        val shimmerList = List(10) {
            SearchListItem("<shimmer>", "", "", "", SearchListItem.Type.SONG)
        }.toMutableList()
        updateSearchAdapter(shimmerList)
    }

    override fun onResume() {
        super.onResume()
        MiniPlayerHelper.onActivityResume(this)
    }

    override fun onPause() {
        super.onPause()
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

    companion object {
        const val EXTRA_CATEGORY_TITLE = "extra_category_title"
        const val EXTRA_CATEGORY_ID = "extra_category_id"
    }
}
