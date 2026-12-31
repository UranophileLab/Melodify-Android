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

        val titleOverlap = weightedOverlap(queryTokens, titleTokens)
        val artistOverlap = weightedOverlap(queryTokens, artistTokens)
        val totalWeight = queryTokens.sumOf { tokenWeight(it) }.coerceAtLeast(1.0)

        score += (titleOverlap / totalWeight) * 35.0
        score += (artistOverlap / totalWeight) * 15.0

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

    private val FILLER_TOKENS = setOf(
        "hai", "hain", "raha", "rahi", "rahe", "tha", "thi", "the",
        "ka", "ki", "ke", "ko", "se", "me", "mein", "pe", "par",
        "ho", "a", "an", "of", "in", "on", "to", "is"
    )

    private fun tokenWeight(token: String): Double {
        return if (token in FILLER_TOKENS) 0.25 else 1.0
    }

    private fun weightedOverlap(queryTokens: Set<String>, candidateTokens: Set<String>): Double {
        var matched = 0.0
        for (q in queryTokens) {
            val weight = tokenWeight(q)
            when {
                q in candidateTokens -> matched += weight
                q.length >= 4 && candidateTokens.any { c ->
                    c.length >= 4 && c.substring(0, 3) == q.substring(0, 3) &&
                        kotlin.math.abs(c.length - q.length) <= 1
                } -> matched += weight * 0.75
            }
        }
        return matched
    }
}
