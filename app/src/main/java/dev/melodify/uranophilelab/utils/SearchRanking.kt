package dev.melodify.uranophilelab.utils

import dev.melodify.uranophilelab.records.SongResponse
import java.util.Locale
import kotlin.math.log10

/**
 * Ported from Obsidian-Music's SearchRanking & RankedSongSearch algorithms.
 * Pure-Kotlin query intent analysis, deduplication with metadata merging,
 * derivative demotion/boost, and popularity/recency song ranking.
 */
object SearchRanking {

    data class QueryIntent(
        val rawQuery: String,
        val coreTokens: List<String>,
        val coreQuery: String,
        val preferLatest: Boolean,
        val wantsEditorialOrSoundtrack: Boolean,
        val wantsSongsExplicitly: Boolean,
        val wantsRemix: Boolean,
        val wantsCover: Boolean,
        val wantsSlowed: Boolean,
        val wantsLofi: Boolean,
        val wantsInstrumental: Boolean,
        val wantsLive: Boolean
    )

    data class RankableSong(
        val id: String,
        val title: String,
        val artist: String,
        val albumId: String? = null,
        val albumName: String? = null,
        val imageUrl: String = "",
        val type: String = "song",
        val views: Long = 0L,
        val recencyScore: Float = 0f,
        val durationSeconds: Double = 0.0,
        val source: SongResponse.Song? = null
    )

    private val FILLER_TOKENS = setOf(
        "song", "songs", "music", "track", "tracks", "audio", "video",
        "latest", "new", "recent", "trending", "top", "best", "all",
        "hit", "hits", "full", "official", "playlist", "mix"
    )

    private val SONG_EXPLICIT_TOKENS = setOf("song", "songs", "track", "tracks", "music", "audio")
    private val RECENCY_TOKENS = setOf("latest", "new", "recent", "trending", "2025", "2026")

    private val EDITORIAL_HINTS = setOf(
        "hindi", "english", "punjabi", "tamil", "telugu", "bollywood", "hollywood",
        "haryanvi", "bhojpuri", "marathi", "bengali", "pop", "hip", "rap", "rock",
        "indie", "edm", "lofi", "movie", "film", "ost", "bgm", "soundtrack",
        "trailer", "theme", "game", "gta"
    )

    fun fromSong(song: SongResponse.Song): RankableSong {
        val rawArtist = song.artists?.primary?.firstOrNull()?.name().orEmpty()
        val (cleanArtist, parsedViews) = TrackNormalizer.parseSubtitleArtistAndViews(rawArtist)
        val finalArtist = when {
            cleanArtist.isNotBlank() && !TrackNormalizer.isMetadataNoiseToken(cleanArtist) -> cleanArtist
            !TrackNormalizer.isMetadataNoiseToken(rawArtist) -> rawArtist
            else -> rawArtist
        }
        val playCount = song.playCount?.toLong()?.takeIf { it > 0L } ?: parsedViews
        return RankableSong(
            id = song.id.orEmpty(),
            title = song.name(),
            artist = finalArtist,
            albumId = song.album?.id,
            albumName = song.album?.name(),
            imageUrl = song.image?.lastOrNull()?.url.orEmpty(),
            type = song.type ?: "song",
            views = playCount,
            recencyScore = HomeFeedAlgorithm.extractRecencyScore(song.year, song.releaseDate),
            durationSeconds = song.duration ?: 0.0,
            source = song
        )
    }

    fun analyzeQuery(query: String): QueryIntent {
        val normalized = TrackNormalizer.normalizeTitle(query)
        val tokens = normalized.split(' ').filter { it.isNotBlank() }
        val lower = query.lowercase(Locale.ROOT)
        val preferLatest = tokens.any { it in RECENCY_TOKENS } || lower.contains("latest") || lower.contains("new")
        val coreTokens = tokens.filterNot { it in FILLER_TOKENS }.ifEmpty { tokens }
        val wantsSongsExplicitly = tokens.any { it in SONG_EXPLICIT_TOKENS }
        val wantsEditorialOrSoundtrack =
            (tokens.any { it in EDITORIAL_HINTS } && (tokens.any { it in FILLER_TOKENS } || coreTokens.size >= 2)) ||
                lower.contains("movie") || lower.contains("ost") || lower.contains("soundtrack") ||
                lower.contains("trailer") || lower.contains("gta")

        return QueryIntent(
            rawQuery = query.trim(),
            coreTokens = coreTokens,
            coreQuery = coreTokens.joinToString(" ").ifBlank { query.trim() },
            preferLatest = preferLatest,
            wantsEditorialOrSoundtrack = wantsEditorialOrSoundtrack,
            wantsSongsExplicitly = wantsSongsExplicitly,
            wantsRemix = lower.contains("remix") || lower.contains("dj") || lower.contains("mashup"),
            wantsCover = lower.contains("cover") || lower.contains("karaoke") || lower.contains("tribute"),
            wantsSlowed = lower.contains("slowed") || lower.contains("reverb") || lower.contains("sped up"),
            wantsLofi = lower.contains("lofi") || lower.contains("lo-fi"),
            wantsInstrumental = lower.contains("instrumental") || lower.contains("piano") || lower.contains("acoustic") || lower.contains("karaoke") || lower.contains("ringtone"),
            wantsLive = lower.contains("live") || lower.contains("unplugged") || lower.contains("concert")
        )
    }

    /** Returns true if at least [minCount] playable results match any core subject token cleanly. */
    fun hasStrongMatches(results: List<RankableSong>, query: String, minCount: Int = 5): Boolean {
        val intent = analyzeQuery(query)
        if (intent.coreTokens.isEmpty()) return results.size >= minCount
        val strong = results.count { item ->
            (item.type == "song" || item.type == "video") &&
                matchedTokenRatio(item, intent.coreTokens) >= 0.5 &&
                !isUnsolicitedDerivative(item.title.lowercase(Locale.ROOT), intent)
        }
        return strong >= minCount
    }

    /** Determines whether a broad supplement search should run (from RankedSongSearch). */
    fun needsBroadSupplement(results: List<RankableSong>, query: String): Boolean {
        val intent = analyzeQuery(query)
        return !hasStrongMatches(results, query) ||
            intent.wantsEditorialOrSoundtrack ||
            intent.preferLatest
    }

    /**
     * Convenience wrapper to rank [SongResponse.Song] items directly.
     */
    fun rankSongs(
        songs: List<SongResponse.Song>,
        query: String,
        suggestedIds: Set<String> = emptySet()
    ): List<SongResponse.Song> {
        if (songs.size <= 1) return songs
        val rankables = songs.filter { !it.id.isNullOrBlank() }.map(::fromSong)
        return rankResults(rankables, query, suggestedIds).mapNotNull { it.source }
    }

    /**
     * Ranks search results so relevant, famous (high play/view count), and recent tracks appear at the top,
     * while lesser-known, older, or unsolicited derivative versions descend naturally down the list.
     */
    fun rankResults(
        results: List<RankableSong>,
        query: String,
        suggestedIds: Set<String> = emptySet()
    ): List<RankableSong> {
        if (results.size <= 1) return results
        val intent = analyzeQuery(query)

        val deduped = LinkedHashMap<String, RankableSong>(results.size)
        for (item in results) {
            if (item.id.isBlank()) continue
            val existing = deduped[item.id]
            if (existing == null) {
                deduped[item.id] = item
            } else {
                val mergedType = if (existing.type == "song" || item.type == "song") "song" else existing.type
                val mergedArtist = when {
                    existing.artist.isNotBlank() && !TrackNormalizer.isMetadataNoiseToken(existing.artist) -> existing.artist
                    item.artist.isNotBlank() && !TrackNormalizer.isMetadataNoiseToken(item.artist) -> item.artist
                    else -> ""
                }
                deduped[item.id] = existing.copy(
                    type = mergedType,
                    artist = mergedArtist,
                    imageUrl = existing.imageUrl.ifBlank { item.imageUrl },
                    views = maxOf(existing.views, item.views),
                    recencyScore = maxOf(existing.recencyScore, item.recencyScore),
                    durationSeconds = if (existing.durationSeconds > 0) existing.durationSeconds else item.durationSeconds,
                    albumId = existing.albumId ?: item.albumId,
                    albumName = existing.albumName ?: item.albumName,
                    source = existing.source ?: item.source
                )
            }
        }

        return deduped.values.toList()
            .mapIndexed { originalIdx, item -> item to scoreResult(item, originalIdx, intent, suggestedIds) }
            .sortedByDescending { it.second }
            .map { it.first }
    }

    private fun scoreResult(
        item: RankableSong,
        originalIdx: Int,
        intent: QueryIntent,
        suggestedIds: Set<String>
    ): Double {
        val normTitle = TrackNormalizer.normalizeTitle(item.title)
        val normArtist = TrackNormalizer.normalizeArtist(item.artist)
        val rawLower = item.title.lowercase(Locale.ROOT)
        val derivative = isUnsolicitedDerivative(rawLower, intent)
        var score = 0.0

        // 1. Subject relevance
        val baseRatio = matchedTokenRatio(item, intent.coreTokens)
        val effectiveTokenRatio = if (baseRatio < 0.5 && item.id in suggestedIds && !derivative) {
            1.0
        } else {
            baseRatio
        }
        score += effectiveTokenRatio * 24.0

        if (intent.coreQuery.isNotBlank() && normTitle == intent.coreQuery) {
            score += 18.0
        } else if (intent.coreQuery.isNotBlank() && normTitle.contains(intent.coreQuery)) {
            score += 8.0
        }
        if (intent.coreQuery.isNotBlank() && (normArtist == intent.coreQuery || normArtist.contains(intent.coreQuery))) {
            score += 10.0
        }

        // Prefer official studio audio tracks over unsolicited derivatives
        if (item.type == "song") score += 4.0
        if (item.artist.endsWith("- Topic", ignoreCase = true) || !item.albumId.isNullOrBlank()) {
            score += 4.0
        }

        // Demote unsolicited derivatives, or boost explicitly requested variant
        if (derivative) {
            score -= 42.0
        } else if (matchesRequestedVariant(rawLower, intent)) {
            score += 28.0
        }

        // 2. Popularity / Fame (+14 pts per 10x plays/views)
        val fameScore = if (item.views > 0L) {
            log10((item.views + 1L).toDouble()) * 14.0
        } else if (item.type == "song" && (item.artist.endsWith("- Topic", ignoreCase = true) || !item.albumId.isNullOrBlank())) {
            28.0
        } else {
            0.0
        }
        score += fameScore

        // 3. Recency / Release year
        val recencyWeight = if (intent.preferLatest) 12.0 else 4.0
        score += item.recencyScore.coerceIn(0f, 1f).toDouble() * recencyWeight

        // 4. Tiny tiebreak preserving upstream rank when relevance & popularity tie
        score += (3.0 - originalIdx * 0.12).coerceAtLeast(0.0)
        return score
    }

    private fun matchedTokenRatio(item: RankableSong, tokens: List<String>): Double {
        if (tokens.isEmpty()) return 1.0
        val haystack = "${TrackNormalizer.normalizeTitle(item.title)} ${TrackNormalizer.normalizeArtist(item.artist)} ${item.albumName.orEmpty().lowercase(Locale.ROOT)}"
        val matched = tokens.count { token -> haystack.contains(token) }
        return matched.toDouble() / tokens.size.toDouble()
    }

    private fun matchesRequestedVariant(rawLower: String, intent: QueryIntent): Boolean {
        return (intent.wantsRemix && (rawLower.contains("remix") || rawLower.contains("mashup") || rawLower.contains("dj"))) ||
            (intent.wantsCover && (rawLower.contains("cover") || rawLower.contains("karaoke") || rawLower.contains("tribute"))) ||
            (intent.wantsSlowed && (rawLower.contains("slowed") || rawLower.contains("reverb") || rawLower.contains("sped up"))) ||
            (intent.wantsLofi && (rawLower.contains("lofi") || rawLower.contains("lo-fi"))) ||
            (intent.wantsInstrumental && (rawLower.contains("instrumental") || rawLower.contains("acoustic") || rawLower.contains("piano"))) ||
            (intent.wantsLive && (rawLower.contains("live") || rawLower.contains("unplugged") || rawLower.contains("concert")))
    }

    private fun isUnsolicitedDerivative(rawLower: String, intent: QueryIntent): Boolean {
        return (!intent.wantsRemix && (rawLower.contains("remix") || rawLower.contains("mashup") || rawLower.contains("nonstop") || rawLower.contains("dj mix") || rawLower.contains("club mix") || rawLower.contains("bass boosted") || rawLower.contains("8d"))) ||
            (!intent.wantsCover && (rawLower.contains("cover") || rawLower.contains("karaoke") || rawLower.contains("tribute") || rawLower.contains("parody"))) ||
            (!intent.wantsSlowed && (rawLower.contains("slowed") || rawLower.contains("reverb") || rawLower.contains("sped up"))) ||
            (!intent.wantsLofi && (rawLower.contains("lofi") || rawLower.contains("lo-fi"))) ||
            (!intent.wantsInstrumental && (rawLower.contains("instrumental") || rawLower.contains("acoustic") || rawLower.contains("piano") || rawLower.contains("ringtone"))) ||
            (!intent.wantsLive && (rawLower.contains("(live") || rawLower.contains("[live") || rawLower.contains("live at") || rawLower.contains("unplugged") || rawLower.contains("concert")))
    }
}
