package dev.melodify.uranophilelab.utils

import java.util.Locale

/**
 * Lightweight text normalization, deduplication, and diversity helpers for Melodify feeds.
 */
object SongTextUtils {

    private val BRACKETED_SUFFIX_REGEX = Regex("""\s*[(\[](?:official|audio|video|lyric|lyrics|remaster(?:ed)?|visualizer|hd|4k|from\s+[^)\]]+|feat\.?\s+[^)\]]+|ft\.?\s+[^)\]]+)[)\]]""", RegexOption.IGNORE_CASE)
    private val NON_ALNUM_REGEX = Regex("""[^\p{L}\p{N}\s]+""")
    private val MULTI_SPACE_REGEX = Regex("""\s+""")

    fun normalizeTitle(raw: String): String {
        if (raw.isBlank()) return ""
        return raw.lowercase(Locale.ROOT)
            .replace(BRACKETED_SUFFIX_REGEX, " ")
            .replace(NON_ALNUM_REGEX, " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
    }

    fun normalizeArtist(raw: String): String {
        if (raw.isBlank()) return ""
        val firstArtist = raw
            .substringBefore(",")
            .substringBefore("&")
            .substringBefore(" feat")
            .substringBefore(" ft.")
        return firstArtist.lowercase(Locale.ROOT)
            .replace(NON_ALNUM_REGEX, " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
    }

    fun trackKey(title: String, artist: String): String {
        val t = normalizeTitle(title)
        val a = normalizeArtist(artist)
        return if (a.isEmpty()) t else "$t|$a"
    }

    fun tokenize(text: String): Set<String> {
        if (text.isBlank()) return emptySet()
        return text.lowercase(Locale.ROOT)
            .replace(NON_ALNUM_REGEX, " ")
            .split(MULTI_SPACE_REGEX)
            .filter { it.length > 1 }
            .toSet()
    }

    /**
     * Removes duplicate items by ID and by normalized (title, primaryArtist) key.
     */
    fun <T> deduplicate(
        items: List<T>,
        idOf: (T) -> String?,
        titleOf: (T) -> String,
        artistOf: (T) -> String
    ): List<T> {
        val seenIds = HashSet<String>()
        val seenKeys = HashSet<String>()
        val result = ArrayList<T>(items.size)

        for (item in items) {
            val id = idOf(item)
            if (!id.isNullOrBlank() && !seenIds.add(id)) continue

            val key = trackKey(titleOf(item), artistOf(item))
            if (key.isNotEmpty() && !seenKeys.add(key)) continue

            result.add(item)
        }
        return result
    }

    /**
     * Limits how many consecutive/total tracks from the same primary artist appear in a list.
     */
    fun <T> limitPerArtist(
        items: List<T>,
        artistOf: (T) -> String,
        maxTotal: Int,
        maxPerArtist: Int = 2
    ): List<T> {
        if (maxTotal <= 0) return emptyList()
        val counts = HashMap<String, Int>()
        val selected = ArrayList<T>(minOf(items.size, maxTotal))

        for (item in items) {
            val key = normalizeArtist(artistOf(item))
            if (key.isNotEmpty()) {
                val count = counts[key] ?: 0
                if (count >= maxPerArtist) continue
                counts[key] = count + 1
            }
            selected.add(item)
            if (selected.size >= maxTotal) break
        }
        return selected
    }

    /**
     * Round-robin interleaving across multiple ordered lists.
     */
    fun <T> interleaveLists(groups: List<List<T>>): List<T> {
        val longest = groups.maxOfOrNull { it.size } ?: return emptyList()
        val merged = ArrayList<T>()
        for (i in 0 until longest) {
            for (group in groups) {
                if (i < group.size) merged.add(group[i])
            }
        }
        return merged
    }
}
