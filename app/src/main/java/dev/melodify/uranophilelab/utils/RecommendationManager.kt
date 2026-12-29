package dev.melodify.uranophilelab.utils

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.gson.Gson
import dev.melodify.uranophilelab.BaseApplicationClass
import dev.melodify.uranophilelab.model.AlbumItem
import dev.melodify.uranophilelab.network.ApiManager
import dev.melodify.uranophilelab.network.utility.RequestNetwork
import dev.melodify.uranophilelab.records.ArtistAllSongs
import dev.melodify.uranophilelab.records.SongResponse
import dev.melodify.uranophilelab.records.SongSearch
import java.util.Calendar
import java.util.Collections
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Multi-stage, privacy-first on-device recommendation engine for Melodify.
 *
 * Orchestrates:
 * - Parallel multi-source candidate generation (song suggestions, favorite/secondary seed
 *   suggestions, top affinity artist tracks, time-of-day mood & discovery searches).
 * - Persistent time-decayed taste profiling via [TasteProfileStore] and [TasteProfileEngine].
 * - Cross-source consensus scoring, derivative filtering, skip cooldowns, and MMR diversity
 *   re-ranking with artist spacing and controlled exploration slots.
 * - TTL caching for fast, low-bandwidth Home feed rendering.
 */
object RecommendationManager {
    private const val TAG = "RecommendationManager"
    private const val FANOUT_TIMEOUT_MS = 5500L
    private const val HOME_CACHE_TTL_MS = 5L * 60L * 1000L // 5 minutes
    private const val MAX_SESSION_CACHE_SIZE = 160

    private val mainHandler = Handler(Looper.getMainLooper())
    private val rankingExecutor = Executors.newSingleThreadExecutor()
    private val gson = Gson()

    // In-memory session deduplication cache (supplements persisted timestamped cooldowns)
    private val sessionRecommendedIds: MutableSet<String> = Collections.synchronizedSet(LinkedHashSet())

    private data class HomeCacheEntry(
        val key: String,
        val title: String,
        val subtitle: String,
        val items: List<AlbumItem>,
        val createdAtMs: Long
    )

    @Volatile
    private var cachedHomeFeed: HomeCacheEntry? = null

    /**
     * Thread-safe coordinator that waits for [totalTasks] parallel network requests
     * or completes cleanly once [timeoutMs] elapses so playback/UI never stall.
     */
    private class FanOutCollector(
        totalTasks: Int,
        timeoutMs: Long,
        private val onComplete: (List<CandidateBatch>) -> Unit
    ) {
        private val batches = Collections.synchronizedList(ArrayList<CandidateBatch>(totalTasks))
        private val remaining = AtomicInteger(totalTasks)
        private val completed = AtomicBoolean(false)

        private val timeoutRunnable = Runnable {
            finishIfReady(force = true)
        }

        init {
            if (totalTasks <= 0) {
                finishIfReady(force = true)
            } else {
                mainHandler.postDelayed(timeoutRunnable, timeoutMs)
            }
        }

        fun submit(batch: CandidateBatch?) {
            if (batch != null && batch.songs.isNotEmpty()) {
                batches.add(batch)
            }
            if (remaining.decrementAndGet() <= 0) {
                finishIfReady(force = false)
            }
        }

        private fun finishIfReady(force: Boolean) {
            if (!force && remaining.get() > 0) return
            if (completed.compareAndSet(false, true)) {
                mainHandler.removeCallbacks(timeoutRunnable)
                val snapshot = synchronized(batches) { ArrayList(batches) }
                onComplete(snapshot)
            }
        }
    }

    /**
     * Updates the persisted taste profile with metadata from a loaded/played song.
     */
    fun recordSongMetadata(song: SongResponse.Song) {
        TasteProfileStore.mutate { profile ->
            TasteProfileEngine.recordSongMetadata(profile, song)
        }
    }

    /**
     * Clears session-only recommendation cache.
     */
    fun clearSessionRecommendationCache() {
        synchronized(sessionRecommendedIds) {
            sessionRecommendedIds.clear()
        }
        invalidateHomeCache()
    }

    /**
     * Invalidates cached Home feed recommendations (e.g. after a like/unlike/playlist add).
     */
    fun invalidateHomeCache() {
        cachedHomeFeed = null
    }

    private fun rememberRecommended(ids: Collection<String>) {
        if (ids.isEmpty()) return
        synchronized(sessionRecommendedIds) {
            for (id in ids) {
                if (id.isNotBlank()) sessionRecommendedIds.add(id)
            }
            while (sessionRecommendedIds.size > MAX_SESSION_CACHE_SIZE) {
                val it = sessionRecommendedIds.iterator()
                if (it.hasNext()) {
                    it.next()
                    it.remove()
                } else {
                    break
                }
            }
        }
        TasteProfileStore.mutate { profile ->
            TasteProfileEngine.markRecommended(profile, ids)
        }
    }

    private fun buildExcludedIds(
        profile: TasteProfile,
        seedSongId: String? = null,
        mode: RecommendationMode = RecommendationMode.AUTOPLAY
    ): Set<String> {
        val nowMs = System.currentTimeMillis()
        val queueIds = MusicPlayerManager.trackQueue?.filterNotNull().orEmpty()
        val prefManager = BaseApplicationClass.sharedPreferenceManager
        val recentHistoryIds = prefManager?.songHistory?.mapNotNull { it.id }.orEmpty()
        val activeSongId = MusicPlayerManager.MUSIC_ID
            ?: MusicPlayerManager.CURRENT_TRACK?.data?.firstOrNull()?.id

        val excluded = TasteProfileEngine.buildExcludedIds(
            profile = profile,
            nowMs = nowMs,
            seedSongId = seedSongId,
            activeSongId = activeSongId,
            queueIds = queueIds,
            recentHistoryIds = recentHistoryIds,
            mode = mode
        ).toMutableSet()

        synchronized(sessionRecommendedIds) {
            excluded.addAll(sessionRecommendedIds)
        }
        return excluded
    }

    // ---------- Public Song / Autoplay Recommendation API ----------

    /**
     * Retrieves intelligent, non-repeating, MMR-diversified song recommendations for a seed song.
     */
    fun getRecommendationsForSong(
        context: Context,
        song: SongResponse.Song,
        limit: Int = 30,
        callback: (List<SongResponse.Song>) -> Unit
    ) {
        getScoredRecommendationsForSong(context, song, limit, RecommendationMode.AUTOPLAY) { scored ->
            callback(scored.map { it.song })
        }
    }

    /**
     * Same multi-source engine as [getRecommendationsForSong], returning full [ScoredCandidate]
     * metadata (score breakdown, consensus count, reason, exploration flag).
     */
    fun getScoredRecommendationsForSong(
        context: Context,
        song: SongResponse.Song,
        limit: Int = 30,
        mode: RecommendationMode = RecommendationMode.AUTOPLAY,
        callback: (List<ScoredCandidate>) -> Unit
    ) {
        val songId = song.id
        if (songId.isNullOrBlank()) {
            mainHandler.post { callback(emptyList()) }
            return
        }

        val appCtx = context.applicationContext
        val profile = TasteProfileStore.snapshot(appCtx)
        val nowMs = System.currentTimeMillis()
        val hourOfDay = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val apiManager = ApiManager(appCtx)

        // Ensure seed metadata is stored for entity linking
        TasteProfileStore.mutate(appCtx) { p ->
            TasteProfileEngine.recordSongMetadata(p, song, nowMs)
        }

        val secondarySeedId = TasteProfileEngine.buildAutoplaySecondarySeed(profile, song, nowMs)
        val primaryArtistObj = song.artists?.primary?.firstOrNull()
        val primaryArtistName = TasteProfileEngine.primaryArtistName(song)
        val artistKey = SongTextUtils.normalizeArtist(primaryArtistName)
        val primaryArtistId = primaryArtistObj?.id?.takeIf { it.isNotBlank() }
            ?: profile.artistIds[artistKey]

        val songLanguage = TasteProfileEngine.normalizeLanguage(song.language)
        val searchQuery = buildSmartSongSearchQuery(primaryArtistName, songLanguage, song)

        val taskList = ArrayList<((CandidateBatch?) -> Unit) -> Unit>()

        // 1. Primary song suggestions (highest continuity signal)
        taskList.add { done ->
            fetchSuggestionsBatch(
                apiManager = apiManager,
                songId = songId,
                limit = (limit * 2).coerceIn(25, 50),
                source = CandidateSource.SONG_SUGGESTIONS,
                done = done
            )
        }

        // 2. Secondary anchor song suggestions (blends recent liked/completed track for smooth arc)
        if (!secondarySeedId.isNullOrBlank() && secondarySeedId != songId) {
            taskList.add { done ->
                fetchSuggestionsBatch(
                    apiManager = apiManager,
                    songId = secondarySeedId,
                    limit = limit.coerceIn(15, 30),
                    source = CandidateSource.SECONDARY_SEED_SUGGESTIONS,
                    done = done
                )
            }
        }

        // 3. Primary artist top songs (if artist ID known)
        if (!primaryArtistId.isNullOrBlank()) {
            taskList.add { done ->
                fetchArtistTopSongsBatch(
                    apiManager = apiManager,
                    artistId = primaryArtistId,
                    source = CandidateSource.TOP_ARTIST_SONGS,
                    done = done
                )
            }
        }

        // 4. Vibe/discovery search (adds freshness + guarantees resilience if suggestion API fails)
        if (searchQuery.isNotBlank()) {
            taskList.add { done ->
                fetchSearchBatch(
                    apiManager = apiManager,
                    query = searchQuery,
                    limit = (limit * 2).coerceIn(20, 40),
                    source = CandidateSource.DISCOVERY_SEARCH,
                    done = done
                )
            }
        }

        val collector = FanOutCollector(taskList.size, FANOUT_TIMEOUT_MS) { batches ->
            rankingExecutor.execute {
                val excludedIds = buildExcludedIds(profile, seedSongId = songId, mode = mode)
                var ranked = TasteProfileEngine.scoreAndRankCandidates(
                    batches = batches,
                    profile = profile,
                    excludedIds = excludedIds,
                    mode = mode,
                    limit = limit,
                    seedSong = song,
                    hourOfDay = hourOfDay,
                    nowMs = System.currentTimeMillis()
                )

                // Graceful relaxation if aggressive cooldowns emptied the candidate pool
                if (ranked.isEmpty() && batches.isNotEmpty()) {
                    val minimalExcluded = HashSet<String>().apply {
                        add(songId)
                        MusicPlayerManager.MUSIC_ID?.let { add(it) }
                        MusicPlayerManager.trackQueue?.filterNotNull()?.let { addAll(it) }
                    }
                    ranked = TasteProfileEngine.scoreAndRankCandidates(
                        batches = batches,
                        profile = profile,
                        excludedIds = minimalExcluded,
                        mode = mode,
                        limit = limit,
                        seedSong = song,
                        hourOfDay = hourOfDay,
                        nowMs = System.currentTimeMillis()
                    )
                }

                if (ranked.isNotEmpty()) {
                    rememberRecommended(ranked.mapNotNull { it.song.id })
                    Log.i(
                        TAG,
                        "Ranked ${ranked.size} ${mode.name} tracks from ${batches.size} sources (seed=${songId})"
                    )
                }
                mainHandler.post { callback(ranked) }
            }
        }

        taskList.forEach { task -> task { batch -> collector.submit(batch) } }
    }

    // ---------- Public Home Personalized Feed API ----------

    /**
     * Generates a multi-seed personalized Home feed blending recent high-engagement tracks,
     * favorites, top-affinity artists, and time-of-day mood discovery.
     */
    fun getHomePersonalizedRecommendations(
        context: Context,
        callback: (title: String, subtitle: String, items: List<AlbumItem>) -> Unit
    ) {
        val appCtx = context.applicationContext
        rankingExecutor.execute {
            val prefManager = BaseApplicationClass.sharedPreferenceManager
                ?: SharedPreferenceManager.getInstance(appCtx)
            val songHistory = prefManager.songHistory
            val favoriteSongs = prefManager.favoriteSongs
            val profile = TasteProfileStore.snapshot(appCtx)
            val nowMs = System.currentTimeMillis()
            val hourOfDay = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
            val bucket = TimeBucket.fromHour(hourOfDay)

            val seedPlan = TasteProfileEngine.buildHomeSeedPlan(
                profile = profile,
                songHistory = songHistory,
                favoriteSongs = favoriteSongs,
                hourOfDay = hourOfDay,
                nowMs = nowMs
            )

            val cacheKey = "${bucket.name}|${seedPlan.primarySeedSongId}|${seedPlan.secondarySeedSongId}|${seedPlan.topArtistId}"
            cachedHomeFeed?.let { entry ->
                if (entry.key == cacheKey && (nowMs - entry.createdAtMs) < HOME_CACHE_TTL_MS && entry.items.isNotEmpty()) {
                    mainHandler.post { callback(entry.title, entry.subtitle, entry.items) }
                    return@execute
                }
            }

            mainHandler.post {
                val apiManager = ApiManager(appCtx)
                val taskList = ArrayList<((CandidateBatch?) -> Unit) -> Unit>()

                // 1. Primary recent high-engagement seed suggestions
                seedPlan.primarySeedSongId?.takeIf { it.isNotBlank() }?.let { id ->
                    taskList.add { done ->
                        fetchSuggestionsBatch(
                            apiManager = apiManager,
                            songId = id,
                            limit = 25,
                            source = CandidateSource.SONG_SUGGESTIONS,
                            done = done
                        )
                    }
                }

                // 2. Secondary favorite / diverse artist seed suggestions
                seedPlan.secondarySeedSongId?.takeIf { it.isNotBlank() && it != seedPlan.primarySeedSongId }?.let { id ->
                    taskList.add { done ->
                        fetchSuggestionsBatch(
                            apiManager = apiManager,
                            songId = id,
                            limit = 20,
                            source = CandidateSource.FAVORITE_SUGGESTIONS,
                            done = done
                        )
                    }
                }

                // 3. Top-affinity artist songs (uses artist ID when cached, else name search)
                val topArtistId = seedPlan.topArtistId
                val topArtistName = seedPlan.topArtistName
                if (!topArtistId.isNullOrBlank()) {
                    taskList.add { done ->
                        fetchArtistTopSongsBatch(
                            apiManager = apiManager,
                            artistId = topArtistId,
                            source = CandidateSource.TOP_ARTIST_SONGS,
                            done = done
                        )
                    }
                } else if (!topArtistName.isNullOrBlank()) {
                    taskList.add { done ->
                        fetchSearchBatch(
                            apiManager = apiManager,
                            query = topArtistName,
                            limit = 20,
                            source = CandidateSource.TOP_ARTIST_SONGS,
                            done = done
                        )
                    }
                }

                // 4. Time-of-day mood & language context search
                seedPlan.contextQuery?.takeIf { it.isNotBlank() }?.let { query ->
                    taskList.add { done ->
                        fetchSearchBatch(
                            apiManager = apiManager,
                            query = query,
                            limit = 25,
                            source = CandidateSource.CONTEXT_MOOD_SEARCH,
                            done = done
                        )
                    }
                }

                // Cold-start fallback: if user has zero history/favorites, run locale-aware curated queries
                if (seedPlan.primarySeedSongId.isNullOrBlank()) {
                    val coldQueries = buildColdStartQueries(bucket)
                    coldQueries.forEach { query ->
                        taskList.add { done ->
                            fetchSearchBatch(
                                apiManager = apiManager,
                                query = query,
                                limit = 20,
                                source = CandidateSource.TRENDING_FALLBACK,
                                done = done
                            )
                        }
                    }
                }

                if (taskList.isEmpty()) {
                    fallbackHomeTrending(apiManager, profile, bucket, callback)
                    return@post
                }

                val collector = FanOutCollector(taskList.size, FANOUT_TIMEOUT_MS) { batches ->
                    rankingExecutor.execute {
                        val excludedIds = buildExcludedIds(profile, mode = RecommendationMode.HOME_FEED)
                        val ranked = TasteProfileEngine.scoreAndRankCandidates(
                            batches = batches,
                            profile = profile,
                            excludedIds = excludedIds,
                            mode = RecommendationMode.HOME_FEED,
                            limit = 18,
                            hourOfDay = hourOfDay,
                            nowMs = System.currentTimeMillis()
                        )

                        if (ranked.isNotEmpty()) {
                            val items = ranked.map { candidateToAlbumItem(it) }
                            cachedHomeFeed = HomeCacheEntry(
                                key = cacheKey,
                                title = seedPlan.feedTitle,
                                subtitle = seedPlan.feedSubtitle,
                                items = items,
                                createdAtMs = System.currentTimeMillis()
                            )
                            Log.i(
                                TAG,
                                "Built Home feed (${items.size} items) from ${batches.size} sources: '${seedPlan.feedSubtitle}'"
                            )
                            mainHandler.post { callback(seedPlan.feedTitle, seedPlan.feedSubtitle, items) }
                        } else {
                            fallbackHomeTrending(apiManager, profile, bucket, callback)
                        }
                    }
                }

                taskList.forEach { task -> task { batch -> collector.submit(batch) } }
            }
        }
    }

    /**
     * Generates a personalized mood/discovery mix blended with the user's taste profile.
     */
    fun getPersonalizedMix(
        context: Context,
        moodQuery: String,
        limit: Int = 25,
        callback: (List<ScoredCandidate>) -> Unit
    ) {
        val appCtx = context.applicationContext
        val profile = TasteProfileStore.snapshot(appCtx)
        val hourOfDay = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val apiManager = ApiManager(appCtx)

        val prefLang = TasteProfileEngine.buildHomeSeedPlan(
            profile = profile,
            songHistory = emptyList(),
            favoriteSongs = emptyList(),
            hourOfDay = hourOfDay
        ).preferredLanguage

        val queryA = listOfNotNull(prefLang?.takeIf { it.isNotBlank() }, moodQuery).joinToString(" ").trim()
        val taskList = ArrayList<((CandidateBatch?) -> Unit) -> Unit>()
        taskList.add { done -> fetchSearchBatch(apiManager, queryA, limit * 2, CandidateSource.CONTEXT_MOOD_SEARCH, done) }
        if (queryA != moodQuery) {
            taskList.add { done -> fetchSearchBatch(apiManager, moodQuery, limit, CandidateSource.DISCOVERY_SEARCH, done) }
        }

        val collector = FanOutCollector(taskList.size, FANOUT_TIMEOUT_MS) { batches ->
            rankingExecutor.execute {
                val excludedIds = buildExcludedIds(profile, mode = RecommendationMode.DISCOVERY_MIX)
                val ranked = TasteProfileEngine.scoreAndRankCandidates(
                    batches = batches,
                    profile = profile,
                    excludedIds = excludedIds,
                    mode = RecommendationMode.DISCOVERY_MIX,
                    limit = limit,
                    hourOfDay = hourOfDay,
                    nowMs = System.currentTimeMillis()
                )
                mainHandler.post { callback(ranked) }
            }
        }

        taskList.forEach { task -> task { batch -> collector.submit(batch) } }
    }

    /**
     * Fetches and ranks genuinely popular songs using parallel chart/hits queries,
     * playCount + recency + cross-source consensus scoring, spam/derivative filtering,
     * subtle language taste weighting, and artist spacing.
     */
    fun getPopularSongs(
        context: Context,
        limit: Int = 20,
        callback: (songs: List<SongResponse.Song>, items: List<AlbumItem>) -> Unit
    ) {
        val appCtx = context.applicationContext
        val profile = TasteProfileStore.snapshot(appCtx)
        val nowMs = System.currentTimeMillis()
        val calendar = Calendar.getInstance()
        val currentYear = calendar.get(Calendar.YEAR)
        val hourOfDay = calendar.get(Calendar.HOUR_OF_DAY)
        val apiManager = ApiManager(appCtx)

        val prefLang = TasteProfileEngine.buildHomeSeedPlan(
            profile = profile,
            songHistory = emptyList(),
            favoriteSongs = emptyList(),
            hourOfDay = hourOfDay,
            nowMs = nowMs
        ).preferredLanguage?.takeIf { it.isNotBlank() }

        val userLocaleLang = Locale.getDefault().displayLanguage
            .takeIf { it.isNotBlank() && !it.equals("English", ignoreCase = true) }

        val primaryLang = prefLang ?: userLocaleLang?.lowercase(Locale.ROOT) ?: "hindi"
        val queries = linkedSetOf(
            "$currentYear $primaryLang top hits",
            "$currentYear superhits",
            "$currentYear global top hits"
        ).toList()

        val collector = FanOutCollector(queries.size, FANOUT_TIMEOUT_MS) { batches ->
            rankingExecutor.execute {
                val ranked = TasteProfileEngine.rankPopularSongs(
                    batches = batches,
                    profile = profile,
                    limit = limit,
                    currentYear = currentYear,
                    nowMs = System.currentTimeMillis()
                )
                val items = ranked.map { s ->
                    val img = s.image?.lastOrNull()?.url ?: ""
                    AlbumItem(
                        s.name(),
                        TasteProfileEngine.formatSongSubtitle(s),
                        img,
                        s.id,
                        "song"
                    )
                }
                if (ranked.isNotEmpty()) {
                    val cachedSearch = SongSearch(
                        success = true,
                        data = SongSearch.Data(
                            total = ranked.size,
                            start = 0,
                            results = ranked.toMutableList()
                        )
                    )
                    BaseApplicationClass.sharedPreferenceManager?.homeSongsRecommended = cachedSearch
                    Log.i(TAG, "Built Popular songs (${ranked.size} tracks) from ${batches.size} chart queries")
                }
                mainHandler.post { callback(ranked, items) }
            }
        }

        queries.forEach { query ->
            fetchSearchBatch(apiManager, query, 25, CandidateSource.TRENDING_FALLBACK) { batch ->
                collector.submit(batch)
            }
        }
    }

    // ---------- Network Fetchers ----------

    private fun fetchSuggestionsBatch(
        apiManager: ApiManager,
        songId: String,
        limit: Int,
        source: CandidateSource,
        done: (CandidateBatch?) -> Unit
    ) {
        apiManager.retrieveSongSuggestions(songId, limit, object : RequestNetwork.RequestListener {
            override fun onResponse(tag: String?, response: String?, responseHeaders: HashMap<String?, Any?>?) {
                val batch = try {
                    val songResponse = gson.fromJson(response, SongResponse::class.java)
                    val songs = songResponse?.data?.filterNotNull().orEmpty()
                    if (songResponse?.success == true && songs.isNotEmpty()) {
                        CandidateBatch(songs = songs, source = source, seedId = songId)
                    } else {
                        null
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Song suggestions parse failed ($songId): ${e.message}")
                    null
                }
                done(batch)
            }

            override fun onErrorResponse(tag: String?, message: String?) {
                done(null)
            }
        })
    }

    private fun fetchArtistTopSongsBatch(
        apiManager: ApiManager,
        artistId: String,
        source: CandidateSource,
        done: (CandidateBatch?) -> Unit
    ) {
        apiManager.retrieveArtistSongs(
            artistId,
            0,
            ApiManager.SortBy.popularity,
            ApiManager.SortOrder.desc,
            object : RequestNetwork.RequestListener {
                override fun onResponse(tag: String?, response: String?, responseHeaders: HashMap<String?, Any?>?) {
                    val batch = try {
                        val artistSongs = gson.fromJson(response, ArtistAllSongs::class.java)
                        val songs = artistSongs?.data?.songs?.filterNotNull().orEmpty()
                        if (artistSongs?.success == true && songs.isNotEmpty()) {
                            CandidateBatch(songs = songs, source = source, seedId = "artist:$artistId")
                        } else {
                            null
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Artist songs parse failed ($artistId): ${e.message}")
                        null
                    }
                    done(batch)
                }

                override fun onErrorResponse(tag: String?, message: String?) {
                    done(null)
                }
            }
        )
    }

    private fun fetchSearchBatch(
        apiManager: ApiManager,
        query: String,
        limit: Int,
        source: CandidateSource,
        done: (CandidateBatch?) -> Unit
    ) {
        apiManager.searchSongs(query, 0, limit, object : RequestNetwork.RequestListener {
            override fun onResponse(tag: String?, response: String?, responseHeaders: HashMap<String?, Any?>?) {
                val batch = try {
                    val searchResult = gson.fromJson(response, SongSearch::class.java)
                    val songs = searchResult?.data?.results?.filterNotNull().orEmpty()
                    if (searchResult?.success == true && songs.isNotEmpty()) {
                        CandidateBatch(songs = songs, source = source, seedId = "search:$query")
                    } else {
                        null
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Search batch parse failed ($query): ${e.message}")
                    null
                }
                done(batch)
            }

            override fun onErrorResponse(tag: String?, message: String?) {
                done(null)
            }
        })
    }

    // ---------- Helpers ----------

    private fun buildSmartSongSearchQuery(
        primaryArtistName: String,
        language: String,
        song: SongResponse.Song
    ): String {
        val moods = TasteProfileEngine.extractMoodTags(
            TasteProfileEngine.songTitle(song),
            TasteProfileEngine.safeText(song.album?.name)
        )
        val primaryMood = moods.firstOrNull()
        return when {
            primaryArtistName.isNotBlank() && language.isNotBlank() -> "$primaryArtistName $language"
            primaryMood != null && language.isNotBlank() -> "$language $primaryMood hits"
            primaryArtistName.isNotBlank() -> primaryArtistName
            language.isNotBlank() -> "$language top songs"
            else -> TasteProfileEngine.songTitle(song)
        }.trim()
    }

    private fun buildColdStartQueries(bucket: TimeBucket): List<String> {
        val localeLang = Locale.getDefault().displayLanguage
            .takeIf { it.isNotBlank() && !it.equals("English", ignoreCase = true) }
        val year = Calendar.getInstance().get(Calendar.YEAR)
        val moodHint = when (bucket) {
            TimeBucket.MORNING -> "morning chill hits"
            TimeBucket.AFTERNOON -> "trending top songs"
            TimeBucket.EVENING -> "romantic evening hits"
            TimeBucket.LATE_NIGHT -> "late night lofi"
        }
        return listOfNotNull(
            "$year trending hits",
            moodHint,
            localeLang?.let { "$it latest hits" } ?: "global pop hits"
        ).distinct()
    }

    private fun candidateToAlbumItem(candidate: ScoredCandidate): AlbumItem {
        val s = candidate.song
        val img = s.image?.lastOrNull()?.url ?: ""
        val artist = TasteProfileEngine.primaryArtistName(s)
        val subtitle = if (artist.isNotBlank()) {
            artist
        } else {
            listOfNotNull(
                s.language?.takeIf { it.isNotBlank() }?.replaceFirstChar { it.uppercase() },
                s.year?.takeIf { it.isNotBlank() }
            ).joinToString(" • ")
        }
        return AlbumItem(s.name(), subtitle, img, s.id, "song")
    }

    private fun fallbackHomeTrending(
        apiManager: ApiManager,
        profile: TasteProfile,
        bucket: TimeBucket,
        callback: (title: String, subtitle: String, items: List<AlbumItem>) -> Unit
    ) {
        val queries = buildColdStartQueries(bucket).take(2)
        val collector = FanOutCollector(queries.size, FANOUT_TIMEOUT_MS) { batches ->
            rankingExecutor.execute {
                val excludedIds = buildExcludedIds(profile, mode = RecommendationMode.HOME_FEED)
                val ranked = TasteProfileEngine.scoreAndRankCandidates(
                    batches = batches,
                    profile = profile,
                    excludedIds = excludedIds,
                    mode = RecommendationMode.HOME_FEED,
                    limit = 16,
                    hourOfDay = Calendar.getInstance().get(Calendar.HOUR_OF_DAY),
                    nowMs = System.currentTimeMillis()
                )
                val items = ranked.map { candidateToAlbumItem(it) }
                mainHandler.post { callback("Recommended For You", "${bucket.label} Curated Selection", items) }
            }
        }
        queries.forEach { query ->
            fetchSearchBatch(apiManager, query, 25, CandidateSource.TRENDING_FALLBACK) { batch ->
                collector.submit(batch)
            }
        }
    }
}
