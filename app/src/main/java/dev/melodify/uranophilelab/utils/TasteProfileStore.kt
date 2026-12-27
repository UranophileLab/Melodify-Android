package dev.melodify.uranophilelab.utils

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.gson.Gson
import dev.melodify.uranophilelab.BaseApplicationClass
import java.util.Calendar

/**
 * Thread-safe, Room-backed local persistence for the user's [TasteProfile].
 * Stores data exclusively on-device inside [SharedPreferenceManager]'s Room database
 * under [STORAGE_KEY] (preserved when clearing API cache).
 */
object TasteProfileStore {
    private const val TAG = "TasteProfileStore"
    const val STORAGE_KEY = "recommendation_taste_profile_v1"
    private const val SAVE_DEBOUNCE_MS = 1200L

    private val lock = Any()
    private val gson = Gson()
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var cachedProfile: TasteProfile? = null
    private var savePending = false

    private val persistExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()

    private val flushRunnable = Runnable {
        persistExecutor.execute { persistNow() }
    }

    private fun resolvePrefs(context: Context? = null): SharedPreferenceManager? {
        return BaseApplicationClass.sharedPreferenceManager
            ?: context?.applicationContext?.let { SharedPreferenceManager.getInstance(it) }
    }

    /**
     * Loads (and once-bootstraps) the taste profile from local storage.
     * Safe to call from any thread.
     */
    fun getProfile(context: Context? = null): TasteProfile {
        synchronized(lock) {
            cachedProfile?.let { return it }

            val prefs = resolvePrefs(context)
            val loaded = try {
                val json = prefs?.getJson(STORAGE_KEY)
                if (!json.isNullOrBlank()) {
                    gson.fromJson(json, TasteProfile::class.java)?.takeIf { isValidProfile(it) }
                } else {
                    null
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to deserialize taste profile; starting fresh: ${e.message}")
                null
            }

            val profile = loaded ?: TasteProfile()
            ensureMapsInitialized(profile)

            if (!profile.bootstrapped && prefs != null) {
                val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
                TasteProfileEngine.bootstrapFromExistingData(
                    profile = profile,
                    songHistory = prefs.songHistory,
                    favoriteSongs = prefs.favoriteSongs,
                    savedLibraries = prefs.savedLibrariesData,
                    defaultHourOfDay = hour
                )
                cachedProfile = profile
                scheduleSave()
            } else {
                cachedProfile = profile
            }

            return profile
        }
    }

    /**
     * Returns a fast, type-safe deep copy for read-only scoring without holding [lock]
     * or relying on Gson round-tripping.
     */
    fun snapshot(context: Context? = null): TasteProfile {
        synchronized(lock) {
            return deepCopy(getProfile(context))
        }
    }

    /**
     * Mutates the active profile under lock and schedules a debounced async Room write.
     */
    fun mutate(context: Context? = null, immediate: Boolean = false, block: (TasteProfile) -> Unit) {
        synchronized(lock) {
            val profile = getProfile(context)
            block(profile)
            if (immediate) {
                mainHandler.removeCallbacks(flushRunnable)
                savePending = false
                persistLocked(context, profile)
            } else {
                scheduleSave()
            }
        }
    }

    private fun scheduleSave() {
        if (savePending) return
        savePending = true
        mainHandler.postDelayed(flushRunnable, SAVE_DEBOUNCE_MS)
    }

    fun persistNow(context: Context? = null) {
        synchronized(lock) {
            savePending = false
            val profile = cachedProfile ?: return
            persistLocked(context, profile)
        }
    }

    private fun persistLocked(context: Context?, profile: TasteProfile) {
        val prefs = resolvePrefs(context) ?: return
        try {
            val json = gson.toJson(profile)
            prefs.putJson(STORAGE_KEY, json)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to persist taste profile: ${e.message}")
        }
    }

    /**
     * Clears the taste profile completely (e.g. when the user resets personalization).
     */
    fun reset(context: Context? = null) {
        synchronized(lock) {
            mainHandler.removeCallbacks(flushRunnable)
            savePending = false
            val fresh = TasteProfile(bootstrapped = true, lastUpdatedMs = System.currentTimeMillis())
            cachedProfile = fresh
            persistLocked(context, fresh)
        }
    }

    /**
     * Guards against legacy/corrupted JSON where R8/Gson may have deserialized generic Map values
     * as [com.google.gson.internal.LinkedTreeMap] instead of typed model instances.
     */
    private fun isValidProfile(profile: TasteProfile): Boolean {
        return try {
            ensureMapsInitialized(profile)
            fun allMatch(values: Collection<*>, expected: Class<*>): Boolean {
                for (v in values) {
                    if (v != null && !expected.isInstance(v)) return false
                }
                return true
            }
            allMatch(profile.artists.values, AffinityEntry::class.java) &&
                allMatch(profile.languages.values, AffinityEntry::class.java) &&
                allMatch(profile.eras.values, AffinityEntry::class.java) &&
                allMatch(profile.albums.values, AffinityEntry::class.java) &&
                allMatch(profile.labels.values, AffinityEntry::class.java) &&
                allMatch(profile.moods.values, AffinityEntry::class.java) &&
                allMatch(profile.songs.values, SongSignalRecord::class.java)
        } catch (e: Exception) {
            Log.w(TAG, "Invalid taste profile detected; resetting: ${e.message}")
            false
        }
    }

    private fun deepCopyAffinityMap(src: Map<String, AffinityEntry>): MutableMap<String, AffinityEntry> {
        val copy = HashMap<String, AffinityEntry>(src.size)
        for ((k, v) in src) {
            copy[k] = v.copy()
        }
        return copy
    }

    private fun deepCopyBucketMap(
        src: Map<String, MutableMap<String, Double>>
    ): MutableMap<String, MutableMap<String, Double>> {
        val copy = HashMap<String, MutableMap<String, Double>>(src.size)
        for ((bucket, inner) in src) {
            copy[bucket] = HashMap(inner)
        }
        return copy
    }

    private fun deepCopy(src: TasteProfile): TasteProfile {
        val songsCopy = HashMap<String, SongSignalRecord>(src.songs.size)
        for ((k, v) in src.songs) {
            songsCopy[k] = v.copy(
                artistKeys = ArrayList(v.artistKeys),
                moodTags = ArrayList(v.moodTags),
                timeBucketPlays = HashMap(v.timeBucketPlays)
            )
        }
        return TasteProfile(
            version = src.version,
            bootstrapped = src.bootstrapped,
            artists = deepCopyAffinityMap(src.artists),
            artistIds = HashMap(src.artistIds),
            languages = deepCopyAffinityMap(src.languages),
            eras = deepCopyAffinityMap(src.eras),
            albums = deepCopyAffinityMap(src.albums),
            labels = deepCopyAffinityMap(src.labels),
            moods = deepCopyAffinityMap(src.moods),
            songs = songsCopy,
            timeBucketLanguages = deepCopyBucketMap(src.timeBucketLanguages),
            timeBucketArtists = deepCopyBucketMap(src.timeBucketArtists),
            timeBucketMoods = deepCopyBucketMap(src.timeBucketMoods),
            recentlyRecommendedAt = HashMap(src.recentlyRecommendedAt),
            totalInteractions = src.totalInteractions,
            lastUpdatedMs = src.lastUpdatedMs
        )
    }

    /**
     * Defensive initialization in case older/partial JSON lacked a newly added field.
     */
    @Suppress("SENSELESS_COMPARISON")
    private fun ensureMapsInitialized(profile: TasteProfile) {
        if (profile.artists == null) profile.artists = HashMap()
        if (profile.artistIds == null) profile.artistIds = HashMap()
        if (profile.languages == null) profile.languages = HashMap()
        if (profile.eras == null) profile.eras = HashMap()
        if (profile.albums == null) profile.albums = HashMap()
        if (profile.labels == null) profile.labels = HashMap()
        if (profile.moods == null) profile.moods = HashMap()
        if (profile.songs == null) profile.songs = HashMap()
        if (profile.timeBucketLanguages == null) profile.timeBucketLanguages = HashMap()
        if (profile.timeBucketArtists == null) profile.timeBucketArtists = HashMap()
        if (profile.timeBucketMoods == null) profile.timeBucketMoods = HashMap()
        if (profile.recentlyRecommendedAt == null) profile.recentlyRecommendedAt = HashMap()
    }
}
