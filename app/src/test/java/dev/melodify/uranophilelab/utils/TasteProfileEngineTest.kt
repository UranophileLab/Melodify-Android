package dev.melodify.uranophilelab.utils

import dev.melodify.uranophilelab.model.history.SongHistoryItem
import dev.melodify.uranophilelab.records.SongResponse
import dev.melodify.uranophilelab.records.sharedpref.SavedLibraries
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TasteProfileEngineTest {

    private fun makeSong(
        id: String,
        title: String,
        artist: String,
        artistId: String? = null,
        language: String? = "hindi",
        year: String? = "2023",
        duration: Double? = 210.0,
        playCount: Int? = 500_000,
        albumId: String? = "alb_$id",
        albumName: String? = "Album $id"
    ): SongResponse.Song {
        return SongResponse.Song(
            id = id,
            name = title,
            type = "song",
            year = year,
            releaseDate = null,
            duration = duration,
            label = null,
            explicitContent = false,
            playCount = playCount,
            language = language,
            hasLyrics = false,
            lyricsId = null,
            lyrics = null,
            url = null,
            copyright = null,
            album = SongResponse.Album(albumId, albumName, null),
            artists = SongResponse.Artists(
                primary = mutableListOf(SongResponse.Artist(artistId, artist, null, null, null, null)),
                featured = null,
                all = null
            ),
            image = null,
            downloadUrl = null
        )
    }

    @Test
    fun applySignal_positiveAndNegativeWeights_reflectInTasteProfile() {
        val now = 1_700_000_000_000L
        val profile = TasteProfile()

        TasteProfileEngine.applySignal(
            profile,
            SignalInput(
                songId = "s1",
                title = "Romantic Night",
                artistNames = listOf("Arijit Singh"),
                primaryArtistId = "art_arijit",
                language = "hindi",
                year = "2022",
                durationSec = 220,
                listenSec = 215,
                completed = true,
                liked = true,
                hourOfDay = 22,
                timestampMs = now
            )
        )

        TasteProfileEngine.applySignal(
            profile,
            SignalInput(
                songId = "s2",
                title = "Skippable Track",
                artistNames = listOf("Random Artist"),
                language = "english",
                year = "2018",
                durationSec = 200,
                listenSec = 5,
                skipped = true,
                skipTimeSec = 5,
                hourOfDay = 22,
                timestampMs = now
            )
        )

        assertTrue((profile.artists["arijit singh"]?.score ?: 0.0) > 4.0)
        assertEquals("art_arijit", profile.artistIds["arijit singh"])
        assertTrue((profile.artists["random artist"]?.score ?: 0.0) < 0.0)
        assertTrue((profile.moods["romantic"]?.score ?: 0.0) > 0.0)
        assertEquals(1, profile.songs["s2"]?.fastSkipCount)
        assertTrue((profile.timeBucketLanguages[TimeBucket.LATE_NIGHT.name]?.get("hindi") ?: 0.0) > 0.0)
    }

    @Test
    fun decayFactor_reducesOldSignalWeightExponentially() {
        val now = 1_700_000_000_000L
        val dayMs = 86_400_000L

        val fresh = TasteProfileEngine.decayFactor(now - dayMs, now, halfLifeDays = 21.0)
        val halfLife = TasteProfileEngine.decayFactor(now - 21 * dayMs, now, halfLifeDays = 21.0)
        val old = TasteProfileEngine.decayFactor(now - 63 * dayMs, now, halfLifeDays = 21.0)

        assertTrue(fresh > 0.95)
        assertEquals(0.5, halfLife, 0.01)
        assertEquals(0.125, old, 0.01)
    }

    @Test
    fun buildExcludedIds_excludesFastSkippedSongsAndRecentRecommendations() {
        val now = 1_700_000_000_000L
        val profile = TasteProfile()
        TasteProfileEngine.applySignal(
            profile,
            SignalInput(
                songId = "fast_skip",
                title = "Nope",
                artistNames = listOf("Artist X"),
                skipped = true,
                skipTimeSec = 4,
                listenSec = 4,
                timestampMs = now - 60_000L
            )
        )
        TasteProfileEngine.markRecommended(profile, listOf("recent_rec"), now - 60_000L)

        val excluded = TasteProfileEngine.buildExcludedIds(
            profile = profile,
            nowMs = now,
            seedSongId = "seed_1",
            queueIds = listOf("queued_1"),
            mode = RecommendationMode.AUTOPLAY
        )

        assertTrue("seed_1" in excluded)
        assertTrue("queued_1" in excluded)
        assertTrue("fast_skip" in excluded)
        assertTrue("recent_rec" in excluded)
    }

    @Test
    fun scoreAndRankCandidates_consensusAndAffinityBeatSingleTrendingTrack() {
        val now = 1_700_000_000_000L
        val profile = TasteProfile()
        TasteProfileEngine.applySignal(
            profile,
            SignalInput(
                songId = "liked_seed",
                title = "Tum Hi Ho Love",
                artistNames = listOf("Arijit Singh"),
                primaryArtistId = "arijit",
                language = "hindi",
                year = "2023",
                completed = true,
                liked = true,
                hourOfDay = 21,
                timestampMs = now - 3_600_000L
            )
        )

        val consensusSong = makeSong("c1", "Dil Love Ballad", "Arijit Singh", language = "hindi", year = "2023", playCount = 1_000_000)
        val trendingOther = makeSong("t1", "Unrelated Pop", "Stranger", language = "english", year = "2019", playCount = 1_000_000)
        val karaoke = makeSong("k1", "Dil Love Ballad (Karaoke)", "Cover Band", language = "hindi", year = "2023", playCount = 500_000)

        val batches = listOf(
            CandidateBatch(listOf(consensusSong, karaoke), CandidateSource.SONG_SUGGESTIONS, "seedA"),
            CandidateBatch(listOf(consensusSong), CandidateSource.FAVORITE_SUGGESTIONS, "seedB"),
            CandidateBatch(listOf(trendingOther), CandidateSource.TRENDING_FALLBACK, "trend")
        )

        val ranked = TasteProfileEngine.scoreAndRankCandidates(
            batches = batches,
            profile = profile,
            excludedIds = emptySet(),
            mode = RecommendationMode.HOME_FEED,
            limit = 10,
            hourOfDay = 21,
            nowMs = now
        )

        assertTrue(ranked.isNotEmpty())
        assertEquals("c1", ranked.first().song.id)
        assertEquals(2, ranked.first().consensusCount)
        assertEquals(RecommendationReason.CONSENSUS_PICK, ranked.first().reason)
        assertTrue(ranked.first().score > ranked.first { it.song.id == "t1" }.score)
        assertTrue(ranked.first { it.song.id == "k1" }.breakdown.derivativePenalty < 0.0)
    }

    @Test
    fun rerankWithDiversity_preventsBackToBackSameArtist() {
        val sameArtistSongs = (1..5).map { i ->
            ScoredCandidate(
                song = makeSong("a$i", "Track A $i", "Artist A", albumId = "alb_a$i"),
                score = 100.0 - i,
                primarySource = CandidateSource.SONG_SUGGESTIONS,
                consensusCount = 1,
                reason = RecommendationReason.SEED_SIMILAR,
                isExploration = false,
                breakdown = ScoreBreakdown()
            )
        }
        val otherSongs = listOf("Artist B", "Artist C", "Artist D", "Artist E").mapIndexed { idx, artist ->
            ScoredCandidate(
                song = makeSong("o$idx", "Other $idx", artist, albumId = "alb_o$idx"),
                score = 80.0 - idx,
                primarySource = CandidateSource.DISCOVERY_SEARCH,
                consensusCount = 1,
                reason = RecommendationReason.DISCOVERY,
                isExploration = true,
                breakdown = ScoreBreakdown()
            )
        }

        val reranked = TasteProfileEngine.rerankWithDiversity(
            candidates = sameArtistSongs + otherSongs,
            limit = 6,
            mode = RecommendationMode.HOME_FEED
        )

        assertEquals(6, reranked.size)
        for (i in 0 until reranked.size - 1) {
            val a1 = TasteProfileEngine.primaryArtistName(reranked[i].song)
            val a2 = TasteProfileEngine.primaryArtistName(reranked[i + 1].song)
            assertNotEquals("Found back-to-back tracks from $a1 at index $i", a1, a2)
        }
    }

    @Test
    fun buildHomeSeedPlan_blendsDistinctArtistsAndGeneratesExplainableSubtitle() {
        val now = 1_700_000_000_000L
        val profile = TasteProfile()
        TasteProfileEngine.applySignal(
            profile,
            SignalInput(
                songId = "h1",
                title = "Midnight Rain",
                artistNames = listOf("Taylor Swift"),
                primaryArtistId = "ts",
                language = "english",
                completed = true,
                liked = true,
                hourOfDay = 23,
                timestampMs = now - 10_000L
            )
        )
        TasteProfileEngine.applySignal(
            profile,
            SignalInput(
                songId = "h2",
                title = "Blinding Lights",
                artistNames = listOf("The Weeknd"),
                primaryArtistId = "wk",
                language = "english",
                completed = true,
                hourOfDay = 23,
                timestampMs = now - 20_000L
            )
        )

        val favorites = listOf(
            SongHistoryItem("h2", "Blinding Lights", "The Weeknd", "", now - 20_000L)
        )
        val history = listOf(
            SongHistoryItem("h1", "Midnight Rain", "Taylor Swift", "", now - 10_000L)
        )

        val plan = TasteProfileEngine.buildHomeSeedPlan(
            profile = profile,
            songHistory = history,
            favoriteSongs = favorites,
            hourOfDay = 23,
            nowMs = now
        )

        assertEquals("h1", plan.primarySeedSongId)
        assertEquals("h2", plan.secondarySeedSongId)
        assertEquals("Made For Tonight", plan.feedTitle)
        assertTrue(plan.feedSubtitle.contains("Taylor Swift"))
        assertTrue(plan.feedSubtitle.contains("The Weeknd"))
        assertNotNull(plan.contextQuery)
    }

    @Test
    fun bootstrapFromExistingData_importsHistoryFavoritesAndUserPlaylistsOnce() {
        val profile = TasteProfile()
        val history = listOf(SongHistoryItem("id1", "Love Song", "Artist One", "img", 1000L))
        val favorites = listOf(SongHistoryItem("id2", "Sad Song", "Artist Two", "img", 2000L))
        val libraries = SavedLibraries(
            mutableListOf(
                SavedLibraries.Library(
                    id = "#123",
                    isCreatedByUser = true,
                    isAlbum = false,
                    name = "Chill Mix",
                    image = "",
                    description = "1 song",
                    songs = mutableListOf(SavedLibraries.Library.Songs("id3", "Lofi Study", "Artist Three", ""))
                )
            )
        )

        TasteProfileEngine.bootstrapFromExistingData(profile, history, favorites, libraries)
        assertTrue(profile.bootstrapped)
        assertTrue(profile.songs.containsKey("id1"))
        assertTrue(profile.songs["id2"]?.liked == true)
        assertTrue(profile.songs["id3"]?.addedToPlaylist == true)
        assertFalse(profile.artists.isEmpty())

        // Idempotent second call shouldn't duplicate interaction count
        val countBefore = profile.totalInteractions
        TasteProfileEngine.bootstrapFromExistingData(profile, history, favorites, libraries)
        assertEquals(countBefore, profile.totalInteractions)
    }

    @Test
    fun rankPopularSongs_filtersSpamAndRanksByPopularityConsensusAndRecency() {
        val now = 1_700_000_000_000L
        val profile = TasteProfile()
        TasteProfileEngine.applySignal(
            profile,
            SignalInput(
                songId = "pref_lang",
                title = "Love",
                artistNames = listOf("Arijit Singh"),
                language = "hindi",
                completed = true,
                liked = true,
                timestampMs = now
            )
        )

        val megaHit = makeSong("p1", "Mega Hit", "Arijit Singh", language = "hindi", year = "2026", playCount = 50_000_000)
        val sameArtist2 = makeSong("p2", "Another Hit", "Arijit Singh", language = "hindi", year = "2026", playCount = 45_000_000)
        val hitOther = makeSong("p3", "Global Anthem", "Ed Sheeran", language = "english", year = "2026", playCount = 40_000_000)
        val workoutSpam = makeSong("spam", "No Lie", "Random", language = "english", year = "2026", playCount = 99_000_000, albumName = "hot girls workout")
        val karaoke = makeSong("kar", "Mega Hit (Karaoke)", "Cover", language = "hindi", year = "2026", playCount = 20_000_000)

        val ranked = TasteProfileEngine.rankPopularSongs(
            batches = listOf(
                CandidateBatch(listOf(megaHit, sameArtist2, workoutSpam, karaoke), CandidateSource.TRENDING_FALLBACK, "q1"),
                CandidateBatch(listOf(megaHit, hitOther), CandidateSource.TRENDING_FALLBACK, "q2")
            ),
            profile = profile,
            limit = 10,
            currentYear = 2026,
            nowMs = now
        )

        assertTrue(ranked.none { it.id == "spam" })
        assertTrue(ranked.none { it.id == "kar" })
        assertEquals("p1", ranked[0].id)
        // Must not place two Arijit Singh songs back-to-back
        assertNotEquals(
            TasteProfileEngine.primaryArtistName(ranked[0]),
            TasteProfileEngine.primaryArtistName(ranked[1])
        )
        assertEquals("Arijit Singh · 2026", TasteProfileEngine.formatSongSubtitle(megaHit))
    }
}
