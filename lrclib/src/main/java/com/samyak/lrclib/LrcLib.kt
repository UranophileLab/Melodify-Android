package com.samyak.lrclib

import com.samyak.lrclib.models.Track
import com.samyak.lrclib.models.bestMatchingFor
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json
import kotlin.math.abs

/**
 * Source: https://github.com/samyak2403/
 */
object LrcLib {
    private val client by lazy {
        HttpClient {
            install(HttpTimeout) {
                connectTimeoutMillis = 15_000L
                requestTimeoutMillis = 20_000L
                socketTimeoutMillis = 20_000L
            }

            install(ContentNegotiation) {
                json(
                    Json {
                        isLenient = true
                        ignoreUnknownKeys = true
                    },
                )
            }

            defaultRequest {
                url("https://lrclib.net")
            }

            expectSuccess = true
        }
    }

    private suspend fun queryLyrics(
        artist: String,
        title: String,
        album: String? = null,
    ) = client
        .get("/api/search") {
            parameter("track_name", title)
            parameter("artist_name", artist)
            if (album != null) parameter("album_name", album)
        }.body<List<Track>>()

    suspend fun getLyrics(
        title: String,
        artist: String,
        duration: Int,
        album: String? = null,
    ) = runCatching {
        val tracks = queryLyrics(artist, title, album).filter { it.syncedLyrics != null }

        val res = tracks.bestMatchingFor(duration)?.syncedLyrics?.let(LrcLib::Lyrics)
        if (res != null) {
            return@runCatching res.text
        } else {
            throw IllegalStateException("Lyrics unavailable")
        }
    }

    suspend fun getAllLyrics(
        title: String,
        artist: String,
        duration: Int,
        album: String? = null,
        callback: (String) -> Unit,
    ) {
        val tracks = runCatching { queryLyrics(artist, title, album) }.getOrNull() ?: return
        var count = 0
        var plain = 0
        tracks.forEach {
            if (count >= 4) return@forEach
            if (it.syncedLyrics != null && duration == -1) {
                count++
                callback(it.syncedLyrics)
            } else {
                if (it.syncedLyrics != null && abs(it.duration - duration) <= 2) {
                    count++
                    callback(it.syncedLyrics)
                }
                if (count < 4 && it.plainLyrics != null && abs(it.duration - duration) <= 2 && plain == 0) {
                    count++
                    plain++
                    callback(it.plainLyrics)
                }
            }
        }
    }

    suspend fun lyrics(
        artist: String,
        title: String,
    ) = runCatching {
        queryLyrics(artist = artist, title = title, album = null)
    }

    @JvmInline
    value class Lyrics(
        val text: String,
    ) {
        val sentences: Map<Long, String>?
            get() =
                runCatching {
                    val timestampRegex = Regex("""^\[(\d{1,2}):(\d{2})(?:[.:](\d{1,3}))?](.*)""")
                    val map = java.util.TreeMap<Long, String>()
                    text.trim().lines().forEach { line ->
                        val trimmed = line.trim()
                        val match = timestampRegex.find(trimmed)
                        if (match != null) {
                            val minutes = match.groupValues[1].toLongOrNull() ?: 0L
                            val seconds = match.groupValues[2].toLongOrNull() ?: 0L
                            val fractionStr = match.groupValues[3]
                            val fraction = fractionStr.toLongOrNull() ?: 0L
                            val millis = when (fractionStr.length) {
                                1 -> fraction * 100L
                                2 -> fraction * 10L
                                3 -> fraction
                                else -> 0L
                            }
                            val totalTimeMs = minutes * 60 * 1000L + seconds * 1000L + millis
                            val lyric = match.groupValues[4].trim()
                            val existing = map[totalTimeMs]
                            if (existing == null || (existing.isBlank() && lyric.isNotBlank())) {
                                map[totalTimeMs] = lyric
                            }
                        }
                    }
                    map
                }.getOrNull()
    }
}
