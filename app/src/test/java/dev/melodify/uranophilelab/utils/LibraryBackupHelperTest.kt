package dev.melodify.uranophilelab.utils

import dev.melodify.uranophilelab.model.history.SongHistoryItem
import dev.melodify.uranophilelab.records.sharedpref.SavedLibraries
import dev.melodify.uranophilelab.records.sharedpref.SavedLibraries.Library
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class LibraryBackupHelperTest {

    @Test
    fun parseAndMerge_likedSongsIntoEmptyLibrary_restoresFavorites() {
        val json = """
            {
              "libraries_details": {},
              "saved_libraries": {
                "lists": [
                  {
                    "description": "2 songs",
                    "id": "liked_songs",
                    "image": "https://example.com/cover1.jpg",
                    "isAlbum": false,
                    "isCreatedByUser": true,
                    "name": "Liked Songs",
                    "songs": [
                      {
                        "description": "Kumar Sanu",
                        "id": "8D9YoYaT",
                        "image": "https://example.com/cover1.jpg",
                        "title": "Deewana Main Tera Deewana"
                      },
                      {
                        "description": "Kishore Kumar",
                        "id": "TzEbB-N_",
                        "image": "https://example.com/cover2.jpg",
                        "title": "Wada Karo (From \"Aa Gale Lag Jaa\")"
                      }
                    ]
                  }
                ]
              }
            }
        """.trimIndent()

        val backup = LibraryBackupHelper.parseBackupJson(json)
        assertNotNull(backup.savedLibraries)
        assertEquals(1, backup.savedLibraries?.lists?.size)

        val result = LibraryBackupHelper.mergeBackupIntoState(
            backup = backup,
            currentLibraries = null,
            currentFavorites = emptyList()
        )

        assertEquals(2, result.importedSongsCount)
        assertEquals(2, result.favoriteSongs.size)
        assertEquals("8D9YoYaT", result.favoriteSongs[0].id)
        assertEquals("Deewana Main Tera Deewana", result.favoriteSongs[0].title)
        assertEquals("Kumar Sanu", result.favoriteSongs[0].artist)
        assertEquals("https://example.com/cover1.jpg", result.favoriteSongs[0].imageUrl)
        assertEquals("TzEbB-N_", result.favoriteSongs[1].id)
    }

    @Test
    fun merge_likedSongsWithExistingFavorites_deduplicatesById() {
        val json = """
            {
              "libraries_details": {},
              "saved_libraries": {
                "lists": [
                  {
                    "description": "2 songs",
                    "id": "liked_songs",
                    "image": "",
                    "isAlbum": false,
                    "isCreatedByUser": true,
                    "name": "Liked Songs",
                    "songs": [
                      {"description": "Artist A", "id": "id1", "image": "img1", "title": "Song 1"},
                      {"description": "Artist B", "id": "id2", "image": "img2", "title": "Song 2"}
                    ]
                  }
                ]
              }
            }
        """.trimIndent()

        val existingFavorites = listOf(
            SongHistoryItem(id = "id1", title = "Song 1", artist = "Artist A", imageUrl = "img1"),
            SongHistoryItem(id = "id3", title = "Song 3", artist = "Artist C", imageUrl = "img3")
        )

        val backup = LibraryBackupHelper.parseBackupJson(json)
        val result = LibraryBackupHelper.mergeBackupIntoState(
            backup = backup,
            currentLibraries = null,
            currentFavorites = existingFavorites
        )

        assertEquals(1, result.importedSongsCount)
        assertEquals(3, result.favoriteSongs.size)
        assertEquals(listOf("id1", "id3", "id2"), result.favoriteSongs.map { it.id })
    }

    @Test
    fun merge_customPlaylistAndAlbumDetails_mergesWithoutDuplicates() {
        val json = """
            {
              "libraries_details": {
                "album_1": "{\"success\":true}"
              },
              "saved_libraries": {
                "lists": [
                  {
                    "description": "2 songs",
                    "id": "#12345",
                    "image": "imgA",
                    "isAlbum": false,
                    "isCreatedByUser": true,
                    "name": "Road Trip",
                    "songs": [
                      {"description": "A1", "id": "s1", "image": "i1", "title": "T1"},
                      {"description": "A2", "id": "s2", "image": "i2", "title": "T2"}
                    ]
                  },
                  {
                    "description": "Album Desc",
                    "id": "album_1",
                    "image": "imgAlbum",
                    "isAlbum": true,
                    "isCreatedByUser": false,
                    "name": "Cool Album",
                    "songs": []
                  }
                ]
              }
            }
        """.trimIndent()

        val existingLibraries = SavedLibraries(
            mutableListOf(
                Library(
                    id = "#12345",
                    isCreatedByUser = true,
                    isAlbum = false,
                    name = "Road Trip",
                    image = "",
                    description = "1 song",
                    songs = mutableListOf(
                        Library.Songs(id = "s1", title = "T1", description = "A1", image = "i1")
                    )
                )
            )
        )

        val backup = LibraryBackupHelper.parseBackupJson(json)
        val result = LibraryBackupHelper.mergeBackupIntoState(
            backup = backup,
            currentLibraries = existingLibraries,
            currentFavorites = emptyList()
        )

        assertEquals(1, result.importedLibrariesCount)
        assertEquals(1, result.importedSongsCount)
        assertEquals(2, result.savedLibraries.lists?.size)

        val mergedPlaylist = result.savedLibraries.lists?.first { it?.id == "#12345" }
        assertEquals(2, mergedPlaylist?.songs?.size)
        assertEquals("2 songs", mergedPlaylist?.description)
        assertEquals("imgA", mergedPlaylist?.image)
        assertEquals("{\"success\":true}", result.detailsToSave["album_1"])
    }

    @Test(expected = IllegalArgumentException::class)
    fun parseBackupJson_emptyOrInvalid_throwsIllegalArgument() {
        LibraryBackupHelper.parseBackupJson("{}")
    }

    @Test
    fun parseBackupJson_favoriteSongsArray_mergesIntoFavorites() {
        val json = """
            {
              "libraries_details": {},
              "saved_libraries": { "lists": [] },
              "favorite_songs": [
                {
                  "id": "fav_1",
                  "title": "Fav Song",
                  "artist": "Fav Artist",
                  "imageUrl": "https://example.com/fav.jpg",
                  "timestamp": 1700000000000
                }
              ]
            }
        """.trimIndent()

        val backup = LibraryBackupHelper.parseBackupJson(json)
        val result = LibraryBackupHelper.mergeBackupIntoState(backup, null, emptyList())
        assertEquals(1, result.favoriteSongs.size)
        assertEquals("fav_1", result.favoriteSongs[0].id)
        assertEquals(1700000000000L, result.favoriteSongs[0].timestamp)
    }
}
