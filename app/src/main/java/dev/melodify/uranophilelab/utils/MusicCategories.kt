package dev.melodify.uranophilelab.utils

import androidx.core.graphics.toColorInt
import dev.melodify.uranophilelab.records.SongResponse

data class MusicCategory(
    val id: String,
    val title: String,
    val query: String,
    val startColor: Int,
    val endColor: Int
)

/**
 * Curated mood, genre, and language browsing categories for Melodify.
 */
object MusicCategories {

    val all: List<MusicCategory> = listOf(
        MusicCategory("bollywood", "Bollywood", "latest bollywood hits", "#E11D48".toColorInt(), "#881337".toColorInt()),
        MusicCategory("romantic", "Romantic", "romantic love songs", "#DB2777".toColorInt(), "#701A75".toColorInt()),
        MusicCategory("chill", "Chill & Lo-Fi", "chill lofi beats", "#0EA5E9".toColorInt(), "#1E3A8A".toColorInt()),
        MusicCategory("party", "Party", "dance party hits", "#F97316".toColorInt(), "#9A3412".toColorInt()),
        MusicCategory("workout", "Workout", "high energy workout songs", "#EF4444".toColorInt(), "#7F1D1D".toColorInt()),
        MusicCategory("punjabi", "Punjabi", "top punjabi songs", "#F59E0B".toColorInt(), "#92400E".toColorInt()),
        MusicCategory("pop", "Pop Hits", "popular pop songs", "#8B5CF6".toColorInt(), "#4C1D95".toColorInt()),
        MusicCategory("indie", "Indie", "indie acoustic songs", "#10B981".toColorInt(), "#065F46".toColorInt()),
        MusicCategory("sad", "Heartbreak", "sad emotional songs", "#6366F1".toColorInt(), "#312E81".toColorInt()),
        MusicCategory("retro", "Retro Classics", "90s classic evergreen songs", "#B45309".toColorInt(), "#451A03".toColorInt()),
        MusicCategory("hiphop", "Hip-Hop & Rap", "hip hop rap hits", "#475569".toColorInt(), "#0F172A".toColorInt()),
        MusicCategory("south", "Tamil & Telugu", "latest tamil telugu hits", "#14B8A6".toColorInt(), "#134E4A".toColorInt()),
        MusicCategory("devotional", "Devotional", "peaceful devotional bhajans", "#D97706".toColorInt(), "#78350F".toColorInt()),
        MusicCategory("focus", "Focus & Study", "instrumental focus study music", "#0284C7".toColorInt(), "#0C4A6E".toColorInt()),
        MusicCategory("rock", "Rock", "classic modern rock songs", "#DC2626".toColorInt(), "#450A0A".toColorInt()),
        MusicCategory("sleep", "Sleep", "calm ambient sleep music", "#4F46E5".toColorInt(), "#1E1B4B".toColorInt())
    )

    val homeFeatured: List<MusicCategory> = all.take(10)

    private val NON_SONG_TERMS = listOf(
        "podcast", "audiobook", "full episode", "interview", "news bulletin", "lecture"
    )

    fun isPlayableMusicTrack(song: SongResponse.Song): Boolean {
        val duration = song.duration
        if (duration != null && (duration < 30.0 || duration > 900.0)) return false

        val loweredTitle = song.name().lowercase()
        return NON_SONG_TERMS.none { loweredTitle.contains(it) }
    }
}
