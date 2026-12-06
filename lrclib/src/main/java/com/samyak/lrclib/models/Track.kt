package com.samyak.lrclib.models

import kotlinx.serialization.Serializable
import kotlin.math.abs

@Serializable
data class Track(
    val id: Int,
    val trackName: String,
    val artistName: String,
    val duration: Double,
    val plainLyrics: String?,
    val syncedLyrics: String?,
)

internal fun List<Track>.bestMatchingFor(duration: Int): Track? {
    if (duration <= 0) {
        return firstOrNull { !it.syncedLyrics.isNullOrBlank() } ?: firstOrNull()
    }
    return firstOrNull { abs(it.duration.toInt() - duration) <= 2 }
}
