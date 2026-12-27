package dev.melodify.uranophilelab.utils

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import com.samyak.lrclib.LrcLib
import kotlinx.coroutines.runBlocking
import dev.melodify.uranophilelab.records.SongResponse.Song
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import org.jaudiotagger.tag.images.ArtworkFactory
import org.jaudiotagger.tag.mp4.field.Mp4TagReverseDnsField
import java.io.File
import java.io.FileOutputStream
import java.net.URL

object TrackDownloader {
    private const val TAG = "TrackDownloader"
    private const val MAX_ARTWORK_BYTES = 5L * 1024L * 1024L
    private val mainHandler = Handler(Looper.getMainLooper())

    enum class DownloadFormat(
        val label: String,
        val extension: String,
        val mimeType: String,
        val description: String
    ) {
        M4A(
            label = "M4A (AAC)",
            extension = "m4a",
            mimeType = "audio/mp4",
            description = "Native format — best quality, no conversion needed"
        );

        companion object {
            fun fromExtension(ext: String?): DownloadFormat = M4A
        }
    }

    private fun sanitizeFilename(name: String?): String {
        if (name.isNullOrBlank()) return "Untitled"
        return name.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim()
    }

    fun isAlreadyDownloaded(title: String?, songId: String? = null): Boolean {
        return getDownloadedFile(title, songId) != null
    }

    fun getDownloadedFile(title: String?, songId: String? = null): File? {
        if (title.isNullOrBlank() && songId.isNullOrBlank()) return null
        val musicDir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
            "Melodify"
        )
        if (!musicDir.exists()) return null
        val safeTitle = sanitizeFilename(title)
        val safeId = songId?.takeIf { it.isNotBlank() }?.let { sanitizeFilename(it) }
        for (fmt in DownloadFormat.values()) {
            if (safeId != null) {
                val idSpecific = File(musicDir, "${safeTitle}_${safeId}.${fmt.extension}")
                if (idSpecific.exists() && idSpecific.length() > 0) return idSpecific
            }
            if (!title.isNullOrBlank()) {
                val f1 = File(musicDir, "$safeTitle.${fmt.extension}")
                if (f1.exists() && f1.length() > 0) return f1
                val f2 = File(musicDir, "$title.${fmt.extension}")
                if (f2.exists() && f2.length() > 0) return f2
            }
        }
        return null
    }

    fun getDownloadedTracks(context: Context): MutableList<DownloadedTrack?> {
        val data: MutableList<DownloadedTrack?> = ArrayList()
        val musicDir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
            "Melodify"
        )
        if (!musicDir.exists()) return data

        val files = musicDir.listFiles() ?: return data
        val uidFieldIdPrefix = "----:" + context.packageName + ":"
        val uidFieldId = uidFieldIdPrefix + "TrackUID"

        for (file in files) {
            if (!file.isFile || file.length() == 0L) continue
            try {
                val f = AudioFileIO.read(file)
                val tag = f.tag
                val audioHeader = f.audioHeader
                val title: String? = if (tag != null) tag.getFirst(FieldKey.TITLE) else file.name
                val artist: String? = if (tag != null) tag.getFirst(FieldKey.ARTIST) else ""
                val album: String? = if (tag != null) tag.getFirst(FieldKey.ALBUM) else ""
                val year: String? = if (tag != null) tag.getFirst(FieldKey.YEAR) else ""
                val bitrate = if (audioHeader != null) audioHeader.bitRate.toString() else "344"
                val trackLength = audioHeader?.trackLength?.toString() ?: "0"

                var trackUID: String? = null
                if (tag != null) {
                    val field = tag.getFirstField(uidFieldId)
                    if (field != null) {
                        try {
                            trackUID = field.toString()
                            try {
                                val m = field.javaClass.getMethod("getContent")
                                val `val` = m.invoke(field)
                                if (`val` != null) trackUID = `val`.toString()
                            } catch (_: NoSuchMethodException) {
                            }
                        } catch (_: Exception) {
                        }
                    } else {
                        val it = tag.fields
                        while (it.hasNext()) {
                            val fField = it.next()
                            val id = fField.id
                            if (id != null && id.equals(uidFieldId, ignoreCase = true)) {
                                try {
                                    trackUID = fField.toString()
                                    break
                                } catch (_: Exception) {
                                }
                            }
                        }
                    }

                    if (trackUID.isNullOrEmpty()) {
                        val comment = tag.getFirst(FieldKey.COMMENT)
                        if (!comment.isNullOrEmpty()) {
                            trackUID = if (comment.startsWith("TrackUID:")) {
                                comment.removePrefix("TrackUID:")
                            } else {
                                comment
                            }
                        }
                    }
                }

                val coverImage = if (tag != null) tag.firstArtwork?.binaryData else null
                val bitmap = if (coverImage != null) decodeSampledBitmapFromByteArray(coverImage, 128, 128) else null

                val downloadedTrack = DownloadedTrack(
                    file, title, artist, album, year, bitrate, trackLength, bitmap, trackUID
                )
                data.add(downloadedTrack)
            } catch (e: Exception) {
                Log.e(TAG, "Error reading file ${file.name}: " + e.message)
            }
        }
        return data
    }

    private fun decodeSampledBitmapFromByteArray(data: ByteArray, reqWidth: Int, reqHeight: Int): Bitmap? {
        return try {
            val options = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            BitmapFactory.decodeByteArray(data, 0, data.size, options)
            options.inSampleSize = calculateInSampleSize(options, reqWidth, reqHeight)
            options.inJustDecodeBounds = false
            BitmapFactory.decodeByteArray(data, 0, data.size, options)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to decode sampled artwork", e)
            null
        }
    }

    private fun calculateInSampleSize(options: BitmapFactory.Options, reqWidth: Int, reqHeight: Int): Int {
        val (height: Int, width: Int) = options.outHeight to options.outWidth
        var inSampleSize = 1
        if (height > reqHeight || width > reqWidth) {
            val halfHeight: Int = height / 2
            val halfWidth: Int = width / 2
            while (halfHeight / inSampleSize >= reqHeight && halfWidth / inSampleSize >= reqWidth) {
                inSampleSize *= 2
            }
        }
        return inSampleSize
    }

    fun deleteDownloadedTrack(context: Context, track: DownloadedTrack): Boolean {
        var deleted = false
        try {
            val file = track.file
            if (file != null && file.exists()) {
                val path = file.absolutePath
                deleted = file.delete()
                runCatching {
                    val resolver = context.contentResolver
                    val audioUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                        MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                    else MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                    resolver.delete(
                        audioUri,
                        "${MediaStore.Audio.Media.DATA} = ?",
                        arrayOf(path)
                    )
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error deleting track: ${e.message}", e)
        }
        return deleted
    }

    fun deleteDownloadedSong(context: Context, songTitle: String?): Boolean {
        if (songTitle.isNullOrBlank()) return false
        val musicDir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
            "Melodify"
        )
        if (!musicDir.exists()) return false
        val safeTitle = sanitizeFilename(songTitle)
        var anyDeleted = false
        val filesToCheck = mutableListOf<File>()
        for (fmt in DownloadFormat.values()) {
            filesToCheck.add(File(musicDir, "$safeTitle.${fmt.extension}"))
            filesToCheck.add(File(musicDir, "$songTitle.${fmt.extension}"))
        }
        for (f in filesToCheck) {
            if (f.exists()) {
                val path = f.absolutePath
                if (f.delete()) {
                    anyDeleted = true
                    runCatching {
                        val resolver = context.contentResolver
                        val audioUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                        else MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                        resolver.delete(
                            audioUri,
                            "${MediaStore.Audio.Media.DATA} = ?",
                            arrayOf(path)
                        )
                    }
                }
            }
        }
        return anyDeleted
    }

    fun downloadAndEmbedMetadata(
        context: Context,
        song: Song,
        format: DownloadFormat = DownloadFormat.M4A,
        listener: TrackDownloadListener
    ) {
        val appContext = context.applicationContext
        val currentSongUrl = MusicPlayerManager.SONG_URL
        val rawAudioUrl = MusicPlayerManager.getDownloadUrl(song.downloadUrl).takeIf { it.isNotBlank() }
            ?: song.downloadUrl?.lastOrNull { !it?.url.isNullOrBlank() }?.url
            ?: if (song.id == MusicPlayerManager.MUSIC_ID && !currentSongUrl.isNullOrBlank()) currentSongUrl else ""
        val audioUrl = rawAudioUrl.replaceFirst(Regex("^http://", RegexOption.IGNORE_CASE), "https://")
        val imageUrl = (song.image?.lastOrNull()?.url ?: "").replaceFirst(Regex("^http://", RegexOption.IGNORE_CASE), "https://")
        val title = song.name()
        val safeTitle = sanitizeFilename(title)
        val safeId = song.id?.takeIf { it.isNotBlank() }?.let { sanitizeFilename(it) }
        val fileBaseName = if (safeId != null) "${safeTitle}_${safeId}" else safeTitle
        val artist = song.artists?.primary?.firstOrNull()?.name() ?: ""
        val albumArtist = song.artists?.all?.mapNotNull { it?.name() }
            ?.joinToString(", ") ?: artist
        val album = song.album?.name() ?: ""
        val duration = song.duration?.toInt() ?: -1

        if (audioUrl.isBlank()) {
            mainHandler.post { listener.onError("Audio URL is unavailable") }
            return
        }

        Thread {
            mainHandler.post { listener.onStarted() }
            Log.d(TAG, "Downloading [${format.label}] and embedding metadata for: $title")
            val uniqueSuffix = System.nanoTime()
            var tempM4aFile: File? = null
            var artworkFile: File? = null

            try {
                tempM4aFile = File(appContext.cacheDir, "${fileBaseName}_${uniqueSuffix}_raw.mp4")
                downloadUrlToFile(audioUrl, tempM4aFile)

                val plainLyrics: String? = song.lyrics?.lyrics()?.takeIf { it.isNotBlank() }
                val lrcLyrics: String? = runCatching {
                    runBlocking {
                        LrcLib.getLyrics(title = title, artist = artist, duration = duration).getOrNull()
                            ?: LrcLib.getLyrics(title = title, artist = artist, duration = -1).getOrNull()
                    }
                }.getOrNull()
                val lyricsToEmbed: String? = lrcLyrics ?: plainLyrics

                val candidateArtwork = File(appContext.cacheDir, "${fileBaseName}_${uniqueSuffix}_artwork.jpg")
                artworkFile = candidateArtwork
                val artworkDownloaded = if (imageUrl.isNotBlank()) {
                    runCatching {
                        downloadUrlToFile(imageUrl, candidateArtwork)
                    }.isSuccess
                } else {
                    false
                }

                embedTagsIntoM4a(
                    context = appContext,
                    file = tempM4aFile,
                    title = title,
                    artist = artist,
                    albumArtist = albumArtist,
                    album = album,
                    song = song,
                    artworkFile = if (artworkDownloaded) candidateArtwork else null,
                    lyrics = lyricsToEmbed
                )
                val taggedFile: File = tempM4aFile

                val resolver = appContext.contentResolver
                val displayFileName = "$fileBaseName.${DownloadFormat.M4A.extension}"
                val audioCollection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                    MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                else MediaStore.Audio.Media.EXTERNAL_CONTENT_URI

                // Avoid MediaStore creating "Song (1).m4a" on re-download
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    runCatching {
                        resolver.delete(
                            audioCollection,
                            "${MediaStore.Audio.Media.DISPLAY_NAME} = ? AND ${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ?",
                            arrayOf(displayFileName, "${Environment.DIRECTORY_MUSIC}/Melodify%")
                        )
                    }
                }

                val values = getContentValues(fileBaseName, title, artist, album, song.id, DownloadFormat.M4A)
                val newUri = resolver.insert(audioCollection, values)
                    ?: throw Exception("Failed to insert into MediaStore")

                taggedFile.inputStream().use { inp ->
                    resolver.openOutputStream(newUri)?.use { out ->
                        inp.copyTo(out)
                    } ?: throw Exception("Failed to open MediaStore output stream")
                }

                taggedFile.delete()
                candidateArtwork.delete()

                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                    appContext.sendBroadcast(Intent(Intent.ACTION_MEDIA_SCANNER_SCAN_FILE, newUri))
                }

                Log.d(TAG, "✅ Downloaded and tagged [M4A]: $title")
                mainHandler.post { listener.onFinished() }
            } catch (e: Exception) {
                Log.e(TAG, "Error downloading track: ${e.message}", e)
                mainHandler.post { listener.onError(e.message ?: "Unknown download error") }
            } finally {
                tempM4aFile?.let { if (it.exists()) it.delete() }
                artworkFile?.let { if (it.exists()) it.delete() }
            }
        }.start()
    }

    private fun downloadUrlToFile(urlString: String, destination: File) {
        val conn = (URL(urlString).openConnection() as java.net.HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 30000
            instanceFollowRedirects = true
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw java.io.IOException("HTTP $code downloading $urlString")
            }
            conn.inputStream.use { inp ->
                FileOutputStream(destination).use { out ->
                    inp.copyTo(out)
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun embedTagsIntoM4a(
        context: Context,
        file: File,
        title: String,
        artist: String,
        albumArtist: String,
        album: String,
        song: Song,
        artworkFile: File?,
        lyrics: String?
    ) {
        val audioFile = AudioFileIO.read(file)
        val tag = audioFile.getTagOrCreateAndSetDefault()
        tag.setField(FieldKey.TITLE, title)
        tag.setField(FieldKey.ARTIST, artist)
        if (albumArtist.isNotBlank()) tag.setField(FieldKey.ALBUM_ARTIST, albumArtist)
        tag.setField(FieldKey.ALBUM, album)
        if (!song.year.isNullOrBlank()) tag.setField(FieldKey.YEAR, song.year)
        if (!song.language.isNullOrBlank()) tag.setField(FieldKey.LANGUAGE, song.language)
        if (!song.label.isNullOrBlank()) tag.setField(FieldKey.RECORD_LABEL, song.label)
        if (!song.copyright.isNullOrBlank()) tag.setField(FieldKey.COPYRIGHT, song.copyright)
        if (!lyrics.isNullOrBlank()) tag.setField(FieldKey.LYRICS, lyrics)
        if (!song.id.isNullOrBlank()) {
            tag.setField(Mp4TagReverseDnsField("----", context.packageName, "TrackUID", song.id))
        }
        if (artworkFile != null && artworkFile.exists() && artworkFile.length() in 1..MAX_ARTWORK_BYTES) {
            runCatching {
                val artwork = org.jaudiotagger.tag.images.StandardArtwork().apply {
                    binaryData = artworkFile.readBytes()
                    mimeType = "image/jpeg"
                }
                tag.deleteArtworkField()
                tag.setField(artwork)
            }.onFailure { e ->
                Log.e(TAG, "Failed to embed artwork into M4A: ${e.message}")
            }
        }
        audioFile.setTag(tag)
        audioFile.commit()
    }

    private fun getContentValues(
        displayName: String,
        title: String?,
        artist: String?,
        album: String?,
        id: String?,
        format: DownloadFormat = DownloadFormat.M4A
    ): ContentValues {
        val values = ContentValues()
        values.put(MediaStore.Audio.Media.DISPLAY_NAME, "$displayName.${format.extension}")
        values.put(MediaStore.Audio.Media.MIME_TYPE, format.mimeType)
        values.put(MediaStore.Audio.Media.IS_MUSIC, true)
        values.put(MediaStore.Audio.Media.TITLE, title)
        values.put(MediaStore.Audio.Media.ARTIST, artist)
        values.put(MediaStore.Audio.Media.ALBUM, album)
        values.put(MediaStore.Audio.Media.RELATIVE_PATH, Environment.DIRECTORY_MUSIC + "/Melodify")
        return values
    }

    interface TrackDownloadListener {
        fun onStarted()
        fun onFinished()
        fun onError(errorMessage: String?)
    }

    data class DownloadedTrack(
        val file: File?,
        val title: String?,
        val artist: String?,
        val album: String?,
        val year: String?,
        val bitrate: String?,
        val trackLength: String?,
        val coverImage: Bitmap?,
        val trackUID: String?
    )
}
