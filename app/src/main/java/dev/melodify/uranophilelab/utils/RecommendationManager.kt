package dev.melodify.uranophilelab.utils

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.gson.Gson
import dev.melodify.uranophilelab.BaseApplicationClass
import dev.melodify.uranophilelab.model.AlbumItem
import dev.melodify.uranophilelab.model.history.SongHistoryItem
import dev.melodify.uranophilelab.network.ApiManager
import dev.melodify.uranophilelab.network.utility.RequestNetwork
import dev.melodify.uranophilelab.records.ArtistAllSongs
import dev.melodify.uranophilelab.records.SongResponse
import dev.melodify.uranophilelab.records.SongSearch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

object RecommendationManager {
    private const val TAG = "RecommendationManager"
    private val mainHandler = Handler(Looper.getMainLooper())
    private val mlScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Memory cache of recently recommended song IDs to prevent repetition within session
    private val recentlyRecommendedIds: MutableSet<String> = Collections.synchronizedSet(LinkedHashSet<String>())
    private const val MAX_RECENT_CACHE_SIZE = 100

    /**
     * Full homepage discovery bundle produced by Obsidian-Music's home feed algorithm.
     */
    data class HomeDiscoveryBundle(
        val title: String,
        val subtitle: String,
        val quickPicks: List<AlbumItem>,
        val listenAgain: List<AlbumItem>,
        val madeForYou: List<AlbumItem>,
        val blendedArtists: List<String>,
        val daypart: HomeFeedAlgorithm.Daypart,
        val profile: RecommendationProfile,
        val knownIds: Set<String>,
        val knownKeys: Set<String>
    )

    private fun getExcludedSongIds(seedSongId: String? = null): Set<String> {
        val excluded = HashSet<String>()
        seedSongId?.let { excluded.add(it) }

        MusicPlayerManager.MUSIC_ID?.let { excluded.add(it) }
        MusicPlayerManager.CURRENT_TRACK?.data?.firstOrNull()?.id?.let { excluded.add(it) }
        MusicPlayerManager.trackQueue?.filterNotNull()?.let { excluded.addAll(it) }

        val prefManager = BaseApplicationClass.sharedPreferenceManager
        prefManager?.songHistory?.take(64)?.forEach { item ->
            item.id?.let { excluded.add(it) }
        }
        prefManager?.favoriteSongs?.take(64)?.forEach { item ->
            item.id?.let { excluded.add(it) }
        }

        synchronized(recentlyRecommendedIds) {
            excluded.addAll(recentlyRecommendedIds)
        }

        return excluded
    }

    private fun songToRecommendationTrack(song: SongResponse.Song): RecommendationTrack {
        val artist = song.artists?.primary?.firstOrNull()?.name().orEmpty()
        return RecommendationTrack(
            id = song.id.orEmpty(),
            title = song.name(),
            artist = artist,
            album = song.album?.name(),
            language = song.language
        )
    }

    private fun historyToRecommendationTrack(item: SongHistoryItem): RecommendationTrack =
        RecommendationTrack(
            id = item.id.orEmpty(),
            title = item.title.orEmpty(),
            artist = item.artist.orEmpty()
        )

    private fun songToAlbumItem(song: SongResponse.Song): AlbumItem {
        val img = song.image?.lastOrNull()?.url ?: ""
        val artist = song.artists?.primary?.firstOrNull()?.name().orEmpty()
        val subtitle = when {
            artist.isNotBlank() && !song.year.isNullOrBlank() -> "$artist • ${song.year}"
            artist.isNotBlank() -> artist
            else -> "${song.language.orEmpty()} ${song.year.orEmpty()}".trim()
        }
        return AlbumItem(song.name(), subtitle, img, song.id, "song")
    }

    private fun historyToAlbumItem(item: SongHistoryItem): AlbumItem =
        AlbumItem(
            item.title.orEmpty(),
            item.artist.orEmpty(),
            item.imageUrl.orEmpty(),
            item.id,
            "song"
        )

    /**
     * Filters and ranks candidate songs using Obsidian-Music's RecommendationProfile,
     * TrackNormalizer deduplication, strict music filtering, and per-artist diversity caps.
     */
    private fun filterUniqueSongs(
        songs: List<SongResponse.Song>,
        excludedIds: Set<String>,
        limit: Int,
        profile: RecommendationProfile? = null,
        excludedKeys: Set<String> = emptySet(),
        artistCap: Int = 2,
        recordInSession: Boolean = true
    ): List<SongResponse.Song> {
        val eligible = songs.filter { song ->
            val songId = song.id ?: return@filter false
            if (songId in excludedIds) return@filter false
            if (!HomeFeedAlgorithm.isStrictMusicTrack(song)) return@filter false
            val artist = song.artists?.primary?.firstOrNull()?.name().orEmpty()
            val key = TrackNormalizer.createTrackKey(song.name(), artist)
            key !in excludedKeys
        }.distinctBy { it.id }

        val rankedSongs = if (profile != null && eligible.isNotEmpty()) {
            val byId = eligible.associateBy { it.id.orEmpty() }
            val rankedIds = profile.rank(
                candidates = eligible.map(::songToRecommendationTrack),
                limit = limit * 2,
                avoidIds = excludedIds,
                artistCap = artistCap
            )
            val fromProfile = rankedIds.mapNotNull { byId[it] }
            if (fromProfile.size >= minOf(limit, eligible.size)) {
                fromProfile
            } else {
                val usedIds = fromProfile.mapNotNullTo(HashSet()) { it.id }
                fromProfile + eligible.filterNot { it.id in usedIds }
            }
        } else {
            eligible
        }

        val deduped = HomeFeedAlgorithm.deduplicateByTrackKey(
            items = rankedSongs,
            idOf = { it.id },
            titleOf = { it.name() },
            artistOf = { it.artists?.primary?.firstOrNull()?.name().orEmpty() }
        )

        val diverse = HomeFeedAlgorithm.selectDiverse(
            candidates = deduped,
            artistOf = { it.artists?.primary?.firstOrNull()?.name().orEmpty() },
            maxCount = limit,
            maxPerArtist = artistCap
        )

        if (recordInSession) {
            diverse.forEach { song -> song.id?.let(::rememberRecommendedSong) }
        }
        return diverse
    }

    private fun rememberRecommendedSong(songId: String) {
        synchronized(recentlyRecommendedIds) {
            recentlyRecommendedIds.add(songId)
            if (recentlyRecommendedIds.size > MAX_RECENT_CACHE_SIZE) {
                val iterator = recentlyRecommendedIds.iterator()
                if (iterator.hasNext()) {
                    iterator.next()
                    iterator.remove()
                }
            }
        }
    }

    fun clearSessionRecommendationCache() {
        synchronized(recentlyRecommendedIds) {
            recentlyRecommendedIds.clear()
        }
    }

    /**
     * Retrieves intelligent, non-repeating song recommendations for a given song.
     * Preserves signature for MusicPlayerManager compatibility.
     */
    fun getRecommendationsForSong(
        context: Context,
        song: SongResponse.Song,
        limit: Int = 30,
        callback: (List<SongResponse.Song>) -> Unit
    ) {
        val songId = song.id ?: run {
            mainHandler.post { callback(emptyList()) }
            return
        }

        val excludedIds = getExcludedSongIds(songId)
        val seedTrack = songToRecommendationTrack(song)
        val profile = RecommendationProfile(listOf(seedTrack))
        val excludedKeys = setOf(TrackNormalizer.createTrackKey(seedTrack.title, seedTrack.artist))
        val apiManager = ApiManager(context)

        apiManager.retrieveSongSuggestions(songId, limit * 2, object : RequestNetwork.RequestListener {
            override fun onResponse(tag: String?, response: String?, responseHeaders: HashMap<String?, Any?>?) {
                try {
                    val songResponse = Gson().fromJson(response, SongResponse::class.java)
                    val suggestions = songResponse?.data?.filterNotNull().orEmpty()
                    val filtered = filterUniqueSongs(
                        songs = suggestions,
                        excludedIds = excludedIds,
                        limit = limit,
                        profile = profile,
                        excludedKeys = excludedKeys,
                        artistCap = 3
                    )

                    if (songResponse?.success == true && filtered.isNotEmpty()) {
                        mainHandler.post { callback(filtered) }
                        return
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Song suggestions parsing failed: ${e.message}")
                }
                fallbackToArtistTopSongs(apiManager, song, excludedIds, excludedKeys, profile, limit, callback)
            }

            override fun onErrorResponse(tag: String?, message: String?) {
                fallbackToArtistTopSongs(apiManager, song, excludedIds, excludedKeys, profile, limit, callback)
            }
        })
    }

    private fun fallbackToArtistTopSongs(
        apiManager: ApiManager,
        song: SongResponse.Song,
        excludedIds: Set<String>,
        excludedKeys: Set<String>,
        profile: RecommendationProfile,
        limit: Int,
        callback: (List<SongResponse.Song>) -> Unit
    ) {
        val primaryArtist = song.artists?.primary?.firstOrNull()
        val artistId = primaryArtist?.id

        if (!artistId.isNullOrEmpty()) {
            apiManager.retrieveArtistSongs(artistId, 0, ApiManager.SortBy.popularity, ApiManager.SortOrder.desc, object : RequestNetwork.RequestListener {
                override fun onResponse(tag: String?, response: String?, responseHeaders: HashMap<String?, Any?>?) {
                    try {
                        val artistSongs = Gson().fromJson(response, ArtistAllSongs::class.java)
                        val songs = artistSongs?.data?.songs?.filterNotNull().orEmpty()
                        val filtered = filterUniqueSongs(
                            songs = songs,
                            excludedIds = excludedIds,
                            limit = limit,
                            profile = profile,
                            excludedKeys = excludedKeys,
                            artistCap = 3
                        )

                        if (artistSongs?.success == true && filtered.isNotEmpty()) {
                            mainHandler.post { callback(filtered) }
                            return
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Artist top songs parsing failed: ${e.message}")
                    }
                    fallbackToSearch(apiManager, song, excludedIds, excludedKeys, profile, limit, callback)
                }

                override fun onErrorResponse(tag: String?, message: String?) {
                    fallbackToSearch(apiManager, song, excludedIds, excludedKeys, profile, limit, callback)
                }
            })
        } else {
            fallbackToSearch(apiManager, song, excludedIds, excludedKeys, profile, limit, callback)
        }
    }

    private fun fallbackToSearch(
        apiManager: ApiManager,
        song: SongResponse.Song,
        excludedIds: Set<String>,
        excludedKeys: Set<String>,
        profile: RecommendationProfile,
        limit: Int,
        callback: (List<SongResponse.Song>) -> Unit
    ) {
        val primaryArtistName = song.artists?.primary?.firstOrNull()?.name()
        val songLanguage = song.language

        val query = when {
            !primaryArtistName.isNullOrBlank() && !songLanguage.isNullOrBlank() -> "$primaryArtistName $songLanguage"
            !primaryArtistName.isNullOrBlank() -> primaryArtistName
            !songLanguage.isNullOrBlank() -> "$songLanguage top songs"
            else -> song.name()
        }

        apiManager.searchSongs(query, 0, limit * 2, object : RequestNetwork.RequestListener {
            override fun onResponse(tag: String?, response: String?, responseHeaders: HashMap<String?, Any?>?) {
                try {
                    val searchResult = Gson().fromJson(response, SongSearch::class.java)
                    val songs = searchResult?.data?.results?.filterNotNull().orEmpty()
                    val filtered = filterUniqueSongs(
                        songs = songs,
                        excludedIds = excludedIds,
                        limit = limit,
                        profile = profile,
                        excludedKeys = excludedKeys,
                        artistCap = 3
                    )

                    if (searchResult?.success == true && filtered.isNotEmpty()) {
                        mainHandler.post { callback(filtered) }
                        return
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Search fallback failed: ${e.message}")
                }
                mainHandler.post { callback(emptyList()) }
            }

            override fun onErrorResponse(tag: String?, message: String?) {
                mainHandler.post { callback(emptyList()) }
            }
        })
    }

    /**
     * Legacy convenience wrapper around [getHomeDiscoveryBundle].
     */
    fun getHomePersonalizedRecommendations(
        context: Context,
        callback: (title: String, subtitle: String, items: List<AlbumItem>) -> Unit
    ) {
        getHomeDiscoveryBundle(context) { bundle ->
            callback(bundle.title, bundle.subtitle, bundle.quickPicks)
        }
    }

    /**
     * 1. Aggregates listening history by normalized track key with per-daypart play counts.
     * 2. Ranks seeds favoring the active daypart (Morning/Afternoon/Evening/Night) + play count + recency.
     * 3. Selects up to 4 diverse seeds (max 1 per artist) and blends daypart/history/liked artists.
     * 4. Builds a RecommendationProfile from seeds + up to 64 favorites + up to 64 top history tracks.
     * 5. Concurrently fetches suggestions from up to 3 radio seeds (interleaved round-robin).
     * 6. Excludes already-liked & history tracks, ranks Quick Picks (12) & Made For You (14) with artistCap = 2.
     * 7. Builds Listen Again (familiar history not in Quick Picks) scored by loyalty + rediscovery window.
     */
    fun getHomeDiscoveryBundle(
        context: Context,
        callback: (HomeDiscoveryBundle) -> Unit
    ) {
        val prefManager = BaseApplicationClass.sharedPreferenceManager
        val fullHistory = prefManager?.songHistory.orEmpty().filter {
            !it.id.isNullOrBlank() && !it.title.isNullOrBlank() &&
                HomeFeedAlgorithm.isStrictMusicTrack(it.title, it.artist.orEmpty())
        }
        val favorites = prefManager?.favoriteSongs.orEmpty().filter {
            !it.id.isNullOrBlank() && !it.title.isNullOrBlank() &&
                HomeFeedAlgorithm.isStrictMusicTrack(it.title, it.artist.orEmpty())
        }

        val nowMs = System.currentTimeMillis()
        val currentDaypart = HomeFeedAlgorithm.getDaypart()
        val aggregated = HomeFeedAlgorithm.aggregateHistory(fullHistory, currentDaypart)
        val (rankedDaypartSeeds, hasDaypartTaste) = HomeFeedAlgorithm.rankDaypartSeeds(
            aggregated = aggregated,
            currentDaypart = currentDaypart,
            nowMs = nowMs
        )

        val seedTracks = HomeFeedAlgorithm.selectDiverse(
            candidates = rankedDaypartSeeds,
            artistOf = { it.item.artist.orEmpty() },
            maxCount = 4,
            maxPerArtist = 1
        )

        val (daypartArtists, blendedArtists) = HomeFeedAlgorithm.buildBlendedArtists(
            rankedDaypartSeeds = rankedDaypartSeeds,
            allHistory = fullHistory,
            favorites = favorites
        )

        val likedIds = favorites.mapNotNullTo(HashSet()) { it.id }
        val likedKeys = favorites.mapTo(HashSet()) { TrackNormalizer.createTrackKey(it.title.orEmpty(), it.artist.orEmpty()) }
        val historyIds = fullHistory.mapNotNullTo(HashSet()) { it.id }
        val historyKeys = fullHistory.mapTo(HashSet()) { TrackNormalizer.createTrackKey(it.title.orEmpty(), it.artist.orEmpty()) }
        val knownIds = HashSet<String>(likedIds.size + historyIds.size).apply {
            addAll(likedIds)
            addAll(historyIds)
        }
        val knownKeys = HashSet<String>(likedKeys.size + historyKeys.size).apply {
            addAll(likedKeys)
            addAll(historyKeys)
        }

        val profileSeeds = (
            seedTracks.map { historyToRecommendationTrack(it.item) } +
                favorites.take(64).map(::historyToRecommendationTrack) +
                rankedDaypartSeeds.take(64).map { historyToRecommendationTrack(it.item) }
            ).distinctBy { it.id }
        val profile = RecommendationProfile(profileSeeds)

        val subtitle = HomeFeedAlgorithm.buildQuickPicksSubtitle(
            daypart = currentDaypart,
            hasDaypartTaste = hasDaypartTaste,
            daypartArtists = daypartArtists,
            blendedArtists = blendedArtists
        )
        val sectionTitle = "Quick Picks"

        val radioSeedIds = (seedTracks.mapNotNull { it.item.id } + favorites.mapNotNull { it.id })
            .distinct()
            .take(3)

        val apiManager = ApiManager(context)
        if (radioSeedIds.isEmpty()) {
            // Cold start: fetch daypart-aware discovery songs
            fetchColdStartDiscovery(
                apiManager = apiManager,
                daypart = currentDaypart,
                profile = profile,
                knownIds = knownIds,
                knownKeys = knownKeys,
                blendedArtists = blendedArtists,
                subtitle = subtitle,
                callback = callback
            )
            return
        }

        val seedResults = Array<List<SongResponse.Song>>(radioSeedIds.size) { emptyList() }
        val mlResolvedSongs = Collections.synchronizedList(mutableListOf<SongResponse.Song>())
        val radioRemaining = AtomicInteger(radioSeedIds.size)
        val fallbackTriggered = AtomicBoolean(false)
        val deliveredRadioResult = AtomicBoolean(false)

        fun finalizeDiscovery(allowFallback: Boolean) {
            val mlSnapshot = synchronized(mlResolvedSongs) { mlResolvedSongs.toList() }
            val interleaved = (HomeFeedAlgorithm.interleave(seedResults.toList()) + mlSnapshot)
                .filter { HomeFeedAlgorithm.isStrictMusicTrack(it) }

            val quickPickSongs = filterUniqueSongs(
                songs = interleaved,
                excludedIds = knownIds,
                limit = 12,
                profile = profile,
                excludedKeys = knownKeys,
                artistCap = 2,
                recordInSession = false
            )

            val quickPickIds = quickPickSongs.mapNotNullTo(HashSet()) { it.id }
            val quickPickKeys = quickPickSongs.mapTo(HashSet()) {
                val artist = it.artists?.primary?.firstOrNull()?.name().orEmpty()
                TrackNormalizer.createTrackKey(it.name(), artist)
            }

            val madeForYouSongs = filterUniqueSongs(
                songs = interleaved,
                excludedIds = knownIds + quickPickIds,
                limit = 14,
                profile = profile,
                excludedKeys = knownKeys + quickPickKeys,
                artistCap = 2,
                recordInSession = false
            )

            val listenAgainItems = HomeFeedAlgorithm.rankListenAgain(
                aggregated = aggregated,
                excludeTrackKeys = quickPickKeys,
                nowMs = nowMs,
                maxCount = 16
            ).map(::historyToAlbumItem)

            if (quickPickSongs.isNotEmpty()) {
                deliveredRadioResult.set(true)
                val bundle = HomeDiscoveryBundle(
                    title = sectionTitle,
                    subtitle = subtitle,
                    quickPicks = quickPickSongs.map(::songToAlbumItem),
                    listenAgain = listenAgainItems,
                    madeForYou = madeForYouSongs.map(::songToAlbumItem),
                    blendedArtists = blendedArtists,
                    daypart = currentDaypart,
                    profile = profile,
                    knownIds = knownIds,
                    knownKeys = knownKeys
                )
                mainHandler.post { callback(bundle) }
            } else if (allowFallback && fallbackTriggered.compareAndSet(false, true)) {
                // Radio seeds returned empty or all already known -> supplement with daypart/artist search
                fetchColdStartDiscovery(
                    apiManager = apiManager,
                    daypart = currentDaypart,
                    profile = profile,
                    knownIds = knownIds,
                    knownKeys = knownKeys,
                    blendedArtists = blendedArtists,
                    subtitle = subtitle,
                    listenAgainOverride = listenAgainItems,
                    callback = callback
                )
            }
        }

        radioSeedIds.forEachIndexed { idx, seedId ->
            apiManager.retrieveSongSuggestions(seedId, 20, object : RequestNetwork.RequestListener {
                override fun onResponse(tag: String?, response: String?, responseHeaders: HashMap<String?, Any?>?) {
                    try {
                        val parsed = Gson().fromJson(response, SongResponse::class.java)
                        if (parsed?.success == true) {
                            seedResults[idx] = parsed.data?.filterNotNull().orEmpty()
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Radio seed $seedId parsing failed: ${e.message}")
                    } finally {
                        if (radioRemaining.decrementAndGet() == 0) finalizeDiscovery(allowFallback = true)
                    }
                }

                override fun onErrorResponse(tag: String?, message: String?) {
                    if (radioRemaining.decrementAndGet() == 0) finalizeDiscovery(allowFallback = true)
                }
            })
        }

        // Parallel ML vector similarity discovery (non-blocking enrichment so the hero carousel

        val appContext = context.applicationContext
        mlScope.launch {
            val mlTracks = try {
                RecommendationEngine.getRecommendations(
                    context = appContext,
                    limit = 6,
                    seeds = profileSeeds,
                    excludeKeys = knownKeys
                )
            } catch (e: Exception) {
                Log.w(TAG, "Optional ML recommendations unavailable", e)
                emptyList()
            }

            if (mlTracks.isEmpty()) {
                return@launch
            }

            val pendingMl = AtomicInteger(mlTracks.size)
            for (mlTrack in mlTracks) {
                val expectedKey = TrackNormalizer.createTrackKey(mlTrack.name, mlTrack.artists)
                apiManager.searchSongs("${mlTrack.name} ${mlTrack.artists}", 1, 5, object : RequestNetwork.RequestListener {
                    override fun onResponse(tag: String?, response: String?, responseHeaders: HashMap<String?, Any?>?) {
                        try {
                            val parsed = Gson().fromJson(response, SongSearch::class.java)
                            val match = parsed?.data?.results?.filterNotNull()?.firstOrNull { song ->
                                HomeFeedAlgorithm.isStrictMusicTrack(song) &&
                                    TrackNormalizer.createTrackKey(
                                        song.name(),
                                        song.artists?.primary?.firstOrNull()?.name().orEmpty()
                                    ) == expectedKey
                            }
                            if (match != null) {
                                mlResolvedSongs.add(match)
                            }
                        } catch (e: Exception) {
                            Log.w(TAG, "Failed resolving ML track '${mlTrack.name}': ${e.message}")
                        } finally {
                            if (pendingMl.decrementAndGet() == 0 && mlResolvedSongs.isNotEmpty() && !deliveredRadioResult.get()) {
                                finalizeDiscovery(allowFallback = false)
                            }
                        }
                    }

                    override fun onErrorResponse(tag: String?, message: String?) {
                        if (pendingMl.decrementAndGet() == 0 && mlResolvedSongs.isNotEmpty() && !deliveredRadioResult.get()) {
                            finalizeDiscovery(allowFallback = false)
                        }
                    }
                })
            }
        }
    }

    private fun fetchColdStartDiscovery(
        apiManager: ApiManager,
        daypart: HomeFeedAlgorithm.Daypart,
        profile: RecommendationProfile,
        knownIds: Set<String>,
        knownKeys: Set<String>,
        blendedArtists: List<String>,
        subtitle: String,
        listenAgainOverride: List<AlbumItem> = emptyList(),
        hasRetriedGeneric: Boolean = false,
        callback: (HomeDiscoveryBundle) -> Unit
    ) {
        val query = if (!hasRetriedGeneric && blendedArtists.isNotEmpty()) {
            "${blendedArtists.first()} ${daypart.displayAdjective} songs"
        } else {
            "${daypart.moodQuery} hits"
        }

        apiManager.searchSongs(query, 0, 30, object : RequestNetwork.RequestListener {
            override fun onResponse(tag: String?, response: String?, responseHeaders: HashMap<String?, Any?>?) {
                val results = try {
                    val parsed = Gson().fromJson(response, SongSearch::class.java)
                    if (parsed?.success == true) parsed.data?.results?.filterNotNull().orEmpty() else emptyList()
                } catch (_: Exception) {
                    emptyList()
                }

                var quickPickSongs = filterUniqueSongs(
                    songs = results,
                    excludedIds = knownIds,
                    limit = 12,
                    profile = profile,
                    excludedKeys = knownKeys,
                    artistCap = 2,
                    recordInSession = false
                )

                // Retry with generic daypart mood query if artist-specific search yielded no fresh songs
                if (quickPickSongs.isEmpty() && !hasRetriedGeneric && blendedArtists.isNotEmpty()) {
                    fetchColdStartDiscovery(
                        apiManager = apiManager,
                        daypart = daypart,
                        profile = profile,
                        knownIds = knownIds,
                        knownKeys = knownKeys,
                        blendedArtists = blendedArtists,
                        subtitle = subtitle,
                        listenAgainOverride = listenAgainOverride,
                        hasRetriedGeneric = true,
                        callback = callback
                    )
                    return
                }

                // Last resort: relax known-track exclusion so the discovery section is never blank
                if (quickPickSongs.isEmpty() && results.isNotEmpty()) {
                    quickPickSongs = filterUniqueSongs(
                        songs = results,
                        excludedIds = emptySet(),
                        limit = 12,
                        profile = profile,
                        excludedKeys = emptySet(),
                        artistCap = 2,
                        recordInSession = false
                    )
                }

                val usedIds = quickPickSongs.mapNotNullTo(HashSet()) { it.id }
                val usedKeys = quickPickSongs.mapTo(HashSet()) {
                    TrackNormalizer.createTrackKey(it.name(), it.artists?.primary?.firstOrNull()?.name().orEmpty())
                }
                val madeForYouSongs = filterUniqueSongs(
                    songs = results,
                    excludedIds = knownIds + usedIds,
                    limit = 14,
                    profile = profile,
                    excludedKeys = knownKeys + usedKeys,
                    artistCap = 2,
                    recordInSession = false
                )

                val bundle = HomeDiscoveryBundle(
                    title = "Quick Picks",
                    subtitle = subtitle,
                    quickPicks = quickPickSongs.map(::songToAlbumItem),
                    listenAgain = listenAgainOverride,
                    madeForYou = madeForYouSongs.map(::songToAlbumItem),
                    blendedArtists = blendedArtists,
                    daypart = daypart,
                    profile = profile,
                    knownIds = knownIds,
                    knownKeys = knownKeys
                )
                mainHandler.post { callback(bundle) }
            }

            override fun onErrorResponse(tag: String?, message: String?) {
                if (!hasRetriedGeneric && blendedArtists.isNotEmpty()) {
                    fetchColdStartDiscovery(
                        apiManager = apiManager,
                        daypart = daypart,
                        profile = profile,
                        knownIds = knownIds,
                        knownKeys = knownKeys,
                        blendedArtists = blendedArtists,
                        subtitle = subtitle,
                        listenAgainOverride = listenAgainOverride,
                        hasRetriedGeneric = true,
                        callback = callback
                    )
                    return
                }
                val bundle = HomeDiscoveryBundle(
                    title = "Quick Picks",
                    subtitle = subtitle,
                    quickPicks = emptyList(),
                    listenAgain = listenAgainOverride,
                    madeForYou = emptyList(),
                    blendedArtists = blendedArtists,
                    daypart = daypart,
                    profile = profile,
                    knownIds = knownIds,
                    knownKeys = knownKeys
                )
                mainHandler.post { callback(bundle) }
            }
        })
    }
}
