package dev.melodify.uranophilelab.utils

import dev.melodify.uranophilelab.records.SongResponse
import kotlin.math.ln

/**
 * Simple, deterministic search result deduplication and relevance ranking for Melodify.
 */
object SearchResultRanker {

    fun rankSongs(songs: List<SongResponse.Song>, query: String): List<SongResponse.Song> {
        if (songs.isEmpty()) return emptyList()

        val deduped = SongTextUtils.deduplicate(
            items = songs,
            idOf = { it.id },
            titleOf = { it.name() },
            artistOf = { it.artists?.primary?.firstOrNull()?.name().orEmpty() }
        )

        val normQuery = SongTextUtils.normalizeTitle(query)
        val queryTokens = SongTextUtils.tokenize(query)
        if (normQuery.isEmpty() || queryTokens.isEmpty()) return deduped

        return deduped.sortedWith(
            compareByDescending<SongResponse.Song> { scoreSong(it, normQuery, queryTokens) }
                .thenByDescending { it.playCount ?: 0 }
        )
    }

    private fun scoreSong(
        song: SongResponse.Song,
        normQuery: String,
        queryTokens: Set<String>
    ): Double {
        val normTitle = SongTextUtils.normalizeTitle(song.name())
        val artistText = song.artists?.primary
            ?.joinToString(" ") { it?.name().orEmpty() }
            .orEmpty()
        val normArtist = SongTextUtils.normalizeTitle(artistText)
        val titleTokens = SongTextUtils.tokenize(normTitle)
        val artistTokens = SongTextUtils.tokenize(normArtist)

        var score = 0.0

        when {
            normTitle == normQuery -> score += 100.0
            normTitle.startsWith(normQuery) -> score += 60.0
            normTitle.contains(normQuery) -> score += 35.0
        }

        when {
            normArtist == normQuery -> score += 45.0
            normArtist.contains(normQuery) -> score += 20.0
        }

        val titleOverlap = queryTokens.count { it in titleTokens }
        val artistOverlap = queryTokens.count { it in artistTokens }
        val total = queryTokens.size.toDouble()

        score += (titleOverlap / total) * 30.0
        score += (artistOverlap / total) * 15.0

        // Gentle boost for well-known tracks when relevance scores are close.
        val plays = song.playCount ?: 0
        if (plays > 0) {
            score += ln(plays.toDouble() + 1.0) * 1.2
        }

        // Slightly down-rank karaoke/ringtone/sped-up versions unless asked for.
        if (isDerivative(normTitle) && !isDerivative(normQuery)) {
            score -= 20.0
        }

        return score
    }

    private fun isDerivative(normalizedText: String): Boolean {
        return normalizedText.contains("karaoke") ||
            normalizedText.contains("ringtone") ||
            normalizedText.contains("sped up") ||
            normalizedText.contains("slowed") ||
            normalizedText.contains("instrumental cover")
    }
}
