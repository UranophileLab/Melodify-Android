package dev.melodify.uranophilelab.utils

import dev.melodify.uranophilelab.model.history.SongHistoryItem
import dev.melodify.uranophilelab.records.SongResponse
import dev.melodify.uranophilelab.records.sharedpref.SavedLibraries
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tanh

/**
 * Core pure-Kotlin intelligence for Melodify's on-device recommendation engine.
 *
 * Pipeline:
 * 1. Time-decayed taste profiling from implicit (completion, partial listen, skip, fast-skip,
 *    replay, time-of-day context) and explicit (like, playlist add, share) signals.
 * 2. Multi-seed & cold-start planning across recent hits, favorites, top affinity artists,
 *    time-of-day mood context, and discovery exploration.
 * 3. Multi-factor candidate scoring with cross-source consensus boosting, popularity smoothing,
 *    era/language/mood matching, playability checks, and derivative/skip penalties.
 * 4. Maximal Marginal Relevance (MMR) diversity re-ranking with artist spacing and controlled
 *    exploration slots to prevent filter bubbles and back-to-back artist repetition.
 */
object TasteProfileEngine {

    private const val MS_PER_DAY = 86_400_000.0
    private const val LONG_TERM_HALF_LIFE_DAYS = 21.0
    private const val SHORT_TERM_HALF_LIFE_DAYS = 3.0
    private const val RECOMMENDATION_COOLDOWN_MS = 6L * 60L * 60L * 1000L // 6 hours
    private const val FAST_SKIP_COOLDOWN_MS = 24L * 60L * 60L * 1000L // 24 hours
    private const val REPLAY_EXCLUSION_MS = 2L * 60L * 60L * 1000L // 2 hours
    private const val MAX_TRACKED_SONGS = 450
    private const val MAX_AFFINITY_ENTRIES = 250
    private const val MAX_RECENT_RECOMMENDED = 250

    private val LN2 = ln(2.0)

    private val DERIVATIVE_KEYWORDS = listOf(
        "karaoke", "ringtone", "sped up", "speed up", "slowed", "reverb",
        "8d audio", "8d ", "instrumental cover", "tribute", "status video",
        "whatsapp status", "dj mix", "chipmunk", "nightcore", "bass boosted"
    )

    private val NON_SONG_KEYWORDS = listOf(
        "podcast", "audiobook", "full episode", "interview", "news bulletin", "lecture"
    )

    private val MOOD_LEXICON: Map<String, List<String>> = mapOf(
        "romantic" to listOf("love", "romantic", "pyaar", "ishq", "dil", "mohabbat", "heart", "valentine", "tera", "tum"),
        "sad" to listOf("sad", "heartbreak", "dard", "bewafa", "judai", "broken", "alone", "cry", "tears", "tanha", "alvida"),
        "lofi" to listOf("lofi", "lo-fi", "chill", "study", "relax", "ambient", "calm", "soft", "peace", "sleep"),
        "acoustic" to listOf("acoustic", "unplugged", "stripped", "piano", "guitar", "live session", "cover"),
        "party" to listOf("party", "dance", "club", "dj", "remix", "banger", "bass", "disco", "nach", "dhamaka"),
        "workout" to listOf("workout", "gym", "beast", "energy", "power", "pump", "running", "motivation"),
        "devotional" to listOf("bhajan", "aarti", "mantra", "chalisa", "devotional", "shiva", "krishna", "ram", "hanuman", "allah", "gospel", "prayer"),
        "retro" to listOf("90s", "80s", "70s", "classic", "evergreen", "old is gold", "retro", "vintage", "golden"),
        "hiphop" to listOf("rap", "hip hop", "hiphop", "trap", "drill", "freestyle", "cypher", "bars"),
        "sufi" to listOf("sufi", "qawwali", "ghazal", "classical", "raga", "folk"),
        "indie" to listOf("indie", "alternative", "dream", "bedroom", "folk pop", "indie pop"),
        "rock" to listOf("rock", "metal", "punk", "grunge", "guitar solo", "anthem")
    )

    private val TIME_BUCKET_DEFAULT_MOODS: Map<TimeBucket, List<String>> = mapOf(
        TimeBucket.MORNING to listOf("acoustic", "lofi", "indie", "devotional"),
        TimeBucket.AFTERNOON to listOf("indie", "pop", "hiphop", "workout"),
        TimeBucket.EVENING to listOf("romantic", "party", "retro", "sufi"),
        TimeBucket.LATE_NIGHT to listOf("lofi", "sad", "romantic", "acoustic")
    )

    private val TIME_BUCKET_SEARCH_HINTS: Map<TimeBucket, List<String>> = mapOf(
        TimeBucket.MORNING to listOf("morning fresh", "acoustic chill", "feel good"),
        TimeBucket.AFTERNOON to listOf("trending hits", "focus chill", "upbeat pop"),
        TimeBucket.EVENING to listOf("evening vibes", "romantic hits", "retro classics"),
        TimeBucket.LATE_NIGHT to listOf("late night lofi", "soulful acoustic", "slow romantic")
    )

    // ---------- Text & Feature Helpers (Pure JVM) ----------

    fun safeText(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        if (!raw.contains('&')) return raw
        return raw
            .replace("&quot;", "\"")
            .replace("&amp;", "&")
            .replace("&#039;", "'")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
    }

    fun songTitle(song: SongResponse.Song): String = safeText(song.name)

    fun primaryArtistName(song: SongResponse.Song): String {
        val raw = song.artists?.primary?.firstOrNull()?.name
            ?: song.artists?.all?.firstOrNull()?.name
        return safeText(raw)
    }

    fun allArtistNames(song: SongResponse.Song): List<String> {
        val names = LinkedHashSet<String>()
        song.artists?.primary?.forEach { it?.name?.let { n -> val c = safeText(n); if (c.isNotBlank()) names.add(c) } }
        song.artists?.featured?.forEach { it?.name?.let { n -> val c = safeText(n); if (c.isNotBlank()) names.add(c) } }
        if (names.isEmpty()) {
            song.artists?.all?.forEach { it?.name?.let { n -> val c = safeText(n); if (c.isNotBlank()) names.add(c) } }
        }
        return names.toList()
    }

    fun eraBucket(yearStr: String?): String {
        val year = yearStr?.trim()?.take(4)?.toIntOrNull() ?: return ""
        return when {
            year >= 2020 -> "2020s"
            year >= 2010 -> "2010s"
            year >= 2000 -> "2000s"
            year >= 1990 -> "1990s"
            year in 1900..1989 -> "classic"
            else -> ""
        }
    }

    fun normalizeLanguage(language: String?): String {
        val clean = language?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return if (clean == "unknown" || clean == "null") "" else clean
    }

    fun extractMoodTags(title: String, albumName: String = "", extra: String = ""): Set<String> {
        val combined = "$title $albumName $extra".lowercase(Locale.ROOT)
        if (combined.isBlank()) return emptySet()
        val tags = LinkedHashSet<String>()
        for ((mood, terms) in MOOD_LEXICON) {
            if (terms.any { term ->
                    if (term.contains(' ') || term.contains('-')) {
                        combined.contains(term)
                    } else {
                        Regex("""\b${Regex.escape(term)}\b""").containsMatchIn(combined)
                    }
                }
            ) {
                tags.add(mood)
            }
        }
        return tags
    }

    fun isPlayableTrack(song: SongResponse.Song): Boolean {
        val duration = song.duration
        if (duration != null && (duration < 30.0 || duration > 900.0)) return false
        val lowered = songTitle(song).lowercase(Locale.ROOT)
        return NON_SONG_KEYWORDS.none { lowered.contains(it) }
    }

    fun isDerivativeTitle(title: String): Boolean {
        if (title.isBlank()) return false
        val lowered = title.lowercase(Locale.ROOT)
        return DERIVATIVE_KEYWORDS.any { lowered.contains(it) }
    }

    // ---------- Decay Math ----------

    fun decayFactor(lastUpdatedMs: Long, nowMs: Long, halfLifeDays: Double = LONG_TERM_HALF_LIFE_DAYS): Double {
        if (lastUpdatedMs <= 0L || nowMs <= lastUpdatedMs) return 1.0
        val ageDays = (nowMs - lastUpdatedMs) / MS_PER_DAY
        return exp(-LN2 * ageDays / halfLifeDays)
    }

    fun decayedScore(entry: AffinityEntry?, nowMs: Long, halfLifeDays: Double = LONG_TERM_HALF_LIFE_DAYS): Double {
        if (entry == null) return 0.0
        return entry.score * decayFactor(entry.lastUpdatedMs, nowMs, halfLifeDays)
    }

    private fun updateAffinityMap(
        map: MutableMap<String, AffinityEntry>,
        key: String,
        displayName: String,
        delta: Double,
        nowMs: Long,
        isPlay: Boolean = false,
        isSkip: Boolean = false,
        isLike: Boolean = false
    ) {
        if (key.isBlank() || delta == 0.0) return
        val entry = map.getOrPut(key) { AffinityEntry(displayName = displayName, lastUpdatedMs = nowMs) }
        val decayed = entry.score * decayFactor(entry.lastUpdatedMs, nowMs)
        // Soft saturation: prevents one entity from growing unboundedly while preserving ranking differences
        val updated = (decayed + delta).coerceIn(-12.0, 24.0)
        entry.score = updated
        if (displayName.isNotBlank() && entry.displayName.isBlank()) {
            entry.displayName = displayName
        } else if (displayName.isNotBlank() && displayName.length > entry.displayName.length) {
            entry.displayName = displayName
        }
        if (isPlay) entry.plays++
        if (isSkip) entry.skips++
        if (isLike) entry.likes++
        entry.lastUpdatedMs = nowMs
    }

    private fun updateBucketAffinity(
        buckets: MutableMap<String, MutableMap<String, Double>>,
        bucket: TimeBucket,
        key: String,
        delta: Double
    ) {
        if (key.isBlank() || delta <= 0.0) return
        val inner = buckets.getOrPut(bucket.name) { HashMap() }
        inner[key] = ((inner[key] ?: 0.0) + delta).coerceAtMost(25.0)
    }

    // ---------- Signal Ingestion ----------

    /**
     * Computes a nuanced implicit/explicit feedback delta in [-1.5, +3.5].
     */
    fun computeSignalWeight(input: SignalInput): Double {
        var weight = 0.0
        if (input.liked) weight += 3.0
        if (input.addedToPlaylist) weight += 2.6
        if (input.shared) weight += 2.4
        if (input.replayed) weight += 2.2

        val listenRatio = if (input.durationSec > 0 && input.listenSec > 0) {
            (input.listenSec.toDouble() / input.durationSec.toDouble()).coerceIn(0.0, 1.5)
        } else {
            0.0
        }

        when {
            input.completed || listenRatio >= 0.85 -> weight += 1.8
            input.skipped -> {
                val skipSec = if (input.skipTimeSec > 0) input.skipTimeSec else input.listenSec
                weight += when {
                    skipSec < 15L && !input.liked -> -1.25
                    skipSec in 15L..30L && !input.liked -> -0.35
                    listenRatio >= 0.5 -> 0.85
                    else -> -0.60
                }
            }
            listenRatio >= 0.5 -> weight += 0.90
            input.listenSec >= 30L -> weight += 0.35
        }

        return weight.coerceIn(-1.5, 4.5)
    }

    /**
     * Applies a playback or explicit user signal to [profile] in place.
     */
    fun applySignal(profile: TasteProfile, input: SignalInput) {
        if (input.songId.isBlank()) return
        val nowMs = input.timestampMs
        val delta = computeSignalWeight(input)
        val bucket = TimeBucket.fromHour(input.hourOfDay)
        val record = profile.songs.getOrPut(input.songId) { SongSignalRecord(songId = input.songId) }

        val cleanTitle = safeText(input.title).trim()
        if (cleanTitle.isNotBlank()) record.title = cleanTitle

        val normalizedArtists = input.artistNames
            .map { safeText(it).trim() }
            .filter { it.isNotBlank() }

        val primaryDisplay = normalizedArtists.firstOrNull().orEmpty()
        val primaryKey = SongTextUtils.normalizeArtist(primaryDisplay)

        if (primaryDisplay.isNotBlank() && record.primaryArtist.isBlank()) {
            record.primaryArtist = primaryDisplay
            record.primaryArtistKey = primaryKey
        }
        if (!input.primaryArtistId.isNullOrBlank()) {
            record.primaryArtistId = input.primaryArtistId
            if (primaryKey.isNotBlank()) {
                profile.artistIds[primaryKey] = input.primaryArtistId
            }
        }

        val allArtistKeys = normalizedArtists
            .map { SongTextUtils.normalizeArtist(it) }
            .filter { it.isNotBlank() }
            .distinct()
        if (allArtistKeys.isNotEmpty()) {
            val merged = (record.artistKeys + allArtistKeys).distinct()
            record.artistKeys = merged.toMutableList()
        }

        val lang = normalizeLanguage(input.language)
        if (lang.isNotBlank()) record.language = lang

        val yearStr = input.year.trim().take(4)
        if (yearStr.isNotBlank()) record.year = yearStr

        if (!input.albumId.isNullOrBlank()) record.albumId = input.albumId
        if (input.label.isNotBlank()) record.label = input.label.trim().lowercase(Locale.ROOT)
        if (input.imageUrl.isNotBlank()) record.imageUrl = input.imageUrl

        val moods = extractMoodTags(record.title, extra = record.label)
        if (moods.isNotEmpty()) {
            record.moodTags = (record.moodTags + moods).distinct().toMutableList()
        }

        val isFastSkip = input.skipped && !input.completed &&
            (if (input.skipTimeSec > 0) input.skipTimeSec else input.listenSec) < 15L &&
            !input.liked && !input.addedToPlaylist

        val isPlay = input.completed || input.listenSec >= 15L || input.replayed
        if (isPlay) {
            record.playCount++
            record.lastPlayedMs = nowMs
            record.timeBucketPlays[bucket.name] = (record.timeBucketPlays[bucket.name] ?: 0) + 1
        }
        if (input.completed) record.completeCount++
        if (input.skipped) {
            record.skipCount++
            record.lastSkippedMs = nowMs
        }
        if (isFastSkip) record.fastSkipCount++
        if (input.replayed) record.replayCount++
        if (input.liked) record.liked = true
        if (input.addedToPlaylist) record.addedToPlaylist = true
        if (input.shared) record.shared = true
        if (input.listenSec > 0) record.totalListenSec += input.listenSec

        val decayedSongScore = record.implicitScore * decayFactor(
            max(record.lastPlayedMs, record.lastSkippedMs),
            nowMs
        )
        record.implicitScore = (decayedSongScore + delta).coerceIn(-6.0, 12.0)

        // Update entity affinity maps
        val effectiveArtists = if (allArtistKeys.isNotEmpty()) {
            allArtistKeys.zip(normalizedArtists.ifEmpty { listOf(primaryDisplay) })
        } else if (record.primaryArtistKey.isNotBlank()) {
            listOf(record.primaryArtistKey to record.primaryArtist)
        } else {
            emptyList()
        }

        effectiveArtists.forEachIndexed { idx, (key, disp) ->
            // Primary artist receives full weight; featured artists receive 55%
            val artistDelta = if (idx == 0) delta else delta * 0.55
            updateAffinityMap(
                profile.artists, key, disp, artistDelta, nowMs,
                isPlay = isPlay, isSkip = isFastSkip, isLike = input.liked
            )
            if (artistDelta > 0) {
                updateBucketAffinity(profile.timeBucketArtists, bucket, key, artistDelta)
            }
        }

        if (record.language.isNotBlank()) {
            updateAffinityMap(
                profile.languages, record.language, record.language.replaceFirstChar { it.uppercase() },
                delta * 0.75, nowMs, isPlay = isPlay, isSkip = isFastSkip, isLike = input.liked
            )
            if (delta > 0) {
                updateBucketAffinity(profile.timeBucketLanguages, bucket, record.language, delta * 0.75)
            }
        }

        val era = eraBucket(record.year)
        if (era.isNotBlank()) {
            updateAffinityMap(
                profile.eras, era, era, delta * 0.5, nowMs,
                isPlay = isPlay, isSkip = isFastSkip, isLike = input.liked
            )
        }

        record.albumId?.takeIf { it.isNotBlank() }?.let { albumId ->
            updateAffinityMap(
                profile.albums, albumId, "", delta * 0.45, nowMs,
                isPlay = isPlay, isSkip = isFastSkip, isLike = input.liked
            )
        }

        if (record.label.isNotBlank()) {
            updateAffinityMap(
                profile.labels, record.label, record.label, delta * 0.3, nowMs,
                isPlay = isPlay, isSkip = isFastSkip, isLike = input.liked
            )
        }

        record.moodTags.forEach { mood ->
            updateAffinityMap(
                profile.moods, mood, mood.replaceFirstChar { it.uppercase() },
                delta * 0.55, nowMs, isPlay = isPlay, isSkip = isFastSkip, isLike = input.liked
            )
            if (delta > 0) {
                updateBucketAffinity(profile.timeBucketMoods, bucket, mood, delta * 0.55)
            }
        }

        profile.totalInteractions++
        profile.lastUpdatedMs = nowMs
        pruneProfile(profile, nowMs)
    }

    /**
     * Records song metadata (artist ID, language, year, album, label, mood tags) without altering
     * play/skip scores — useful when a song is loaded or viewed so entity links stay accurate.
     */
    fun recordSongMetadata(profile: TasteProfile, song: SongResponse.Song, nowMs: Long = System.currentTimeMillis()) {
        val songId = song.id ?: return
        val record = profile.songs.getOrPut(songId) { SongSignalRecord(songId = songId) }
        val title = songTitle(song)
        if (title.isNotBlank()) record.title = title

        val primaryArtistObj = song.artists?.primary?.firstOrNull()
        val primaryName = safeText(primaryArtistObj?.name).ifBlank { primaryArtistName(song) }
        val primaryKey = SongTextUtils.normalizeArtist(primaryName)
        if (primaryName.isNotBlank()) {
            record.primaryArtist = primaryName
            record.primaryArtistKey = primaryKey
        }
        val artistId = primaryArtistObj?.id
        if (!artistId.isNullOrBlank()) {
            record.primaryArtistId = artistId
            if (primaryKey.isNotBlank()) {
                profile.artistIds[primaryKey] = artistId
            }
        }

        song.artists?.primary?.forEach { artist ->
            val name = safeText(artist?.name)
            val id = artist?.id
            val key = SongTextUtils.normalizeArtist(name)
            if (key.isNotBlank() && !id.isNullOrBlank()) {
                profile.artistIds[key] = id
            }
        }

        val allKeys = allArtistNames(song).map { SongTextUtils.normalizeArtist(it) }.filter { it.isNotBlank() }.distinct()
        if (allKeys.isNotEmpty()) {
            record.artistKeys = (record.artistKeys + allKeys).distinct().toMutableList()
        }

        val lang = normalizeLanguage(song.language)
        if (lang.isNotBlank()) record.language = lang

        val yearStr = song.year?.trim()?.take(4).orEmpty()
        if (yearStr.isNotBlank()) record.year = yearStr

        song.album?.id?.takeIf { it.isNotBlank() }?.let { record.albumId = it }
        song.label?.takeIf { it.isNotBlank() }?.let { record.label = it.trim().lowercase(Locale.ROOT) }
        song.image?.lastOrNull()?.url?.takeIf { it.isNotBlank() }?.let { record.imageUrl = it }

        val albumName = safeText(song.album?.name)
        val moods = extractMoodTags(title, albumName, record.label)
        if (moods.isNotEmpty()) {
            record.moodTags = (record.moodTags + moods).distinct().toMutableList()
        }

        profile.lastUpdatedMs = max(profile.lastUpdatedMs, nowMs)
    }

    /**
     * Reverses explicit favorite boost if the user unlikes a song.
     */
    fun applyUnlike(profile: TasteProfile, songId: String, nowMs: Long = System.currentTimeMillis()) {
        val record = profile.songs[songId] ?: return
        if (!record.liked) return
        record.liked = false
        record.implicitScore = (record.implicitScore - 2.0).coerceAtLeast(-6.0)
        if (record.primaryArtistKey.isNotBlank()) {
            updateAffinityMap(profile.artists, record.primaryArtistKey, record.primaryArtist, -1.5, nowMs)
        }
        if (record.language.isNotBlank()) {
            updateAffinityMap(profile.languages, record.language, record.language, -0.8, nowMs)
        }
        profile.lastUpdatedMs = nowMs
    }

    /**
     * One-time idempotent bootstrap from pre-existing Melodify history, favorites, and user libraries
     * so existing users immediately get deeply personalized recommendations.
     */
    fun bootstrapFromExistingData(
        profile: TasteProfile,
        songHistory: List<SongHistoryItem>,
        favoriteSongs: List<SongHistoryItem>,
        savedLibraries: SavedLibraries?,
        defaultHourOfDay: Int = 12,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (profile.bootstrapped) return

        // Older history items decay gracefully by position
        songHistory.take(60).forEachIndexed { idx, item ->
            val id = item.id?.takeIf { it.isNotBlank() } ?: return@forEachIndexed
            val recencyMs = item.timestamp.takeIf { it > 0L } ?: (nowMs - idx * 3_600_000L * 4)
            applySignal(
                profile,
                SignalInput(
                    songId = id,
                    title = item.title.orEmpty(),
                    artistNames = listOfNotNull(item.artist?.takeIf { it.isNotBlank() && !it.equals("Unknown", true) }),
                    imageUrl = item.imageUrl.orEmpty(),
                    listenSec = if (idx < 15) 120L else 60L,
                    completed = idx < 10,
                    hourOfDay = defaultHourOfDay,
                    timestampMs = recencyMs
                )
            )
        }

        favoriteSongs.take(60).forEachIndexed { idx, item ->
            val id = item.id?.takeIf { it.isNotBlank() } ?: return@forEachIndexed
            val recencyMs = item.timestamp.takeIf { it > 0L } ?: (nowMs - idx * 3_600_000L * 6)
            applySignal(
                profile,
                SignalInput(
                    songId = id,
                    title = item.title.orEmpty(),
                    artistNames = listOfNotNull(item.artist?.takeIf { it.isNotBlank() && !it.equals("Unknown", true) }),
                    imageUrl = item.imageUrl.orEmpty(),
                    liked = true,
                    hourOfDay = defaultHourOfDay,
                    timestampMs = recencyMs
                )
            )
        }

        savedLibraries?.lists?.filterNotNull()
            ?.filter { it.isCreatedByUser && it.id != "liked_songs" }
            ?.take(10)
            ?.forEach { library ->
                library.songs?.filterNotNull()?.take(25)?.forEach { s ->
                    val id = s.id?.takeIf { it.isNotBlank() } ?: return@forEach
                    applySignal(
                        profile,
                        SignalInput(
                            songId = id,
                            title = s.title.orEmpty(),
                            artistNames = listOfNotNull(s.description?.takeIf { it.isNotBlank() && !it.equals("Unknown", true) }),
                            imageUrl = s.image.orEmpty(),
                            addedToPlaylist = true,
                            hourOfDay = defaultHourOfDay,
                            timestampMs = nowMs - 86_400_000L
                        )
                    )
                }
            }

        profile.bootstrapped = true
        profile.lastUpdatedMs = nowMs
    }

    fun markRecommended(profile: TasteProfile, songIds: Collection<String>, nowMs: Long = System.currentTimeMillis()) {
        for (id in songIds) {
            if (id.isNotBlank()) {
                profile.recentlyRecommendedAt[id] = nowMs
            }
        }
        if (profile.recentlyRecommendedAt.size > MAX_RECENT_RECOMMENDED) {
            val sorted = profile.recentlyRecommendedAt.entries.sortedBy { it.value }
            val toDrop = profile.recentlyRecommendedAt.size - MAX_RECENT_RECOMMENDED
            for (i in 0 until toDrop) {
                profile.recentlyRecommendedAt.remove(sorted[i].key)
            }
        }
    }

    private fun pruneProfile(profile: TasteProfile, nowMs: Long) {
        if (profile.songs.size > MAX_TRACKED_SONGS) {
            val keep = profile.songs.values
                .sortedByDescending { rec ->
                    val importance = (if (rec.liked) 10.0 else 0.0) +
                        (if (rec.addedToPlaylist) 8.0 else 0.0) +
                        abs(rec.implicitScore) +
                        rec.playCount * 0.5
                    val recency = decayFactor(max(rec.lastPlayedMs, rec.lastSkippedMs), nowMs, 30.0)
                    importance * recency
                }
                .take(MAX_TRACKED_SONGS)
                .map { it.songId }
                .toHashSet()
            profile.songs.keys.retainAll(keep)
        }

        pruneAffinityMap(profile.artists, nowMs)
        pruneAffinityMap(profile.languages, nowMs)
        pruneAffinityMap(profile.eras, nowMs)
        pruneAffinityMap(profile.albums, nowMs)
        pruneAffinityMap(profile.labels, nowMs)
        pruneAffinityMap(profile.moods, nowMs)
    }

    private fun pruneAffinityMap(map: MutableMap<String, AffinityEntry>, nowMs: Long) {
        if (map.size <= MAX_AFFINITY_ENTRIES) return
        val keep = map.entries
            .sortedByDescending { abs(decayedScore(it.value, nowMs)) }
            .take(MAX_AFFINITY_ENTRIES)
            .map { it.key }
            .toHashSet()
        map.keys.retainAll(keep)
    }

    // ---------- Exclusion Set Builder ----------

    fun buildExcludedIds(
        profile: TasteProfile,
        nowMs: Long,
        seedSongId: String? = null,
        activeSongId: String? = null,
        queueIds: Collection<String> = emptyList(),
        recentHistoryIds: Collection<String> = emptyList(),
        mode: RecommendationMode = RecommendationMode.AUTOPLAY
    ): Set<String> {
        val excluded = HashSet<String>()
        seedSongId?.takeIf { it.isNotBlank() }?.let { excluded.add(it) }
        activeSongId?.takeIf { it.isNotBlank() }?.let { excluded.add(it) }
        queueIds.forEach { if (it.isNotBlank()) excluded.add(it) }

        // Avoid repeating very recent plays
        val historyLimit = if (mode == RecommendationMode.AUTOPLAY) 25 else 15
        recentHistoryIds.take(historyLimit).forEach { if (it.isNotBlank()) excluded.add(it) }

        // Exclude songs within recommendation cooldown or fast-skip cooldown
        val recCooldown = if (mode == RecommendationMode.AUTOPLAY) {
            RECOMMENDATION_COOLDOWN_MS
        } else {
            RECOMMENDATION_COOLDOWN_MS / 2
        }
        for ((id, ts) in profile.recentlyRecommendedAt) {
            if (nowMs - ts < recCooldown) excluded.add(id)
        }

        for ((id, rec) in profile.songs) {
            if (rec.fastSkipCount > 0 && nowMs - rec.lastSkippedMs < FAST_SKIP_COOLDOWN_MS) {
                excluded.add(id)
            } else if (rec.playCount > 0 && nowMs - rec.lastPlayedMs < REPLAY_EXCLUSION_MS) {
                excluded.add(id)
            }
        }

        return excluded
    }

    // ---------- Seed Planning ----------

    fun buildHomeSeedPlan(
        profile: TasteProfile,
        songHistory: List<SongHistoryItem>,
        favoriteSongs: List<SongHistoryItem>,
        hourOfDay: Int,
        nowMs: Long = System.currentTimeMillis(),
        rotationSlot: Int = ((nowMs / (1000L * 60L * 20L)) % 1000L).toInt()
    ): SeedPlan {
        val bucket = TimeBucket.fromHour(hourOfDay)

        // 1. Choose primary seed from positively-engaged recent songs (skipping fast-skipped tracks!)
        val positiveRecent = profile.songs.values
            .filter { rec ->
                rec.songId.isNotBlank() &&
                    rec.fastSkipCount == 0 &&
                    (rec.implicitScore >= 0.4 || rec.liked || rec.completeCount > 0 || rec.playCount > 0)
            }
            .sortedByDescending { rec ->
                val recency = decayFactor(rec.lastPlayedMs, nowMs, SHORT_TERM_HALF_LIFE_DAYS)
                val engagement = (rec.implicitScore.coerceAtLeast(0.2)) +
                    (if (rec.liked) 1.5 else 0.0) +
                    (if (rec.replayCount > 0) 1.2 else 0.0) +
                    (if (rec.completeCount > 0) 1.0 else 0.0)
                engagement * (0.4 + 0.6 * recency)
            }

        val primaryRecord = positiveRecent.firstOrNull()
        val primaryId = primaryRecord?.songId
            ?: songHistory.firstOrNull()?.id
            ?: favoriteSongs.firstOrNull()?.id
        val primaryTitle = primaryRecord?.title?.takeIf { it.isNotBlank() }
            ?: songHistory.firstOrNull()?.title
            ?: favoriteSongs.firstOrNull()?.title
        val primaryArtist = primaryRecord?.primaryArtist?.takeIf { it.isNotBlank() }
            ?: songHistory.firstOrNull()?.artist
            ?: favoriteSongs.firstOrNull()?.artist

        // 2. Choose secondary seed with a DIFFERENT primary artist for rich taste blending
        val primaryArtistKey = SongTextUtils.normalizeArtist(primaryArtist.orEmpty())
        val favoriteCandidates = favoriteSongs.filter { fav ->
            val id = fav.id ?: return@filter false
            id != primaryId && SongTextUtils.normalizeArtist(fav.artist.orEmpty()) != primaryArtistKey
        }
        val secondaryFromHistory = positiveRecent.drop(1).filter { rec ->
            rec.songId != primaryId &&
                (primaryArtistKey.isBlank() || rec.primaryArtistKey != primaryArtistKey)
        }

        val secondaryId: String?
        val secondaryTitle: String?
        val secondaryArtist: String?
        if (favoriteCandidates.isNotEmpty()) {
            val pick = favoriteCandidates[abs(rotationSlot) % favoriteCandidates.size]
            secondaryId = pick.id
            secondaryTitle = pick.title
            secondaryArtist = pick.artist
        } else if (secondaryFromHistory.isNotEmpty()) {
            val pick = secondaryFromHistory[abs(rotationSlot) % secondaryFromHistory.size]
            secondaryId = pick.songId
            secondaryTitle = pick.title
            secondaryArtist = pick.primaryArtist
        } else {
            secondaryId = null
            secondaryTitle = null
            secondaryArtist = null
        }

        // 3. Top affinity artist (distinct from primary seed if possible, with known artist ID)
        val topArtists = profile.artists.entries
            .map { (k, entry) -> Triple(k, entry, decayedScore(entry, nowMs)) }
            .filter { it.third > 0.5 }
            .sortedByDescending { it.third }

        val chosenArtistEntry = topArtists.firstOrNull { it.first != primaryArtistKey && profile.artistIds.containsKey(it.first) }
            ?: topArtists.firstOrNull { profile.artistIds.containsKey(it.first) }
            ?: topArtists.firstOrNull()

        val topArtistName = chosenArtistEntry?.second?.displayName?.takeIf { it.isNotBlank() }
        val topArtistId = chosenArtistEntry?.first?.let { profile.artistIds[it] }

        // 4. Preferred language (blending global + time-of-day histogram)
        val preferredLanguage = resolvePreferredLanguage(profile, bucket, nowMs)

        // 5. Context mood & search query tailored to time of day + taste
        val bucketMood = profile.timeBucketMoods[bucket.name]
            ?.maxByOrNull { it.value }
            ?.key
            ?: profile.moods.entries
                .maxByOrNull { decayedScore(it.value, nowMs) }
                ?.takeIf { decayedScore(it.value, nowMs) > 0.8 }
                ?.key
            ?: TIME_BUCKET_DEFAULT_MOODS[bucket]?.get(abs(rotationSlot) % (TIME_BUCKET_DEFAULT_MOODS[bucket]?.size ?: 1))

        val contextHints = TIME_BUCKET_SEARCH_HINTS[bucket].orEmpty()
        val chosenHint = if (contextHints.isNotEmpty()) contextHints[abs(rotationSlot) % contextHints.size] else "hits"
        val contextQuery = listOfNotNull(
            preferredLanguage?.takeIf { it.isNotBlank() },
            bucketMood?.takeIf { it.isNotBlank() && !chosenHint.contains(it, true) },
            chosenHint
        ).joinToString(" ").trim()

        // 6. Discovery query: top era or fresh artist exploration
        val topEra = profile.eras.entries
            .maxByOrNull { decayedScore(it.value, nowMs) }
            ?.takeIf { decayedScore(it.value, nowMs) > 0.8 }
            ?.key
        val discoveryQuery = listOfNotNull(
            preferredLanguage?.takeIf { it.isNotBlank() },
            topEra ?: "new hits",
            if (bucketMood != null) "$bucketMood songs" else "trending songs"
        ).joinToString(" ").trim()

        val (title, subtitle) = buildFeedHeading(
            bucket = bucket,
            primaryArtist = primaryArtist,
            secondaryArtist = secondaryArtist,
            topArtistName = topArtistName,
            preferredLanguage = preferredLanguage,
            mood = bucketMood,
            hasHistory = !primaryId.isNullOrBlank()
        )

        return SeedPlan(
            primarySeedSongId = primaryId,
            primarySeedTitle = primaryTitle,
            primarySeedArtist = primaryArtist,
            secondarySeedSongId = secondaryId,
            secondarySeedTitle = secondaryTitle,
            secondarySeedArtist = secondaryArtist,
            topArtistId = topArtistId,
            topArtistName = topArtistName,
            preferredLanguage = preferredLanguage,
            contextQuery = contextQuery.ifBlank { null },
            contextMood = bucketMood,
            discoveryQuery = discoveryQuery.ifBlank { null },
            feedTitle = title,
            feedSubtitle = subtitle
        )
    }

    fun buildAutoplaySecondarySeed(
        profile: TasteProfile,
        currentSeedSong: SongResponse.Song,
        nowMs: Long = System.currentTimeMillis()
    ): String? {
        val currentId = currentSeedSong.id ?: return null
        val currentLang = normalizeLanguage(currentSeedSong.language)
        val currentArtistKey = SongTextUtils.normalizeArtist(primaryArtistName(currentSeedSong))

        // Pick a recently completed/liked song in the same language (or any if unknown) from a different artist
        return profile.songs.values
            .filter { rec ->
                rec.songId != currentId &&
                    rec.fastSkipCount == 0 &&
                    rec.primaryArtistKey != currentArtistKey &&
                    (rec.implicitScore >= 1.2 || rec.liked || rec.completeCount > 0) &&
                    (currentLang.isBlank() || rec.language.isBlank() || rec.language == currentLang)
            }
            .sortedByDescending { rec ->
                val recency = decayFactor(rec.lastPlayedMs, nowMs, SHORT_TERM_HALF_LIFE_DAYS)
                rec.implicitScore * (0.3 + 0.7 * recency)
            }
            .firstOrNull()
            ?.songId
    }

    private fun resolvePreferredLanguage(profile: TasteProfile, bucket: TimeBucket, nowMs: Long): String? {
        val candidates = HashMap<String, Double>()
        profile.languages.forEach { (lang, entry) ->
            val score = decayedScore(entry, nowMs)
            if (score > 0.2) candidates[lang] = score
        }
        profile.timeBucketLanguages[bucket.name]?.forEach { (lang, bucketScore) ->
            candidates[lang] = (candidates[lang] ?: 0.0) + bucketScore * 0.45
        }
        return candidates.maxByOrNull { it.value }?.key
    }

    private fun buildFeedHeading(
        bucket: TimeBucket,
        primaryArtist: String?,
        secondaryArtist: String?,
        topArtistName: String?,
        preferredLanguage: String?,
        mood: String?,
        hasHistory: Boolean
    ): Pair<String, String> {
        if (!hasHistory) {
            return "Recommended For You" to "${bucket.label} curated picks"
        }

        val cleanPrimary = primaryArtist?.takeIf { it.isNotBlank() && !it.equals("Unknown", true) }
        val cleanSecondary = secondaryArtist?.takeIf {
            it.isNotBlank() && !it.equals("Unknown", true) && !it.equals(cleanPrimary, true)
        }
        val cleanTop = topArtistName?.takeIf {
            it.isNotBlank() && !it.equals("Unknown", true) && !it.equals(cleanPrimary, true)
        }

        val subtitle = when {
            cleanPrimary != null && cleanSecondary != null ->
                "Inspired by $cleanPrimary, $cleanSecondary & more"
            cleanPrimary != null && cleanTop != null ->
                "Tailored from $cleanPrimary & $cleanTop"
            cleanPrimary != null && !mood.isNullOrBlank() ->
                "${bucket.label} $mood mix • Based on $cleanPrimary"
            cleanPrimary != null ->
                "Because you listened to $cleanPrimary"
            !preferredLanguage.isNullOrBlank() && !mood.isNullOrBlank() ->
                "${bucket.label} ${preferredLanguage.replaceFirstChar { it.uppercase() }} $mood mix"
            else ->
                "${bucket.label} picks tailored to your taste"
        }

        val title = when (bucket) {
            TimeBucket.LATE_NIGHT -> "Made For Tonight"
            TimeBucket.MORNING -> "Recommended For You"
            TimeBucket.AFTERNOON -> "Recommended For You"
            TimeBucket.EVENING -> "Your Evening Mix"
        }

        return title to subtitle
    }

    // ---------- Multi-Factor Scoring ----------

    fun scoreAndRankCandidates(
        batches: List<CandidateBatch>,
        profile: TasteProfile,
        excludedIds: Set<String>,
        mode: RecommendationMode,
        limit: Int,
        seedSong: SongResponse.Song? = null,
        hourOfDay: Int = 12,
        nowMs: Long = System.currentTimeMillis()
    ): List<ScoredCandidate> {
        if (batches.isEmpty() || limit <= 0) return emptyList()

        val bucket = TimeBucket.fromHour(hourOfDay)
        val userPrefersDerivatives = profile.moods.keys.any { it == "acoustic" || it == "lofi" } &&
            profile.songs.values.count { isDerivativeTitle(it.title) && it.implicitScore > 0.5 } >= 3

        val seedLanguage = seedSong?.let { normalizeLanguage(it.language) }.orEmpty()
        val seedEra = seedSong?.let { eraBucket(it.year) }.orEmpty()
        val seedDuration = seedSong?.duration ?: 0.0
        val seedArtists = seedSong?.let { allArtistNames(it).map { n -> SongTextUtils.normalizeArtist(n) }.toSet() } ?: emptySet()
        val seedMoods = seedSong?.let { extractMoodTags(songTitle(it), safeText(it.album?.name), it.label.orEmpty()) } ?: emptySet()

        // Normalize language dominance so strong monolingual listeners don't get jolted by unrelated languages
        val maxLangScore = profile.languages.values.maxOfOrNull { decayedScore(it, nowMs).coerceAtLeast(0.0) } ?: 0.0
        val maxArtistScore = profile.artists.values.maxOfOrNull { decayedScore(it, nowMs).coerceAtLeast(0.0) } ?: 0.0

        // Merge candidates across batches to track cross-source consensus!
        class MergedCandidate(
            val song: SongResponse.Song,
            val sources: MutableSet<CandidateSource> = LinkedHashSet(),
            val seedIds: MutableSet<String> = HashSet(),
            var bestSourcePrior: Double = 0.0,
            var primarySource: CandidateSource = CandidateSource.TRENDING_FALLBACK
        )

        val mergedById = LinkedHashMap<String, MergedCandidate>()
        for (batch in batches) {
            for ((idx, song) in batch.songs.withIndex()) {
                val id = song.id ?: continue
                if (excludedIds.contains(id)) continue
                if (!isPlayableTrack(song)) continue

                // Preserve mild rank decay within each source batch
                val rankFactor = 1.0 - min(0.32, idx * 0.012)
                val effectivePrior = batch.source.priorWeight * rankFactor

                val existing = mergedById[id]
                if (existing == null) {
                    val mc = MergedCandidate(
                        song = song,
                        bestSourcePrior = effectivePrior,
                        primarySource = batch.source
                    )
                    mc.sources.add(batch.source)
                    batch.seedId?.let { mc.seedIds.add(it) }
                    mergedById[id] = mc
                } else {
                    existing.sources.add(batch.source)
                    batch.seedId?.let { existing.seedIds.add(it) }
                    if (effectivePrior > existing.bestSourcePrior) {
                        existing.bestSourcePrior = effectivePrior
                        existing.primarySource = batch.source
                    }
                }
            }
        }

        if (mergedById.isEmpty()) return emptyList()

        // Deduplicate by normalized trackKey keeping highest prior / playCount
        val dedupedByTrackKey = LinkedHashMap<String, MergedCandidate>()
        for (mc in mergedById.values) {
            val key = SongTextUtils.trackKey(songTitle(mc.song), primaryArtistName(mc.song))
            val mapKey = key.ifBlank { mc.song.id ?: continue }
            val existing = dedupedByTrackKey[mapKey]
            if (existing == null) {
                dedupedByTrackKey[mapKey] = mc
            } else {
                val incomingBetter = mc.sources.size > existing.sources.size ||
                    (mc.sources.size == existing.sources.size && mc.bestSourcePrior > existing.bestSourcePrior) ||
                    (mc.bestSourcePrior == existing.bestSourcePrior && (mc.song.playCount ?: 0) > (existing.song.playCount ?: 0))
                if (incomingBetter) {
                    mc.sources.addAll(existing.sources)
                    mc.seedIds.addAll(existing.seedIds)
                    dedupedByTrackKey[mapKey] = mc
                } else {
                    existing.sources.addAll(mc.sources)
                    existing.seedIds.addAll(mc.seedIds)
                }
            }
        }

        val scored = dedupedByTrackKey.values.map { mc ->
            val song = mc.song
            val title = songTitle(song)
            val artists = allArtistNames(song).map { SongTextUtils.normalizeArtist(it) }.filter { it.isNotBlank() }
            val primaryArtistKey = artists.firstOrNull().orEmpty()
            val lang = normalizeLanguage(song.language)
            val era = eraBucket(song.year)
            val moods = extractMoodTags(title, safeText(song.album?.name), song.label.orEmpty())
            val record = profile.songs[song.id]
            val consensusCount = max(mc.sources.size, mc.seedIds.size)

            // 1. Source prior
            val sourcePrior = mc.bestSourcePrior * if (mode == RecommendationMode.AUTOPLAY) 30.0 else 24.0

            // 2. Artist affinity (normalized via tanh for robustness)
            var rawArtistAff = 0.0
            artists.forEachIndexed { idx, key ->
                val weight = if (idx == 0) 1.0 else 0.55
                val entry = profile.artists[key]
                rawArtistAff += decayedScore(entry, nowMs) * weight
                val bucketBonus = (profile.timeBucketArtists[bucket.name]?.get(key) ?: 0.0) * 0.15 * weight
                rawArtistAff += bucketBonus
            }
            var artistAffinity = if (maxArtistScore > 0.1) {
                tanh(rawArtistAff / max(4.0, maxArtistScore * 0.65)) * 18.0
            } else {
                0.0
            }
            // In autoplay, mild cohesion bonus for collaborating/seed artist (without dominating)
            if (mode == RecommendationMode.AUTOPLAY && artists.any { it in seedArtists }) {
                artistAffinity += 5.0
            }

            // 3. Language affinity
            var languageAffinity = 0.0
            if (lang.isNotBlank()) {
                if (seedLanguage.isNotBlank()) {
                    languageAffinity += if (lang == seedLanguage) {
                        if (mode == RecommendationMode.AUTOPLAY) 16.0 else 7.0
                    } else {
                        if (mode == RecommendationMode.AUTOPLAY) -8.0 else 0.0
                    }
                }
                val langScore = decayedScore(profile.languages[lang], nowMs)
                val bucketLang = profile.timeBucketLanguages[bucket.name]?.get(lang) ?: 0.0
                if (maxLangScore > 0.5) {
                    val ratio = ((langScore + bucketLang * 0.35) / maxLangScore).coerceIn(-1.0, 1.3)
                    languageAffinity += ratio * 11.0
                    if (langScore <= 0.0 && maxLangScore > 3.5 && lang != seedLanguage) {
                        languageAffinity -= 6.0
                    }
                }
            }

            // 4. Era affinity
            var eraAffinity = 0.0
            if (era.isNotBlank()) {
                val eraScore = decayedScore(profile.eras[era], nowMs)
                eraAffinity += tanh(eraScore / 4.0) * 6.5
                if (seedEra.isNotBlank() && era == seedEra) {
                    eraAffinity += if (mode == RecommendationMode.AUTOPLAY) 4.5 else 2.0
                }
            }

            // 5. Mood similarity
            var moodSimilarity = 0.0
            if (moods.isNotEmpty()) {
                if (seedMoods.isNotEmpty()) {
                    val overlap = moods.intersect(seedMoods).size.toDouble()
                    val union = moods.union(seedMoods).size.toDouble()
                    moodSimilarity += (overlap / union) * 11.0
                }
                val bucketMoodMap = profile.timeBucketMoods[bucket.name]
                moods.forEach { mood ->
                    moodSimilarity += tanh(decayedScore(profile.moods[mood], nowMs) / 3.0) * 3.0
                    val bScore = bucketMoodMap?.get(mood) ?: 0.0
                    moodSimilarity += tanh(bScore / 4.0) * 2.0
                }
                moodSimilarity = moodSimilarity.coerceIn(-4.0, 14.0)
            }

            // 6. Cross-source / multi-seed consensus boost (huge signal of true relevance!)
            val consensusBoost = when {
                consensusCount >= 3 -> 16.0
                consensusCount == 2 -> 10.5
                else -> 0.0
            }

            // 7. Popularity quality prior (smoothed log scale)
            val plays = song.playCount ?: 0
            val popularityPrior = if (plays > 0) {
                (ln(plays.toDouble() + 1.0) * 0.65).coerceAtMost(10.5)
            } else {
                2.5
            }

            // 8. Freshness boost for recent releases in home feed / discovery
            val releaseYear = song.year?.trim()?.take(4)?.toIntOrNull()
            val freshnessBoost = if (releaseYear != null && releaseYear >= 2024 && mode != RecommendationMode.AUTOPLAY) {
                ((releaseYear - 2023) * 1.4).coerceAtMost(4.5)
            } else {
                0.0
            }

            // 9. Duration cohesion (autoplay feels smoother when durations match)
            val durationCohesion = if (mode == RecommendationMode.AUTOPLAY && seedDuration > 30.0 && (song.duration ?: 0.0) > 30.0) {
                val diff = abs((song.duration ?: seedDuration) - seedDuration)
                when {
                    diff <= 45.0 -> 3.0
                    diff <= 90.0 -> 1.5
                    diff >= 210.0 -> -2.5
                    else -> 0.0
                }
            } else {
                0.0
            }

            // 10. Exploration bonus for high-quality fresh artists not heavily rotated yet
            val artistEntry = profile.artists[primaryArtistKey]
            val isFreshArtist = primaryArtistKey.isNotBlank() && (artistEntry == null || artistEntry.plays <= 1)
            val isExploration = isFreshArtist &&
                (mc.primarySource == CandidateSource.DISCOVERY_SEARCH ||
                    mc.primarySource == CandidateSource.CONTEXT_MOOD_SEARCH ||
                    (mc.primarySource == CandidateSource.SONG_SUGGESTIONS && consensusCount == 1))
            val explorationBonus = if (isFreshArtist && plays >= 10_000) {
                if (mode == RecommendationMode.DISCOVERY_MIX) 8.0 else 4.0
            } else {
                0.0
            }

            // 11. Negative history / skip penalty
            var historyPenalty = 0.0
            if (record != null) {
                if (record.fastSkipCount > 0) {
                    historyPenalty -= min(22.0, record.fastSkipCount * 9.0)
                } else if (record.skipCount > record.completeCount + 1) {
                    historyPenalty -= 7.0
                }
            }
            if (artistEntry != null && artistEntry.skips >= 3 && artistEntry.likes == 0 && artistEntry.score < 0) {
                historyPenalty -= 12.0
            }

            // 12. Derivative title penalty (karaoke, ringtone, slowed/reverb, 8D, etc.)
            val derivativePenalty = if (isDerivativeTitle(title) && !userPrefersDerivatives) {
                -18.0
            } else {
                0.0
            }

            val totalScore = sourcePrior +
                artistAffinity +
                languageAffinity +
                eraAffinity +
                moodSimilarity +
                consensusBoost +
                popularityPrior +
                freshnessBoost +
                durationCohesion +
                explorationBonus +
                historyPenalty +
                derivativePenalty

            val reason = when {
                consensusCount >= 2 -> RecommendationReason.CONSENSUS_PICK
                mc.primarySource == CandidateSource.SONG_SUGGESTIONS ||
                    mc.primarySource == CandidateSource.SECONDARY_SEED_SUGGESTIONS ||
                    mc.primarySource == CandidateSource.FAVORITE_SUGGESTIONS -> RecommendationReason.SEED_SIMILAR
                mc.primarySource == CandidateSource.TOP_ARTIST_SONGS -> RecommendationReason.TOP_ARTIST
                mc.primarySource == CandidateSource.CONTEXT_MOOD_SEARCH -> RecommendationReason.MOOD_CONTEXT
                isExploration -> RecommendationReason.DISCOVERY
                languageAffinity >= 10.0 -> RecommendationReason.LANGUAGE_MATCH
                else -> RecommendationReason.TRENDING
            }

            ScoredCandidate(
                song = song,
                score = totalScore,
                primarySource = mc.primarySource,
                consensusCount = consensusCount,
                reason = reason,
                isExploration = isExploration,
                breakdown = ScoreBreakdown(
                    sourcePrior = sourcePrior,
                    artistAffinity = artistAffinity,
                    languageAffinity = languageAffinity,
                    eraAffinity = eraAffinity,
                    moodSimilarity = moodSimilarity,
                    consensusBoost = consensusBoost,
                    popularityPrior = popularityPrior,
                    freshnessBoost = freshnessBoost,
                    durationCohesion = durationCohesion,
                    explorationBonus = explorationBonus,
                    historyPenalty = historyPenalty,
                    derivativePenalty = derivativePenalty
                )
            )
        }.sortedByDescending { it.score }

        return rerankWithDiversity(scored, limit, mode)
    }

    // ---------- MMR Diversity Re-Ranker ----------

    /**
     * Greedy Maximal Marginal Relevance re-ranker that balances high relevance with artist spacing,
     * album spread, title variety, and controlled exploration slots.
     */
    fun rerankWithDiversity(
        candidates: List<ScoredCandidate>,
        limit: Int,
        mode: RecommendationMode
    ): List<ScoredCandidate> {
        if (candidates.isEmpty() || limit <= 0) return emptyList()

        val maxPerArtist = when {
            limit <= 10 -> 1
            mode == RecommendationMode.DISCOVERY_MIX -> 1
            else -> 2
        }
        val minArtistGap = when (mode) {
            RecommendationMode.AUTOPLAY -> 3
            RecommendationMode.HOME_FEED -> 2
            RecommendationMode.DISCOVERY_MIX -> 4
        }
        val lambda = when (mode) {
            RecommendationMode.AUTOPLAY -> 0.78
            RecommendationMode.HOME_FEED -> 0.70
            RecommendationMode.DISCOVERY_MIX -> 0.58
        }
        val explorationTarget = when (mode) {
            RecommendationMode.AUTOPLAY -> (limit * 0.15).toInt()
            RecommendationMode.HOME_FEED -> (limit * 0.20).toInt()
            RecommendationMode.DISCOVERY_MIX -> (limit * 0.35).toInt()
        }

        val maxScore = candidates.maxOf { it.score }
        val minScore = candidates.minOf { it.score }
        val scoreSpan = (maxScore - minScore).takeIf { it > 0.0001 } ?: 1.0

        val remaining = candidates.toMutableList()
        val selected = ArrayList<ScoredCandidate>(min(limit, candidates.size))
        val artistCounts = HashMap<String, Int>()
        val artistLastIndex = HashMap<String, Int>()
        val albumCounts = HashMap<String, Int>()
        var explorationSelected = 0

        // Pass 1: strict diversity constraints + MMR
        while (selected.size < limit && remaining.isNotEmpty()) {
            val needExploration = explorationSelected < explorationTarget &&
                selected.size >= 2 &&
                (selected.size % 4 == 3)

            var bestIdx = -1
            var bestMmr = Double.NEGATIVE_INFINITY
            val poolWindow = min(remaining.size, 60)

            for (i in 0 until poolWindow) {
                val cand = remaining[i]
                val artistKey = SongTextUtils.normalizeArtist(primaryArtistName(cand.song))
                val albumId = cand.song.album?.id.orEmpty()

                if (artistKey.isNotEmpty()) {
                    if ((artistCounts[artistKey] ?: 0) >= maxPerArtist) continue
                    val lastIdx = artistLastIndex[artistKey]
                    if (lastIdx != null && (selected.size - lastIdx) < minArtistGap) continue
                }

                if (albumId.isNotBlank() && (albumCounts[albumId] ?: 0) >= 2) continue

                val normRel = (cand.score - minScore) / scoreSpan
                val maxSim = if (selected.isEmpty()) 0.0 else selected.maxOf { itemSimilarity(cand, it) }
                var mmr = lambda * normRel - (1.0 - lambda) * maxSim

                if (needExploration && cand.isExploration) {
                    mmr += 0.25
                }

                if (mmr > bestMmr) {
                    bestMmr = mmr
                    bestIdx = i
                }
            }

            if (bestIdx == -1) break

            val chosen = remaining.removeAt(bestIdx)
            val artistKey = SongTextUtils.normalizeArtist(primaryArtistName(chosen.song))
            if (artistKey.isNotEmpty()) {
                artistCounts[artistKey] = (artistCounts[artistKey] ?: 0) + 1
                artistLastIndex[artistKey] = selected.size
            }
            chosen.song.album?.id?.takeIf { it.isNotBlank() }?.let { alb ->
                albumCounts[alb] = (albumCounts[alb] ?: 0) + 1
            }
            if (chosen.isExploration) explorationSelected++
            selected.add(chosen)
        }

        // Pass 2: if pool was small and we haven't filled limit, relax gap constraint gracefully
        if (selected.size < limit && remaining.isNotEmpty()) {
            val selectedIds = selected.mapNotNull { it.song.id }.toHashSet()
            for (cand in remaining) {
                val id = cand.song.id ?: continue
                if (!selectedIds.add(id)) continue
                val artistKey = SongTextUtils.normalizeArtist(primaryArtistName(cand.song))
                val lastIdx = if (artistKey.isNotEmpty()) artistLastIndex[artistKey] else null
                // Still avoid immediate back-to-back identical artist unless it's literally the only choice
                if (lastIdx != null && lastIdx == selected.size - 1 && remaining.size > 1) continue
                selected.add(cand)
                if (artistKey.isNotEmpty()) artistLastIndex[artistKey] = selected.size - 1
                if (selected.size >= limit) break
            }
        }

        return selected
    }

    private fun itemSimilarity(a: ScoredCandidate, b: ScoredCandidate): Double {
        var sim = 0.0
        val artistA = SongTextUtils.normalizeArtist(primaryArtistName(a.song))
        val artistB = SongTextUtils.normalizeArtist(primaryArtistName(b.song))
        if (artistA.isNotEmpty() && artistA == artistB) {
            sim += 0.65
        } else {
            val allA = allArtistNames(a.song).map { SongTextUtils.normalizeArtist(it) }.toSet()
            val allB = allArtistNames(b.song).map { SongTextUtils.normalizeArtist(it) }.toSet()
            if (allA.isNotEmpty() && allB.isNotEmpty() && allA.intersect(allB).isNotEmpty()) {
                sim += 0.30
            }
        }

        val albumA = a.song.album?.id
        val albumB = b.song.album?.id
        if (!albumA.isNullOrBlank() && albumA == albumB) {
            sim += 0.40
        }

        val tokensA = SongTextUtils.tokenize(songTitle(a.song))
        val tokensB = SongTextUtils.tokenize(songTitle(b.song))
        if (tokensA.isNotEmpty() && tokensB.isNotEmpty()) {
            val inter = tokensA.intersect(tokensB).size.toDouble()
            val union = tokensA.union(tokensB).size.toDouble()
            if (inter / union > 0.5) {
                sim += 0.35
            }
        }

        if (a.primarySource == b.primarySource && eraBucket(a.song.year) == eraBucket(b.song.year)) {
            sim += 0.10
        }

        return sim.coerceIn(0.0, 1.0)
    }

    // ---------- Popular Songs Ranking ----------

    private val POPULAR_SPAM_TERMS = listOf(
        "gym rats", "workout motivation", "hot girls workout", "ringtone",
        "karaoke", "whatsapp status", "status video", "sped up", "slowed",
        "8d audio", "nightcore", "chipmunk", "bass boosted", "instrumental cover"
    )

    /**
     * Builds a clean display subtitle like `"Arijit Singh · 2026"`, falling back gracefully
     * without ever rendering `"null"` strings.
     */
    fun formatSongSubtitle(song: SongResponse.Song): String {
        val artist = primaryArtistName(song)
        val year = song.year?.trim()?.take(4)?.takeIf { it.toIntOrNull() != null }
        val lang = normalizeLanguage(song.language).replaceFirstChar { it.uppercase() }
        return when {
            artist.isNotBlank() && year != null -> "$artist · $year"
            artist.isNotBlank() -> artist
            lang.isNotBlank() && year != null -> "$lang · $year"
            lang.isNotBlank() -> lang
            year != null -> year
            else -> "Popular"
        }
    }

    /**
     * Ranks multi-source chart/hit candidates for the Home "Popular songs" section:
     * playCount + recency + cross-source consensus dominate, with spam/derivative filtering,
     * a gentle personal language/artist lift, and no back-to-back same-artist tracks.
     */
    fun rankPopularSongs(
        batches: List<CandidateBatch>,
        profile: TasteProfile,
        limit: Int = 20,
        currentYear: Int = 2026,
        nowMs: Long = System.currentTimeMillis()
    ): List<SongResponse.Song> {
        if (batches.isEmpty() || limit <= 0) return emptyList()

        data class MergedPopular(
            val song: SongResponse.Song,
            val sources: MutableSet<String> = HashSet(),
            var bestRank: Int = Int.MAX_VALUE
        )

        val mergedById = LinkedHashMap<String, MergedPopular>()
        for (batch in batches) {
            val sourceTag = batch.seedId ?: batch.source.name
            for ((idx, song) in batch.songs.withIndex()) {
                val id = song.id ?: continue
                if (!isPlayableTrack(song)) continue
                val title = songTitle(song)
                val albumName = safeText(song.album?.name)
                val loweredCombined = "$title $albumName".lowercase(Locale.ROOT)
                if (POPULAR_SPAM_TERMS.any { loweredCombined.contains(it) }) continue

                val existing = mergedById[id]
                if (existing == null) {
                    val mp = MergedPopular(song = song, bestRank = idx)
                    mp.sources.add(sourceTag)
                    mergedById[id] = mp
                } else {
                    existing.sources.add(sourceTag)
                    if (idx < existing.bestRank) existing.bestRank = idx
                }
            }
        }

        if (mergedById.isEmpty()) return emptyList()

        // Deduplicate by normalized trackKey, keeping higher playCount / consensus
        val deduped = LinkedHashMap<String, MergedPopular>()
        for (mp in mergedById.values) {
            val key = SongTextUtils.trackKey(songTitle(mp.song), primaryArtistName(mp.song))
            val mapKey = key.ifBlank { mp.song.id ?: continue }
            val existing = deduped[mapKey]
            if (existing == null) {
                deduped[mapKey] = mp
            } else {
                val better = mp.sources.size > existing.sources.size ||
                    (mp.sources.size == existing.sources.size && (mp.song.playCount ?: 0) > (existing.song.playCount ?: 0))
                if (better) {
                    mp.sources.addAll(existing.sources)
                    deduped[mapKey] = mp
                } else {
                    existing.sources.addAll(mp.sources)
                }
            }
        }

        val maxLangScore = profile.languages.values.maxOfOrNull { decayedScore(it, nowMs).coerceAtLeast(0.0) } ?: 0.0

        val scored = deduped.values.map { mp ->
            val song = mp.song
            val plays = song.playCount ?: 0
            val popularityScore = if (plays > 0) (ln(plays.toDouble() + 1.0) * 3.8) else 8.0
            val consensusScore = ((mp.sources.size - 1) * 11.0).coerceAtMost(24.0)
            val rankBonus = (12.0 - min(12.0, mp.bestRank * 0.45))

            val year = song.year?.trim()?.take(4)?.toIntOrNull()
            val recencyScore = if (year != null) {
                val age = (currentYear - year).coerceAtLeast(0)
                when {
                    age == 0 -> 11.0
                    age == 1 -> 8.5
                    age == 2 -> 5.5
                    age in 3..5 -> 2.5
                    else -> 0.0
                }
            } else {
                0.0
            }

            // Gentle personalization lift so Popular matches listener language without narrowing too much
            val lang = normalizeLanguage(song.language)
            val langBoost = if (lang.isNotBlank() && maxLangScore > 0.5) {
                (decayedScore(profile.languages[lang], nowMs) / maxLangScore).coerceIn(-0.5, 1.0) * 7.5
            } else {
                0.0
            }

            val artistKey = SongTextUtils.normalizeArtist(primaryArtistName(song))
            val artistBoost = tanh(decayedScore(profile.artists[artistKey], nowMs) / 6.0) * 4.5

            val rec = profile.songs[song.id]
            val skipPenalty = when {
                rec != null && rec.fastSkipCount > 0 && (nowMs - rec.lastSkippedMs) < FAST_SKIP_COOLDOWN_MS -> -35.0
                rec != null && rec.fastSkipCount > 0 -> -10.0
                else -> 0.0
            }

            song to (popularityScore + consensusScore + rankBonus + recencyScore + langBoost + artistBoost + skipPenalty)
        }.sortedByDescending { it.second }

        // Artist spacing: max 2 per artist, never back-to-back
        val selected = ArrayList<SongResponse.Song>(min(limit, scored.size))
        val artistCounts = HashMap<String, Int>()
        val deferred = ArrayList<SongResponse.Song>()

        for ((song, _) in scored) {
            val artistKey = SongTextUtils.normalizeArtist(primaryArtistName(song))
            val lastArtistKey = selected.lastOrNull()?.let { SongTextUtils.normalizeArtist(primaryArtistName(it)) }
            if (artistKey.isNotEmpty() && (artistCounts[artistKey] ?: 0) >= 2) continue
            if (artistKey.isNotEmpty() && artistKey == lastArtistKey) {
                deferred.add(song)
                continue
            }
            selected.add(song)
            if (artistKey.isNotEmpty()) artistCounts[artistKey] = (artistCounts[artistKey] ?: 0) + 1
            if (selected.size >= limit) break
        }

        if (selected.size < limit) {
            for (song in deferred) {
                val artistKey = SongTextUtils.normalizeArtist(primaryArtistName(song))
                val lastArtistKey = selected.lastOrNull()?.let { SongTextUtils.normalizeArtist(primaryArtistName(it)) }
                if (artistKey.isNotEmpty() && artistKey == lastArtistKey && deferred.size > 1) continue
                selected.add(song)
                if (selected.size >= limit) break
            }
        }

        return selected
    }
}
