package dev.melodify.uranophilelab.utils

import dev.melodify.uranophilelab.records.SongResponse

/**
 * Pure Kotlin models powering Melodify's on-device recommendation engine.
 * Kept free of Android framework dependencies for deterministic JVM unit testing.
 */
enum class TimeBucket(val label: String) {
    MORNING("Morning"),
    AFTERNOON("Afternoon"),
    EVENING("Evening"),
    LATE_NIGHT("Late-night");

    companion object {
        fun fromHour(hourOfDay: Int): TimeBucket = when (hourOfDay) {
            in 5..11 -> MORNING
            in 12..16 -> AFTERNOON
            in 17..21 -> EVENING
            else -> LATE_NIGHT
        }
    }
}

enum class RecommendationMode {
    AUTOPLAY,
    HOME_FEED,
    DISCOVERY_MIX
}

enum class CandidateSource(val priorWeight: Double) {
    SONG_SUGGESTIONS(1.00),
    SECONDARY_SEED_SUGGESTIONS(0.84),
    FAVORITE_SUGGESTIONS(0.82),
    LIBRARY_SEED_SUGGESTIONS(0.76),
    TOP_ARTIST_SONGS(0.74),
    CONTEXT_MOOD_SEARCH(0.68),
    DISCOVERY_SEARCH(0.62),
    TRENDING_FALLBACK(0.45)
}

enum class RecommendationReason {
    SEED_SIMILAR,
    TOP_ARTIST,
    LANGUAGE_MATCH,
    MOOD_CONTEXT,
    CONSENSUS_PICK,
    DISCOVERY,
    TRENDING
}

data class AffinityEntry(
    var score: Double = 0.0,
    var displayName: String = "",
    var plays: Int = 0,
    var skips: Int = 0,
    var likes: Int = 0,
    var lastUpdatedMs: Long = 0L
)

data class SongSignalRecord(
    val songId: String,
    var title: String = "",
    var primaryArtist: String = "",
    var primaryArtistKey: String = "",
    var primaryArtistId: String? = null,
    var artistKeys: MutableList<String> = ArrayList(),
    var language: String = "",
    var year: String = "",
    var albumId: String? = null,
    var label: String = "",
    var imageUrl: String = "",
    var moodTags: MutableList<String> = ArrayList(),
    var playCount: Int = 0,
    var completeCount: Int = 0,
    var skipCount: Int = 0,
    var fastSkipCount: Int = 0,
    var replayCount: Int = 0,
    var liked: Boolean = false,
    var addedToPlaylist: Boolean = false,
    var shared: Boolean = false,
    var totalListenSec: Long = 0L,
    var lastPlayedMs: Long = 0L,
    var lastSkippedMs: Long = 0L,
    var implicitScore: Double = 0.0,
    var timeBucketPlays: MutableMap<String, Int> = HashMap()
)

data class TasteProfile(
    var version: Int = CURRENT_VERSION,
    var bootstrapped: Boolean = false,
    var artists: MutableMap<String, AffinityEntry> = HashMap(),
    var artistIds: MutableMap<String, String> = HashMap(),
    var languages: MutableMap<String, AffinityEntry> = HashMap(),
    var eras: MutableMap<String, AffinityEntry> = HashMap(),
    var albums: MutableMap<String, AffinityEntry> = HashMap(),
    var labels: MutableMap<String, AffinityEntry> = HashMap(),
    var moods: MutableMap<String, AffinityEntry> = HashMap(),
    var songs: MutableMap<String, SongSignalRecord> = HashMap(),
    var timeBucketLanguages: MutableMap<String, MutableMap<String, Double>> = HashMap(),
    var timeBucketArtists: MutableMap<String, MutableMap<String, Double>> = HashMap(),
    var timeBucketMoods: MutableMap<String, MutableMap<String, Double>> = HashMap(),
    var recentlyRecommendedAt: MutableMap<String, Long> = HashMap(),
    var totalInteractions: Int = 0,
    var lastUpdatedMs: Long = 0L
) {
    companion object {
        const val CURRENT_VERSION = 1
    }
}

data class ScoredCandidate(
    val song: SongResponse.Song,
    val score: Double,
    val primarySource: CandidateSource,
    val consensusCount: Int,
    val reason: RecommendationReason,
    val isExploration: Boolean,
    val breakdown: ScoreBreakdown
)

data class ScoreBreakdown(
    val sourcePrior: Double = 0.0,
    val artistAffinity: Double = 0.0,
    val languageAffinity: Double = 0.0,
    val eraAffinity: Double = 0.0,
    val moodSimilarity: Double = 0.0,
    val consensusBoost: Double = 0.0,
    val popularityPrior: Double = 0.0,
    val freshnessBoost: Double = 0.0,
    val durationCohesion: Double = 0.0,
    val explorationBonus: Double = 0.0,
    val historyPenalty: Double = 0.0,
    val derivativePenalty: Double = 0.0
)

data class CandidateBatch(
    val songs: List<SongResponse.Song>,
    val source: CandidateSource,
    val seedId: String? = null
)

data class SeedPlan(
    val primarySeedSongId: String? = null,
    val primarySeedTitle: String? = null,
    val primarySeedArtist: String? = null,
    val secondarySeedSongId: String? = null,
    val secondarySeedTitle: String? = null,
    val secondarySeedArtist: String? = null,
    val topArtistId: String? = null,
    val topArtistName: String? = null,
    val preferredLanguage: String? = null,
    val contextQuery: String? = null,
    val contextMood: String? = null,
    val discoveryQuery: String? = null,
    val feedTitle: String = "Recommended For You",
    val feedSubtitle: String = "Curated for your taste"
)

data class SignalInput(
    val songId: String,
    val title: String = "",
    val artistNames: List<String> = emptyList(),
    val primaryArtistId: String? = null,
    val language: String = "",
    val year: String = "",
    val albumId: String? = null,
    val label: String = "",
    val imageUrl: String = "",
    val durationSec: Long = 0L,
    val listenSec: Long = 0L,
    val completed: Boolean = false,
    val skipped: Boolean = false,
    val skipTimeSec: Long = 0L,
    val replayed: Boolean = false,
    val liked: Boolean = false,
    val addedToPlaylist: Boolean = false,
    val shared: Boolean = false,
    val hourOfDay: Int = 12,
    val timestampMs: Long = System.currentTimeMillis()
)
