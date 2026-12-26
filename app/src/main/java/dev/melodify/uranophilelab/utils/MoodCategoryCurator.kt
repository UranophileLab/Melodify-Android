package dev.melodify.uranophilelab.utils

import android.graphics.Color
import dev.melodify.uranophilelab.records.SongResponse
import java.util.Locale

/**
 * Ported from Obsidian-Music's MoodGenre, MoodCategoryCurator, and CategoryViewModel algorithms.
 * Provides mood/genre curation (normalized titles + curated gradients), multi-query category
 * expansion, and strict junk/non-music track filtering.
 */
data class MoodGenre(
    val title: String,
    val browseId: String = "",
    val params: String? = null,
    val thumbnailUrl: String? = null,
    val stripeColor: Int? = null
)

data class CuratedMoodInfo(
    val title: String,
    val startColor: Int,
    val endColor: Int
)

object MoodCategoryCurator {

    private val NON_MUSIC_KEYWORDS = listOf(
        "episode", "ep.", "ep #", "ep1", "ep2", "podcast", "talk show",
        "audiobook", "speech", "interview", "commentary", "reaction",
        "voiceover", "asmr", "full episode", "ch.", "chapter", "voice note",
        "speaking", "lecture", "news", "voice", "talk"
    )

    private val EXCLUDED_JUNK_KEYWORDS = listOf(
        "nursery", "rhymes", "rhyme", "balgeet", "cocomelon", "chuchu",
        "kids song", "cartoon", "lullaby", "baby song", "children poem", "toddler",
        "kids rhymes", "learning song", "alphabet song", "counting song"
    )

    /** Default browse categories displayed on Search when query is empty. */
    val defaultCategories: List<MoodGenre> = listOf(
        MoodGenre("Bollywood & Desi", "cat_bollywood"),
        MoodGenre("Punjabi", "cat_punjabi"),
        MoodGenre("Hindi", "cat_hindi"),
        MoodGenre("Pop", "cat_pop"),
        MoodGenre("Hip-Hop & Rap", "cat_hiphop"),
        MoodGenre("Chill & Relax", "cat_chill"),
        MoodGenre("Love & Romance", "cat_romance"),
        MoodGenre("Workout", "cat_workout"),
        MoodGenre("Party & Dance", "cat_party"),
        MoodGenre("Focus & Study", "cat_focus"),
        MoodGenre("Lo-Fi", "cat_lofi"),
        MoodGenre("Feel Good", "cat_feel_good"),
        MoodGenre("Sad", "cat_sad"),
        MoodGenre("Energize", "cat_energize"),
        MoodGenre("Sleep", "cat_sleep"),
        MoodGenre("Commute", "cat_commute"),
        MoodGenre("Tamil", "cat_tamil"),
        MoodGenre("Telugu", "cat_telugu"),
        MoodGenre("Malayalam", "cat_malayalam"),
        MoodGenre("Bhojpuri", "cat_bhojpuri"),
        MoodGenre("Devotional", "cat_devotional"),
        MoodGenre("Rock", "cat_rock"),
        MoodGenre("Indie", "cat_indie"),
        MoodGenre("Electronic & EDM", "cat_edm"),
        MoodGenre("R&B & Soul", "cat_rnb"),
        MoodGenre("Classical", "cat_classical"),
        MoodGenre("Jazz", "cat_jazz"),
        MoodGenre("K-Pop", "cat_kpop"),
        MoodGenre("Latin", "cat_latin"),
        MoodGenre("Charts", "cat_charts"),
        MoodGenre("New Releases", "cat_new_releases")
    )

    /**
     * Exact port of Obsidian-Music's CategoryViewModel.isMusicTrack filtering.
     */
    fun isMusicTrack(
        title: String,
        artist: String = "",
        type: String = "song",
        durationSeconds: Double = 0.0
    ): Boolean {
        val typeLower = type.lowercase(Locale.ROOT)
        if (typeLower == "podcast" || typeLower == "episode" || typeLower == "audiobook") return false
        val titleLower = title.lowercase(Locale.ROOT)
        val artistLower = artist.lowercase(Locale.ROOT)
        for (kw in NON_MUSIC_KEYWORDS) {
            if (titleLower.contains(kw) || artistLower.contains(kw)) return false
        }
        for (kw in EXCLUDED_JUNK_KEYWORDS) {
            if (titleLower.contains(kw) || artistLower.contains(kw)) return false
        }
        if (durationSeconds > 900.0 && typeLower != "song") return false
        return true
    }

    fun isMusicTrack(song: SongResponse.Song): Boolean {
        val artist = song.artists?.primary?.firstOrNull()?.name().orEmpty()
        return isMusicTrack(
            title = song.name(),
            artist = artist,
            type = song.type ?: "song",
            durationSeconds = song.duration ?: 0.0
        )
    }

    /**
     * Exact port of Obsidian-Music's CategoryViewModel multi-query expansion algorithm.
     */
    fun buildCategoryQueries(name: String): List<String> {
        val cleanName = name.trim()
        val lower = cleanName.lowercase(Locale.ROOT)
        return when {
            lower.contains("manele") -> listOf("Top Manele Noi", "Manele Vechi si Noi", "Manele Hits")
            lower.contains("român") || lower.contains("romanian") || lower.contains("romania") ->
                listOf("Top Hits Romania", "Muzica Romaneasca Noua", "Trending Romania Music")
            lower.contains("trap românesc") || lower.contains("rap românesc") ||
                lower.contains("trap romanesc") || lower.contains("rap romanesc") ->
                listOf("Trap Romanesc", "Rap Romanesc Hits")
            lower.contains("populară") || lower.contains("populara") ->
                listOf("Muzica Populara Romaneasca", "Petrecere si Folclor")
            lower.contains("hindi") || lower.contains("bollywood") || lower.contains("desi") ->
                listOf("Latest Hindi Songs", "Top Hindi Songs", "Trending Hindi Songs")
            lower.contains("punjabi") -> listOf("Latest Punjabi Songs", "Top Punjabi Songs", "Trending Punjabi Hits")
            lower.contains("tamil") -> listOf("Latest Tamil Songs", "Top Tamil Songs", "Trending Tamil Songs")
            lower.contains("telugu") -> listOf("Latest Telugu Songs", "Top Telugu Songs", "Trending Telugu Songs")
            lower.contains("malayalam") -> listOf("Latest Malayalam Songs", "Top Malayalam Songs", "Trending Malayalam Songs")
            lower.contains("bhojpuri") -> listOf("Latest Bhojpuri Songs", "Top Bhojpuri Hits")
            lower.contains("pop") && !lower.contains("k-pop") && !lower.contains("j-pop") ->
                listOf("Top Pop Hits", "Latest Pop Songs", "Global Pop Hits")
            lower.contains("hip-hop") || lower.contains("hip hop") || lower.contains("rap") ->
                listOf("Top Hip-Hop Songs", "Latest Rap Hits", "Hip-Hop Trending")
            lower.contains("new release") -> listOf("New Releases", "Latest Music Releases", "Brand New Hits")
            lower.contains("chart") -> listOf("Top Charts Music", "Top 50 Hits", "Trending Global Charts")
            lower.contains("lo-fi") || lower.contains("lofi") -> listOf("Lofi Chill Beats", "Lofi Songs", "Late Night Lofi")
            lower.contains("chill") || lower.contains("relax") -> listOf("Chill Hits", "Relaxing Songs", "Acoustic Chill")
            lower.contains("focus") || lower.contains("study") -> listOf("Focus Study Music", "Instrumental Focus", "Study Beats")
            lower.contains("sleep") -> listOf("Sleep Music", "Calm Night Songs", "Peaceful Sleep")
            lower.contains("energ") -> listOf("Energizing Songs", "Upbeat Pop Hits", "Morning Energy")
            lower.contains("feel good") || lower.contains("happy") -> listOf("Feel Good Hits", "Happy Songs", "Good Vibes")
            lower.contains("sad") -> listOf("Sad Songs", "Heartbreak Songs", "Emotional Hits")
            lower.contains("commute") || lower.contains("drive") -> listOf("Road Trip Songs", "Driving Hits", "Long Drive Songs")
            lower.contains("workout") -> listOf("Gym Workout Motivation Music", "Workout Hits", "Fitness EDM")
            lower.contains("romantic") || lower.contains("romance") || lower.contains("mood") || lower.contains("love") ->
                listOf("Top Romantic Songs", "Love Songs Hits", "Feel Good Romance")
            lower.contains("party") || lower.contains("dance") || lower.contains("edm") || lower.contains("electronic") ->
                listOf("Party Dance Hits", "Club Hits", "Dance EDM Hits")
            lower.contains("rock") || lower.contains("metal") -> listOf("Top Rock Hits", "Classic Rock Songs", "Alternative Rock")
            lower.contains("indie") -> listOf("Indie Pop Hits", "Top Indie Songs", "Acoustic Indie")
            lower.contains("bhakti") || lower.contains("devotional") || lower.contains("spiritual") ->
                listOf("Top Bhakti Songs", "Spiritual Hits", "Devotional Songs")
            lower.contains("classical") -> listOf("Classical Music", "Instrumental Classical", "Piano Classics")
            lower.contains("jazz") -> listOf("Smooth Jazz", "Jazz Classics", "Relaxing Jazz")
            lower.contains("country") -> listOf("Top Country Hits", "Latest Country Songs", "Country Music")
            lower.contains("r&b") || lower.contains("soul") -> listOf("Top R&B Songs", "R&B Soul Hits", "Modern R&B")
            lower.contains("latin") || lower.contains("reggaeton") -> listOf("Top Reggaeton Hits", "Latin Pop Hits", "Viva Latino")
            lower.contains("k-pop") || lower.contains("kpop") -> listOf("Top K-Pop Hits", "Latest K-Pop Songs", "K-Pop Global")
            lower.contains("j-pop") || lower.contains("jpop") || lower.contains("anime") -> listOf("Top J-Pop Hits", "Anime Hits", "Latest J-Pop")
            else -> listOf("Top $cleanName Songs", "Latest $cleanName Songs", "$cleanName Hits")
        }
    }

    /**
     * Exact port of Obsidian-Music's MoodCategoryCurator.curate().
     */
    fun curate(item: MoodGenre): CuratedMoodInfo {
        val lower = item.title.lowercase(Locale.ROOT).trim()

        return when {
            lower.contains("chill") || lower.contains("relax") || lower.contains("calm") || lower.contains("unwind") -> CuratedMoodInfo(
                title = if (lower.contains("chill")) "Chill & Relax" else "Relax & Unwind",
                startColor = 0xFF007A78.toInt(), endColor = 0xFF00A896.toInt()
            )
            lower.contains("sleep") || lower.contains("bedtime") || lower.contains("night") -> CuratedMoodInfo(
                title = "Night & Sleep",
                startColor = 0xFF1E1B4B.toInt(), endColor = 0xFF312E81.toInt()
            )
            lower.contains("workout") || lower.contains("fitness") || lower.contains("gym") || lower.contains("run") -> CuratedMoodInfo(
                title = "Workout & Gym",
                startColor = 0xFFE13300.toInt(), endColor = 0xFFFF5722.toInt()
            )
            lower.contains("focus") || lower.contains("study") || lower.contains("work") || lower.contains("reading") -> CuratedMoodInfo(
                title = "Focus & Study",
                startColor = 0xFF148A08.toInt(), endColor = 0xFF059669.toInt()
            )
            lower.contains("energ") || lower.contains("boost") -> CuratedMoodInfo(
                title = "Pure Energy",
                startColor = 0xFFD97706.toInt(), endColor = 0xFFF59E0B.toInt()
            )
            lower.contains("party") || lower.contains("dance") || lower.contains("club") -> CuratedMoodInfo(
                title = "Party & Dance",
                startColor = 0xFF8D67AB.toInt(), endColor = 0xFFC026D3.toInt()
            )
            lower.contains("romance") || lower.contains("love") || lower.contains("date") -> CuratedMoodInfo(
                title = "Love & Romance",
                startColor = 0xFFE8115B.toInt(), endColor = 0xFFF43F5E.toInt()
            )
            lower.contains("feel good") || lower.contains("happy") || lower.contains("joy") -> CuratedMoodInfo(
                title = "Feel Good",
                startColor = 0xFFF59B23.toInt(), endColor = 0xFFFB923C.toInt()
            )
            lower.contains("sad") || lower.contains("heartbreak") || lower.contains("melanchol") -> CuratedMoodInfo(
                title = "Sad & Melancholy",
                startColor = 0xFF506B7B.toInt(), endColor = 0xFF334155.toInt()
            )
            lower.contains("commute") || lower.contains("drive") || lower.contains("road") -> CuratedMoodInfo(
                title = "On The Road",
                startColor = 0xFF1E3264.toInt(), endColor = 0xFF2563EB.toInt()
            )
            lower.contains("hip-hop") || lower.contains("hip hop") || lower.contains("rap") -> CuratedMoodInfo(
                title = "Hip-Hop & Rap",
                startColor = 0xFFBA5D00.toInt(), endColor = 0xFFD97706.toInt()
            )
            lower.contains("pop") && !lower.contains("k-pop") && !lower.contains("j-pop") -> CuratedMoodInfo(
                title = "Pop Hits",
                startColor = 0xFFE8115B.toInt(), endColor = 0xFFD946EF.toInt()
            )
            lower.contains("rock") && !lower.contains("electronic") -> CuratedMoodInfo(
                title = "Rock Classics",
                startColor = 0xFF991B1B.toInt(), endColor = 0xFFB91C1C.toInt()
            )
            lower.contains("electronic") || lower.contains("edm") || lower.contains("techno") || lower.contains("house") -> CuratedMoodInfo(
                title = "Electronic & EDM",
                startColor = 0xFF0066CC.toInt(), endColor = 0xFF0284C7.toInt()
            )
            lower.contains("r&b") || lower.contains("soul") -> CuratedMoodInfo(
                title = "R&B & Soul",
                startColor = 0xFF701A75.toInt(), endColor = 0xFF831843.toInt()
            )
            lower.contains("indie") || lower.contains("alternative") || lower.contains("alt") -> CuratedMoodInfo(
                title = "Indie & Alt",
                startColor = 0xFF4D7C0F.toInt(), endColor = 0xFF15803D.toInt()
            )
            lower.contains("jazz") -> CuratedMoodInfo(
                title = "Smooth Jazz",
                startColor = 0xFF78350F.toInt(), endColor = 0xFF92400E.toInt()
            )
            lower.contains("classical") || lower.contains("orchestr") || lower.contains("piano") -> CuratedMoodInfo(
                title = "Classical",
                startColor = 0xFF1E3A8A.toInt(), endColor = 0xFF2563EB.toInt()
            )
            lower.contains("bollywood") || lower.contains("desi") || lower.contains("hindi") || lower.contains("indian") -> CuratedMoodInfo(
                title = if (lower == "hindi") "Hindi Hits" else "Bollywood & Desi",
                startColor = 0xFFC2410C.toInt(), endColor = 0xFFEA580C.toInt()
            )
            lower.contains("punjabi") || lower.contains("bhangra") -> CuratedMoodInfo(
                title = "Punjabi Hits",
                startColor = 0xFFD97706.toInt(), endColor = 0xFFF59E0B.toInt()
            )
            lower.contains("devotional") || lower.contains("spiritual") || lower.contains("bhajan") || lower.contains("gospel") -> CuratedMoodInfo(
                title = "Spiritual & Divine",
                startColor = 0xFFEA580C.toInt(), endColor = 0xFFF59E0B.toInt()
            )
            lower.contains("gaming") || lower.contains("game") -> CuratedMoodInfo(
                title = "Gaming Beats",
                startColor = 0xFF059669.toInt(), endColor = 0xFF10B981.toInt()
            )
            lower.contains("metal") -> CuratedMoodInfo(
                title = "Heavy Metal",
                startColor = 0xFF27272A.toInt(), endColor = 0xFF3F3F46.toInt()
            )
            lower.contains("country") || lower.contains("folk") || lower.contains("acoustic") -> CuratedMoodInfo(
                title = "Country & Folk",
                startColor = 0xFFB45309.toInt(), endColor = 0xFFD97706.toInt()
            )
            lower.contains("latin") || lower.contains("reggaeton") -> CuratedMoodInfo(
                title = "Latin & Reggaeton",
                startColor = 0xFFDC2626.toInt(), endColor = 0xFFEF4444.toInt()
            )
            lower.contains("k-pop") || lower.contains("j-pop") -> CuratedMoodInfo(
                title = "K-Pop",
                startColor = 0xFF9D174D.toInt(), endColor = 0xFFBE185D.toInt()
            )
            lower.contains("blues") -> CuratedMoodInfo(
                title = "Soulful Blues",
                startColor = 0xFF1E3A8A.toInt(), endColor = 0xFF0284C7.toInt()
            )
            lower.contains("ambient") || lower.contains("atmosphere") -> CuratedMoodInfo(
                title = "Ambient & Space",
                startColor = 0xFF312E81.toInt(), endColor = 0xFF4338CA.toInt()
            )
            lower.contains("chart") -> CuratedMoodInfo(
                title = "Top Charts",
                startColor = 0xFF7C3AED.toInt(), endColor = 0xFF4F46E5.toInt()
            )
            lower.contains("new release") -> CuratedMoodInfo(
                title = "New Releases",
                startColor = 0xFF0F766E.toInt(), endColor = 0xFF0D9488.toInt()
            )
            else -> {
                val cleanTitle = item.title.trim().split(" ").joinToString(" ") { word ->
                    word.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }
                }
                val (start, end) = if (item.stripeColor != null) {
                    val base = item.stripeColor
                    val darker = Color.rgb(
                        (Color.red(base) * 0.8f).toInt(),
                        (Color.green(base) * 0.8f).toInt(),
                        (Color.blue(base) * 0.8f).toInt()
                    )
                    base to darker
                } else {
                    val palettes = listOf(
                        0xFF007A78.toInt() to 0xFF00A896.toInt(),
                        0xFF8D67AB.toInt() to 0xFFC026D3.toInt(),
                        0xFFE8115B.toInt() to 0xFFF43F5E.toInt(),
                        0xFFBA5D00.toInt() to 0xFFD97706.toInt(),
                        0xFF1E3264.toInt() to 0xFF2563EB.toInt(),
                        0xFF148A08.toInt() to 0xFF059669.toInt(),
                        0xFFC2410C.toInt() to 0xFFEA580C.toInt(),
                        0xFF506B7B.toInt() to 0xFF334155.toInt()
                    )
                    palettes[(item.title.hashCode() and Int.MAX_VALUE) % palettes.size]
                }
                CuratedMoodInfo(title = cleanTitle, startColor = start, endColor = end)
            }
        }
    }
}
