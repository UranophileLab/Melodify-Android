package dev.melodify.uranophilelab.utils

import com.google.gson.Gson
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import dev.melodify.uranophilelab.model.history.SongHistoryItem
import dev.melodify.uranophilelab.records.sharedpref.SavedLibraries
import dev.melodify.uranophilelab.records.sharedpref.SavedLibraries.Library

object LibraryBackupHelper {

    data class LibraryBackupData(
        val savedLibraries: SavedLibraries?,
        val librariesDetails: Map<String, String>,
        val favoriteSongs: List<SongHistoryItem>
    )

    data class MergeResult(
        val savedLibraries: SavedLibraries,
        val favoriteSongs: List<SongHistoryItem>,
        val detailsToSave: Map<String, String>,
        val importedLibrariesCount: Int,
        val importedSongsCount: Int
    )

    private val gson = Gson()

    fun exportToJson(sharedPreferenceManager: SharedPreferenceManager): String {
        sharedPreferenceManager.syncLikedSongsLibrary()
        val savedLibrariesObj = sharedPreferenceManager.savedLibrariesData
        val exportMap = LinkedHashMap<String, Any?>()
        exportMap["saved_libraries"] = savedLibrariesObj

        val detailsMap = LinkedHashMap<String, String>()
        savedLibrariesObj?.lists?.forEach { lib ->
            if (lib != null && !lib.id.isNullOrBlank()) {
                val detailJson = sharedPreferenceManager.getJson(lib.id)
                if (!detailJson.isNullOrEmpty()) {
                    detailsMap[lib.id] = detailJson
                }
            }
        }
        exportMap["libraries_details"] = detailsMap
        exportMap["favorite_songs"] = sharedPreferenceManager.favoriteSongs
        return gson.toJson(exportMap)
    }

    fun parseBackupJson(importJson: String): LibraryBackupData {
        if (importJson.isBlank()) {
            throw IllegalArgumentException("Empty library file")
        }
        val rootElement = JsonParser.parseString(importJson)
        if (!rootElement.isJsonObject) {
            throw IllegalArgumentException("Invalid library JSON format")
        }
        val rootObj = rootElement.asJsonObject

        val savedLibraries: SavedLibraries? = when {
            rootObj.has("saved_libraries") && rootObj.get("saved_libraries").isJsonObject -> {
                gson.fromJson(rootObj.getAsJsonObject("saved_libraries"), SavedLibraries::class.java)
            }
            rootObj.has("lists") && rootObj.get("lists").isJsonArray -> {
                gson.fromJson(rootObj, SavedLibraries::class.java)
            }
            else -> null
        }

        val detailsMap = LinkedHashMap<String, String>()
        if (rootObj.has("libraries_details") && rootObj.get("libraries_details").isJsonObject) {
            val detailsObj = rootObj.getAsJsonObject("libraries_details")
            for ((key, value) in detailsObj.entrySet()) {
                if (value.isJsonNull) continue
                val detailStr = if (value.isJsonPrimitive) value.asString else value.toString()
                if (detailStr.isNotEmpty()) {
                    detailsMap[key] = detailStr
                }
            }
        }

        val favoriteSongs: List<SongHistoryItem> =
            if (rootObj.has("favorite_songs") && rootObj.get("favorite_songs").isJsonArray) {
                val listType = object : TypeToken<List<SongHistoryItem>>() {}.type
                gson.fromJson<List<SongHistoryItem>>(rootObj.getAsJsonArray("favorite_songs"), listType)
                    ?.filterNotNull()
                    ?: emptyList()
            } else {
                emptyList()
            }

        if (savedLibraries?.lists == null && favoriteSongs.isEmpty()) {
            throw IllegalArgumentException("No libraries found in file")
        }

        return LibraryBackupData(
            savedLibraries = savedLibraries,
            librariesDetails = detailsMap,
            favoriteSongs = favoriteSongs
        )
    }

    fun mergeBackupIntoState(
        backup: LibraryBackupData,
        currentLibraries: SavedLibraries?,
        currentFavorites: List<SongHistoryItem>
    ): MergeResult {
        val mergedFavorites = currentFavorites.toMutableList()
        val seenFavoriteIds = mergedFavorites
            .mapNotNull { it.id?.trim()?.takeIf { id -> id.isNotBlank() } }
            .toMutableSet()

        var importedSongsCount = 0
        var importedLibrariesCount = 0

        for (fav in backup.favoriteSongs) {
            val cleanId = fav.id?.trim()
            if (!cleanId.isNullOrBlank() && seenFavoriteIds.add(cleanId)) {
                mergedFavorites.add(fav.copy(id = cleanId))
                importedSongsCount++
            }
        }

        val mergedLists: MutableList<Library?> = ArrayList(
            currentLibraries?.lists?.filterNotNull() ?: emptyList()
        )
        val detailsToSave = LinkedHashMap<String, String>()

        backup.savedLibraries?.lists?.filterNotNull()?.forEach { importedLib ->
            val libId = importedLib.id?.trim()
            if (libId.isNullOrBlank()) return@forEach

            if (libId == "liked_songs") {
                importedLib.songs?.filterNotNull()?.forEach { song ->
                    val cleanId = song.id?.trim()
                    if (!cleanId.isNullOrBlank() && seenFavoriteIds.add(cleanId)) {
                        mergedFavorites.add(
                            SongHistoryItem(
                                id = cleanId,
                                title = song.title,
                                artist = song.description,
                                imageUrl = song.image
                            )
                        )
                        importedSongsCount++
                    }
                }
                return@forEach
            }

            val existingIdx = mergedLists.indexOfFirst { it?.id == libId }
            if (existingIdx == -1) {
                mergedLists.add(importedLib)
                importedLibrariesCount++
            } else if (importedLib.isCreatedByUser) {
                val existing = mergedLists.getOrNull(existingIdx) ?: return@forEach
                val existingSongs = ArrayList(existing.songs?.filterNotNull() ?: emptyList<Library.Songs?>())
                val seenSongIds = existingSongs
                    .mapNotNull { it?.id?.trim()?.takeIf { id -> id.isNotBlank() } }
                    .toMutableSet()

                var addedToPlaylist = 0
                importedLib.songs?.filterNotNull()?.forEach { song ->
                    val cleanId = song.id?.trim()
                    if (!cleanId.isNullOrBlank() && seenSongIds.add(cleanId)) {
                        existingSongs.add(song)
                        addedToPlaylist++
                    }
                }

                if (addedToPlaylist > 0) {
                    val newDesc = "${existingSongs.size} ${if (existingSongs.size == 1) "song" else "songs"}"
                    val newImage = if (existing.image.isNullOrBlank() || existing.image == "<shimmer>") {
                        importedLib.image ?: existingSongs.firstOrNull { !it?.image.isNullOrBlank() }?.image ?: existing.image
                    } else {
                        existing.image
                    }
                    mergedLists[existingIdx] = existing.copy(
                        description = newDesc,
                        image = newImage,
                        songs = existingSongs
                    )
                    importedSongsCount += addedToPlaylist
                }
            }

            val detailJson = backup.librariesDetails[libId]
            if (!detailJson.isNullOrEmpty()) {
                detailsToSave[libId] = detailJson
            }
        }

        return MergeResult(
            savedLibraries = SavedLibraries(mergedLists),
            favoriteSongs = mergedFavorites,
            detailsToSave = detailsToSave,
            importedLibrariesCount = importedLibrariesCount,
            importedSongsCount = importedSongsCount
        )
    }

    fun importFromJson(
        importJson: String,
        sharedPreferenceManager: SharedPreferenceManager
    ): MergeResult {
        val backup = parseBackupJson(importJson)
        val result = mergeBackupIntoState(
            backup = backup,
            currentLibraries = sharedPreferenceManager.savedLibrariesData,
            currentFavorites = sharedPreferenceManager.favoriteSongs
        )

        sharedPreferenceManager.savedLibrariesData = result.savedLibraries
        sharedPreferenceManager.favoriteSongs = result.favoriteSongs
        result.detailsToSave.forEach { (id, detailJson) ->
            sharedPreferenceManager.putJson(id, detailJson)
        }
        sharedPreferenceManager.syncLikedSongsLibrary()

        return result
    }
}
