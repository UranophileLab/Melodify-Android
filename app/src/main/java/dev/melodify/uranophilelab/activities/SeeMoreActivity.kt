package dev.melodify.uranophilelab.activities

import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.gson.Gson
import dev.melodify.uranophilelab.adapters.ActivitySeeMoreAlbumListAdapter
import dev.melodify.uranophilelab.adapters.ActivitySeeMoreListAdapter
import dev.melodify.uranophilelab.databinding.ActivitySeeMoreBinding
import dev.melodify.uranophilelab.network.ApiManager
import dev.melodify.uranophilelab.network.utility.RequestNetwork
import dev.melodify.uranophilelab.records.ArtistAllAlbum
import dev.melodify.uranophilelab.records.ArtistAllSongs
import dev.melodify.uranophilelab.utils.MiniPlayerHelper
import com.paginate.Paginate

class SeeMoreActivity : AppCompatActivity() {
    private var binding: ActivitySeeMoreBinding? = null
    private var totalItems = 0
    private var loadedCount = 0
    private var currentPage = 0
    private var isLoading = false
    private var hasMoreItems = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySeeMoreBinding.inflate(layoutInflater)
        setContentView(binding!!.root)
        MiniPlayerHelper.initMiniPlayer(this)

        binding!!.recyclerView.layoutManager = LinearLayoutManager(this)

        // Set adapter before Paginate initialization to avoid "Adapter needs to be set!" exception
        showData()

        val callbacks: Paginate.Callbacks = object : Paginate.Callbacks {
            override fun onLoadMore() {
                requestDataNext()
            }

            override fun isLoading(): Boolean {
                // Qualify with this@SeeMoreActivity to avoid infinite recursion
                return this@SeeMoreActivity.isLoading
            }

            override fun hasLoadedAllItems(): Boolean {
                return !hasMoreItems
            }
        }

        Paginate.with(binding!!.recyclerView, callbacks)
            .setLoadingTriggerThreshold(2)
            .addLoadingListItem(true)
            .build()
    }

    private fun showData() {
        val extras = intent.extras ?: run {
            finish()
            return
        }

        binding!!.toolbarText.text = extras.getString("artist_name")
        artistId = extras.getString("id")
        val type = extras.getString("type", ActivitySeeMoreListAdapter.Mode.TOP_SONGS.name)
        mode = ActivitySeeMoreListAdapter.Mode.valueOf(type!!)

        binding!!.recyclerView.adapter = if (mode == ActivitySeeMoreListAdapter.Mode.TOP_SONGS) {
            activitySeeMoreListAdapter
        } else {
            activitySeeMoreAlbumListAdapter
        }

        requestDataFirst()
    }

    private var artistId: String? = ""
    private var mode = ActivitySeeMoreListAdapter.Mode.TOP_SONGS
    private val activitySeeMoreListAdapter = ActivitySeeMoreListAdapter()
    private val activitySeeMoreAlbumListAdapter = ActivitySeeMoreAlbumListAdapter()

    private fun requestDataFirst() {
        if (isLoading) return
        isLoading = true

        val apiManager = ApiManager(this)
        if (mode == ActivitySeeMoreListAdapter.Mode.TOP_SONGS) {
            apiManager.retrieveArtistSongs(
                artistId ?: "",
                0,
                null,
                null,
                object : RequestNetwork.RequestListener {
                    override fun onResponse(
                        tag: String?,
                        response: String?,
                        responseHeaders: HashMap<String?, Any?>?
                    ) {
                        isLoading = false
                        if (isFinishing || isDestroyed || binding == null) return
                        try {
                            val artistAllSongs = Gson().fromJson(response, ArtistAllSongs::class.java)
                            if (artistAllSongs?.success != true) {
                                hasMoreItems = false
                                finish()
                                return
                            }
                            val data = artistAllSongs.data ?: run {
                                hasMoreItems = false
                                return
                            }
                            val items = data.songs ?: mutableListOf()
                            currentPage = 0
                            totalItems = data.total
                            loadedCount = items.size
                            hasMoreItems = items.isNotEmpty() && (totalItems == 0 || loadedCount < totalItems)
                            activitySeeMoreListAdapter.addAll(items)
                        } catch (e: Exception) {
                            hasMoreItems = false
                            Toast.makeText(this@SeeMoreActivity, "Failed to parse songs", Toast.LENGTH_SHORT).show()
                        }
                    }

                    override fun onErrorResponse(tag: String?, message: String?) {
                        isLoading = false
                        hasMoreItems = false
                        if (isFinishing || isDestroyed) return
                        Toast.makeText(this@SeeMoreActivity, message, Toast.LENGTH_SHORT).show()
                    }
                })
        } else {
            apiManager.retrieveArtistAlbums(artistId ?: "", 0, object : RequestNetwork.RequestListener {
                override fun onResponse(
                    tag: String?,
                    response: String?,
                    responseHeaders: HashMap<String?, Any?>?
                ) {
                    isLoading = false
                    if (isFinishing || isDestroyed || binding == null) return
                    try {
                        val artistAllAlbum = Gson().fromJson(response, ArtistAllAlbum::class.java)
                        if (artistAllAlbum?.success != true) {
                            hasMoreItems = false
                            finish()
                            return
                        }
                        val data = artistAllAlbum.data ?: run {
                            hasMoreItems = false
                            return
                        }
                        val items = data.albums ?: mutableListOf()
                        currentPage = 0
                        totalItems = data.total
                        loadedCount = items.size
                        hasMoreItems = items.isNotEmpty() && (totalItems == 0 || loadedCount < totalItems)
                        activitySeeMoreAlbumListAdapter.addAll(items)
                    } catch (e: Exception) {
                        hasMoreItems = false
                        Toast.makeText(this@SeeMoreActivity, "Failed to parse albums", Toast.LENGTH_SHORT).show()
                    }
                }

                override fun onErrorResponse(tag: String?, message: String?) {
                    isLoading = false
                    hasMoreItems = false
                    if (isFinishing || isDestroyed) return
                    Toast.makeText(this@SeeMoreActivity, message, Toast.LENGTH_SHORT).show()
                }
            })
        }
    }

    private fun requestDataNext() {
        if (isLoading || !hasMoreItems) return
        isLoading = true

        val nextPage = currentPage + 1
        val apiManager = ApiManager(this)
        if (mode == ActivitySeeMoreListAdapter.Mode.TOP_SONGS) {
            apiManager.retrieveArtistSongs(
                artistId ?: "",
                nextPage,
                null,
                null,
                object : RequestNetwork.RequestListener {
                    override fun onResponse(
                        tag: String?,
                        response: String?,
                        responseHeaders: HashMap<String?, Any?>?
                    ) {
                        isLoading = false
                        if (isFinishing || isDestroyed || binding == null) return
                        try {
                            val artistAllSongs = Gson().fromJson(response, ArtistAllSongs::class.java)
                            val data = if (artistAllSongs?.success == true) artistAllSongs.data else null
                            val items = data?.songs ?: mutableListOf()
                            if (items.isEmpty()) {
                                hasMoreItems = false
                                return
                            }
                            currentPage = nextPage
                            loadedCount += items.size
                            hasMoreItems = totalItems == 0 || loadedCount < totalItems
                            activitySeeMoreListAdapter.addAll(items)
                        } catch (e: Exception) {
                            hasMoreItems = false
                        }
                    }

                    override fun onErrorResponse(tag: String?, message: String?) {
                        isLoading = false
                        hasMoreItems = false
                        if (isFinishing || isDestroyed) return
                        Toast.makeText(this@SeeMoreActivity, message, Toast.LENGTH_SHORT).show()
                    }
                })
        } else {
            apiManager.retrieveArtistAlbums(
                artistId ?: "",
                nextPage,
                object : RequestNetwork.RequestListener {
                    override fun onResponse(
                        tag: String?,
                        response: String?,
                        responseHeaders: HashMap<String?, Any?>?
                    ) {
                        isLoading = false
                        if (isFinishing || isDestroyed || binding == null) return
                        try {
                            val artistAllAlbum = Gson().fromJson(response, ArtistAllAlbum::class.java)
                            val data = if (artistAllAlbum?.success == true) artistAllAlbum.data else null
                            val items = data?.albums ?: mutableListOf()
                            if (items.isEmpty()) {
                                hasMoreItems = false
                                return
                            }
                            currentPage = nextPage
                            loadedCount += items.size
                            hasMoreItems = totalItems == 0 || loadedCount < totalItems
                            activitySeeMoreAlbumListAdapter.addAll(items)
                        } catch (e: Exception) {
                            hasMoreItems = false
                        }
                    }

                    override fun onErrorResponse(tag: String?, message: String?) {
                        isLoading = false
                        hasMoreItems = false
                        if (isFinishing || isDestroyed) return
                        Toast.makeText(this@SeeMoreActivity, message, Toast.LENGTH_SHORT).show()
                    }
                })
        }
    }

    override fun onResume() {
        super.onResume()
        MiniPlayerHelper.onActivityResume(this)
    }

    override fun onPause() {
        super.onPause()
        MiniPlayerHelper.onActivityPause(this)
    }

    override fun onDestroy() {
        super.onDestroy()
        binding = null
    }

    fun backPress(view: View?) {
        finish()
    }
}
