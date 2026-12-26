package dev.melodify.uranophilelab.utils

import dev.melodify.uranophilelab.model.history.SongHistoryItem
import dev.melodify.uranophilelab.records.SongResponse
import java.util.Calendar
import java.util.Locale

/**
 * Ported from Obsidian-Music's HomeNetworkService & HomeRepository algorithms.
 * Provides daypart awareness, aggregated history seed scoring, artist blending,
 * diversity enforcement, round-robin interleaving, and strict music track filtering.
 */
object HomeFeedAlgorithm {

    val NON_MUSIC_KEYWORDS = listOf(
        "episode", "ep.", "ep #", "ep1", "ep2", "ep3", "ep4", "ep5",
        "podcast", "talk show", "audiobook", "speech", "interview",
        "commentary", "reaction", "voiceover", "asmr", "full episode",
        "ch.", "chapter", "voice note", "speaking", "lecture", "news",
        "voice", "talk"
    )

    private val TOPIC_SUFFIX_REGEX = Regex("""(?i)\s*-\s*topic\b""")

    enum class Daypart(val displayAdjective: String, val moodQuery: String) {
        MORNING("morning", "morning fresh chill"),
        AFTERNOON("afternoon", "feel good hits"),
        EVENING("evening", "evening relax romantic"),
        NIGHT("late-night", "late night lofi chill")
    }

    fun getDaypart(hour: Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)): Daypart = when (hour) {
        in 5..11 -> Daypart.MORNING
        in 12..16 -> Daypart.AFTERNOON
        in 17..21 -> Daypart.EVENING
        else -> Daypart.NIGHT
    }

    data class AggregatedHistoryTrack(
        val item: SongHistoryItem,
        val totalPlayCount: Int,
        val daypartPlayCount: Int,
        val latestTimestampMs: Long,
        val daypartsPlayed: Set<Daypart>
    )

    /**
     * Checks whether a track is strictly a music track (filters out podcasts, episodes, audiobooks,
     * speeches, interviews, and excessively long non-song uploads).
     */
    fun isStrictMusicTrack(
        title: String,
        artist: String = "",
        type: String = "song",
        durationSeconds: Double = 0.0
    ): Boolean {
        val typeLower = type.lowercase(Locale.ROOT)
        if (typeLower == "podcast" || typeLower == "episode" || typeLower == "audiobook") {
            return false
        }

        val titleLower = title.lowercase(Locale.ROOT)
        val artistLower = artist.lowercase(Locale.ROOT)
        for (keyword in NON_MUSIC_KEYWORDS) {
            if (titleLower.contains(keyword) || artistLower.contains(keyword)) {
                return false
            }
        }

        if (durationSeconds > 900.0 && typeLower != "song") {
            return false
        }

        return true
    }

    fun isStrictMusicTrack(song: SongResponse.Song): Boolean {
        val artist = song.artists?.primary?.firstOrNull()?.name().orEmpty()
        return isStrictMusicTrack(
            title = song.name(),
            artist = artist,
            type = song.type ?: "song",
            durationSeconds = song.duration ?: 0.0
        )
    }

    /**
     * Aggregates listening history by normalized track key with per-daypart play counts and recency.
     */
    fun aggregateHistory(
        history: List<SongHistoryItem>,
        currentDaypart: Daypart = getDaypart()
    ): List<AggregatedHistoryTrack> {
        val cleanHistory = history.filter { item ->
            !item.id.isNullOrBlank() &&
                !item.title.isNullOrBlank() &&
                isStrictMusicTrack(item.title, item.artist.orEmpty())
        }
        return cleanHistory
            .groupBy { TrackNormalizer.createTrackKey(it.title.orEmpty(), it.artist.orEmpty()) }
            .map { (_, items) ->
                val latest = items.maxByOrNull { it.timestamp } ?: items.first()
                val totalPlays = items.size
                var daypartCount = 0
                val dayparts = mutableSetOf<Daypart>()
                val cal = Calendar.getInstance()
                for (entry in items) {
                    cal.timeInMillis = entry.timestamp
                    val dp = getDaypart(cal.get(Calendar.HOUR_OF_DAY))
                    dayparts.add(dp)
                    if (dp == currentDaypart) {
                        daypartCount += 1
                    }
                }
                AggregatedHistoryTrack(
                    item = latest,
                    totalPlayCount = totalPlays,
                    daypartPlayCount = daypartCount,
                    latestTimestampMs = latest.timestamp,
                    daypartsPlayed = dayparts
                )
            }
    }

    /**
     * Ranks history tracks favoring the active time-of-day window, play count, and recency.
     * Exact scoring formula from Obsidian-Music:
     * (daypartPlayCount * 4.0) + (totalPlayCount * 1.5) + recency
     */
    fun rankDaypartSeeds(
        aggregated: List<AggregatedHistoryTrack>,
        currentDaypart: Daypart = getDaypart(),
        nowMs: Long = System.currentTimeMillis()
    ): Pair<List<AggregatedHistoryTrack>, Boolean> {
        val daypartMatches = aggregated.filter { currentDaypart in it.daypartsPlayed }
        val hasDaypartTaste = daypartMatches.isNotEmpty()
        val pool = if (daypartMatches.size >= 2) daypartMatches else aggregated

        val ranked = pool.sortedByDescending { track ->
            val ageHours = ((nowMs - track.latestTimestampMs).coerceAtLeast(0L)) / (1000.0 * 60 * 60)
            val recency = when {
                ageHours < 48 -> 3.0
                ageHours < 168 -> 1.5
                else -> 0.3
            }
            (track.daypartPlayCount * 4.0) + (track.totalPlayCount * 1.5) + recency
        }
        return ranked to hasDaypartTaste
    }

    /**
     * Selects up to [maxCount] candidates with at most [maxPerArtist] per normalized artist,
     * backfilling from overflow if needed to fill [maxCount].
     */
    fun <T> selectDiverse(
        candidates: List<T>,
        artistOf: (T) -> String,
        maxCount: Int,
        maxPerArtist: Int = 2
    ): List<T> {
        val selected = mutableListOf<T>()
        val artistCounts = mutableMapOf<String, Int>()
        val overflow = mutableListOf<T>()

        for (candidate in candidates) {
            val rawArtist = artistOf(candidate)
            val artistKey = TrackNormalizer.normalizeArtist(rawArtist)
                .ifBlank { rawArtist.lowercase(Locale.ROOT).trim() }
            val count = artistCounts[artistKey] ?: 0
            if (count < maxPerArtist && selected.size < maxCount) {
                selected.add(candidate)
                artistCounts[artistKey] = count + 1
            } else {
                overflow.add(candidate)
            }
        }

        for (candidate in overflow) {
            if (selected.size >= maxCount) break
            selected.add(candidate)
        }
        return selected
    }

    /**
     * Interleaves lists round-robin so no single seed dominates the top slots.
     */
    fun <T> interleave(lists: List<List<T>>): List<T> {
        if (lists.isEmpty()) return emptyList()
        val maxLen = lists.maxOfOrNull { it.size } ?: 0
        val out = ArrayList<T>(lists.sumOf { it.size })
        for (i in 0 until maxLen) {
            for (list in lists) {
                if (i < list.size) out.add(list[i])
            }
        }
        return out
    }

    /**
     * Cleans and blends daypart artists, overall top history artists, and liked artists.
     */
    fun buildBlendedArtists(
        rankedDaypartSeeds: List<AggregatedHistoryTrack>,
        allHistory: List<SongHistoryItem>,
        favorites: List<SongHistoryItem>
    ): Pair<List<String>, List<String>> {
        val cleanArtistName: (String?) -> String = { raw ->
            raw.orEmpty().replace(TOPIC_SUFFIX_REGEX, "").trim()
        }

        val daypartArtists = rankedDaypartSeeds
            .map { cleanArtistName(it.item.artist) }
            .filter { it.isNotBlank() && !it.equals("Unknown", ignoreCase = true) }
            .distinct()

        val overallTopArtists = allHistory
            .groupBy { TrackNormalizer.normalizeArtist(cleanArtistName(it.artist)) }
            .filterKeys { it.isNotBlank() && it != "unknown" }
            .entries
            .sortedByDescending { it.value.size }
            .take(6)
            .mapNotNull { entry ->
                cleanArtistName(entry.value.firstOrNull()?.artist)
                    .takeIf { it.isNotBlank() && !it.equals("Unknown", ignoreCase = true) }
            }

        val likedArtists = favorites
            .groupBy { TrackNormalizer.normalizeArtist(cleanArtistName(it.artist)) }
            .filterKeys { it.isNotBlank() && it != "unknown" }
            .entries
            .sortedByDescending { it.value.size }
            .mapNotNull { entry ->
                cleanArtistName(entry.value.firstOrNull()?.artist)
                    .takeIf { it.isNotBlank() && !it.equals("Unknown", ignoreCase = true) }
            }

        val blended = (daypartArtists + overallTopArtists + likedArtists)
            .map { cleanArtistName(it) }
            .filter { it.isNotBlank() && !it.equals("Unknown", ignoreCase = true) }
            .distinct()

        return daypartArtists to blended
    }

    /**
     * Dynamic Quick Picks subtitle matching Obsidian-Music's wording.
     */
    fun buildQuickPicksSubtitle(
        daypart: Daypart,
        hasDaypartTaste: Boolean,
        daypartArtists: List<String>,
        blendedArtists: List<String>
    ): String = when {
        hasDaypartTaste && daypartArtists.isNotEmpty() ->
            "Fresh ${daypart.displayAdjective} picks · ${daypartArtists.take(2).joinToString(" & ")}"
        hasDaypartTaste -> "Fresh ${daypart.displayAdjective} picks for you"
        blendedArtists.isNotEmpty() -> "New ${daypart.displayAdjective} finds · ${blendedArtists.first()}"
        else -> "Discover new music"
    }

    /**
     * Listen Again scoring from Obsidian-Music:
     * loyaltyScore = min(totalPlayCount, 10) * 3.0
     * rediscoveryScore = 6.0 (2..30d), 3.0 (>30d), 1.5 (12..48h), else 0.5
     */
    fun rankListenAgain(
        aggregated: List<AggregatedHistoryTrack>,
        excludeTrackKeys: Set<String> = emptySet(),
        nowMs: Long = System.currentTimeMillis(),
        maxCount: Int = 16
    ): List<SongHistoryItem> {
        val candidates = aggregated
            .filter {
                TrackNormalizer.createTrackKey(it.item.title.orEmpty(), it.item.artist.orEmpty()) !in excludeTrackKeys
            }
            .sortedByDescending { track ->
                val ageHours = ((nowMs - track.latestTimestampMs).coerceAtLeast(0L)) / (1000.0 * 60 * 60)
                val ageDays = ageHours / 24.0
                val loyaltyScore = track.totalPlayCount.coerceAtMost(10) * 3.0
                val rediscoveryScore = when {
                    ageDays in 2.0..30.0 -> 6.0
                    ageDays > 30.0 -> 3.0
                    ageHours in 12.0..48.0 -> 1.5
                    else -> 0.5
                }
                loyaltyScore + rediscoveryScore
            }

        return selectDiverse(
            candidates = candidates,
            artistOf = { it.item.artist.orEmpty() },
            maxCount = maxCount,
            maxPerArtist = 2
        ).map { it.item }
    }

    /**
     * Deduplicates items by both ID and normalized title+artist key.
     */
    fun <T> deduplicateByTrackKey(
        items: List<T>,
        idOf: (T) -> String?,
        titleOf: (T) -> String,
        artistOf: (T) -> String
    ): List<T> {
        val seenIds = HashSet<String>()
        val seenKeys = HashSet<String>()
        val out = ArrayList<T>(items.size)
        for (item in items) {
            val id = idOf(item)
            if (!id.isNullOrBlank() && !seenIds.add(id)) continue
            val key = TrackNormalizer.createTrackKey(titleOf(item), artistOf(item))
            if (!seenKeys.add(key)) continue
            out.add(item)
        }
        return out
    }

    /**
     * Computes a normalized [0f..1f] recency score from release year/date.
     */
    fun extractRecencyScore(
        yearStr: String?,
        releaseDate: String? = null,
        currentYear: Int = Calendar.getInstance().get(Calendar.YEAR)
    ): Float {
        val parsedYear = yearStr?.trim()?.toIntOrNull()
            ?: Regex("""\b((?:19|20)\d{2})\b""").find(releaseDate.orEmpty())?.groupValues?.get(1)?.toIntOrNull()
            ?: return 0f

        val age = (currentYear - parsedYear).coerceAtLeast(0)
        return when {
            age == 0 -> 1.0f
            age == 1 -> 0.85f
            age == 2 -> 0.7f
            age in 3..5 -> 0.5f
            age in 6..10 -> 0.3f
            age in 11..20 -> 0.15f
            else -> 0.05f
        }
    }
}
