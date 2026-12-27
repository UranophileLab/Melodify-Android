package dev.melodify.uranophilelab.activities

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.util.Log
import android.view.MenuItem
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.appbar.AppBarLayout
import com.google.gson.Gson
import dev.melodify.uranophilelab.R
import dev.melodify.uranophilelab.adapters.ActivityArtistProfileTopAlbumsAdapter
import dev.melodify.uranophilelab.adapters.ActivityArtistProfileTopSongsAdapter
import dev.melodify.uranophilelab.adapters.ActivitySeeMoreListAdapter
import dev.melodify.uranophilelab.databinding.ActivityArtistProfileBinding
import dev.melodify.uranophilelab.model.BasicDataRecord
import dev.melodify.uranophilelab.network.ApiManager
import dev.melodify.uranophilelab.network.utility.RequestNetwork
import dev.melodify.uranophilelab.records.AlbumsSearch
import dev.melodify.uranophilelab.records.ArtistSearch
import dev.melodify.uranophilelab.records.SongResponse
import dev.melodify.uranophilelab.records.SongResponse.Album
import dev.melodify.uranophilelab.records.SongResponse.DownloadUrl
import dev.melodify.uranophilelab.records.SongResponse.Lyrics
import dev.melodify.uranophilelab.records.SongResponse.Song
import dev.melodify.uranophilelab.utils.MiniPlayerHelper
import dev.melodify.uranophilelab.utils.SharedPreferenceManager
import dev.melodify.uranophilelab.utils.attachSnapHelper
import com.bumptech.glide.Glide

class ArtistProfileActivity : AppCompatActivity() {
    private val TAG = "ArtistProfileActivity"
    var binding: ActivityArtistProfileBinding? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val b = ActivityArtistProfileBinding.inflate(layoutInflater)
        binding = b
        setContentView(b.getRoot())
        ViewCompat.setOnApplyWindowInsetsListener(b.root) { view, insets ->
            val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(navBars.left, 0, navBars.right, navBars.bottom)
            insets
        }
        MiniPlayerHelper.initMiniPlayer(this)
        val artistScroll = b.nestedScrollView
        val artistContent = b.artistContentContainer
        if (artistScroll != null && artistContent != null) {
            MiniPlayerHelper.attachBackdropView(this, artistScroll, artistContent)
            artistContent.postDelayed({
                if (!isFinishing && !isDestroyed) MiniPlayerHelper.refreshBackdrop(this)
            }, 350L)
        }

        setSupportActionBar(b.collapsingToolbar)
        supportActionBar?.setDisplayShowTitleEnabled(false)
        b.collapsingToolbarLayout.setExpandedTitleColor(getResources().getColor(android.R.color.transparent))

        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
        window.statusBarColor = Color.TRANSPARENT

        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.setDisplayShowHomeEnabled(true)

        //        binding.collapsingToolbarLayout.setTitle("Artist Name");
        b.collapsingToolbarAppbarlayout.addOnOffsetChangedListener { _: AppBarLayout?, verticalOffset: Int ->
//            if (verticalOffset == 0) {} else {}
        }

        b.topSongsRecyclerview.setLayoutManager(LinearLayoutManager(this))
        b.topAlbumsRecyclerview.setLayoutManager(LinearLayoutManager(this))
        b.topSinglesRecyclerview.setLayoutManager(LinearLayoutManager(this))
        b.topSongsRecyclerview.attachSnapHelper()
        b.topAlbumsRecyclerview.attachSnapHelper()
        b.topSinglesRecyclerview.attachSnapHelper()

        b.topSongsSeeMore.setOnClickListener { _: View? ->
            startActivity(
                Intent(this@ArtistProfileActivity, SeeMoreActivity::class.java).putExtra(
                        "id",
                        artistId
                    ).putExtra("type", ActivitySeeMoreListAdapter.Mode.TOP_SONGS.name)
                    .putExtra("artist_name", binding?.artistName?.text?.toString().orEmpty())
            )
        }
        b.topAlbumsSeeMore.setOnClickListener {
            startActivity(
                Intent(this@ArtistProfileActivity, SeeMoreActivity::class.java).putExtra(
                        "id",
                        artistId
                    ).putExtra("type", ActivitySeeMoreListAdapter.Mode.TOP_ALBUMS.name)
                    .putExtra("artist_name", binding?.artistName?.text?.toString().orEmpty())
            )
        }
        b.topSinglesSeeMore.visibility = View.GONE

        //binding.topSinglesSeeMore.setOnClickListener(v -> startActivity(seeMoreIntent.putExtra("type", ActivitySeeMoreListAdapter.Mode.TOP_SINGLES.name())));
        showShimmerData()
        showData()
    }

    override fun onResume() {
        super.onResume()
        MiniPlayerHelper.onActivityResume(this)
        MiniPlayerHelper.refreshBackdrop(this)
    }

    override fun onPause() {
        super.onPause()
        MiniPlayerHelper.onActivityPause(this)
    }

    override fun onDestroy() {
        super.onDestroy()
        binding = null
    }

    private var artistId = "9999"
    private var artistSearch: ArtistSearch? = null

    fun showData() {
        val extras = intent.extras ?: return
        Log.i(TAG, "showData: $extras")
        val artist = extras.getString("data", "null") ?: return
        val apiManager = ApiManager(this)
        val responseListener: RequestNetwork.RequestListener =
            object : RequestNetwork.RequestListener {
                val sharedPreferenceManager: SharedPreferenceManager =
                    SharedPreferenceManager.getInstance(this@ArtistProfileActivity)

                override fun onResponse(
                    tag: String?, response: String?, responseHeaders: HashMap<String?, Any?>?
                ) {
                    if (isFinishing || isDestroyed || binding == null) return
                    try {
                        artistSearch = Gson().fromJson(response, ArtistSearch::class.java)
                        Log.i(TAG, "onResponse: $response")
                        val id = artistSearch?.data?.id
                        if (id != null) {
                            artistId = id
                            sharedPreferenceManager.setArtistData(id, artistSearch)
                            Log.i(TAG, "onResponse: " + sharedPreferenceManager.getArtistData(id))
                        }
                        display()
                    } catch (e: Exception) {
                        Log.e(TAG, "onResponse: ", e)
                        finish()
                    }
                }

                override fun onErrorResponse(tag: String?, message: String?) {
                    if (isFinishing || isDestroyed || binding == null) return
                    Log.i(TAG, "onErrorResponse: $message")
                    if (artistId.isNotBlank() && artistId != "9999") {
                        val offlineData = sharedPreferenceManager.getArtistData(artistId)
                        if (offlineData != null) {
                            artistSearch = offlineData
                            display()
                        }
                    }
                }
            }

        if ((artist.startsWith("http") || artist.startsWith("www")) && artist.contains("jiosaavn.com")) {
            apiManager.retrieveArtistsByLink(artist, null, null, null, null, null, responseListener)
            return
        }

        val artistItem = try {
            Gson().fromJson(artist, BasicDataRecord::class.java)
        } catch (e: Exception) {
            Log.e(TAG, "showData: failed to parse artist data", e)
            null
        } ?: return
        artistId = artistItem.id ?: ""

        if (artistId.isNotBlank()) {
            val offlineData = SharedPreferenceManager.getInstance(this).getArtistData(artistId)
            if (offlineData != null) {
                artistSearch = offlineData
                display()
            }
        }

        val b = binding ?: return
        val rawInitialImg = artistItem.image ?: ""
        val initialImgUrl = if (rawInitialImg.contains("50x50")) rawInitialImg.replace("50x50", "500x500") else rawInitialImg
        val isInitialInvalid = initialImgUrl.isBlank() || initialImgUrl == "<shimmer>" || initialImgUrl.contains("default") || initialImgUrl.contains("artist-default")
        if (!isInitialInvalid) {
            Glide.with(b.artistImg.context).load(initialImgUrl.toUri())
                .placeholder(R.drawable.headphone)
                .error(R.drawable.headphone).into(b.artistImg)
        } else {
            b.artistImg.setImageResource(R.drawable.headphone)
        }
        b.artistName.text = artistItem.title()
        b.collapsingToolbarLayout.title = artistItem.title()

        if (artistId.isBlank()) return
        apiManager.retrieveArtistById(artistId, responseListener)
    }

    private fun display() {
        val b = binding
        if (isFinishing || isDestroyed || b == null) return
        Log.i(TAG, "display: $artistSearch")
        val search = artistSearch
        val data = search?.data
        if (search?.success == true && data != null) {
            val rawImg = if (!data.image.isNullOrEmpty()) data.image[data.image.size - 1]?.url ?: "" else ""
            val imgUrl = if (rawImg.contains("50x50")) rawImg.replace("50x50", "500x500") else rawImg
            val isInvalid = imgUrl.isBlank() || imgUrl == "<shimmer>" || imgUrl.contains("default") || imgUrl.contains("artist-default")
            if (!isInvalid) {
                Glide.with(b.artistImg.context).load(imgUrl.toUri())
                    .placeholder(R.drawable.headphone)
                    .error(R.drawable.headphone).into(b.artistImg)
            } else {
                b.artistImg.setImageResource(R.drawable.headphone)
            }
            b.artistName.text = data.name()
            b.collapsingToolbarLayout.title = data.name()
            b.topSongsRecyclerview.setAdapter(
                ActivityArtistProfileTopSongsAdapter(
                    data.topSongs ?: mutableListOf()
                )
            )
            b.topAlbumsRecyclerview.setAdapter(
                ActivityArtistProfileTopAlbumsAdapter(
                    data.topAlbums ?: mutableListOf()
                )
            )
            b.topSinglesRecyclerview.setAdapter(
                ActivityArtistProfileTopAlbumsAdapter(
                    data.singles ?: mutableListOf()
                )
            )
        }
    }

    fun showShimmerData() {
        val b = binding ?: return
        val shimmerData: MutableList<Song?> = shimmerData
        val shimmerDataAlbum: MutableList<AlbumsSearch.Data.Results?> = ArrayList()
        for (i in 0..10) {
            shimmerDataAlbum.add(
                AlbumsSearch.Data.Results(
                    "<shimmer>", null, null, null, 0, null, 0, null, false, null, null
                )
            )
        }

        b.topSongsRecyclerview.setAdapter(ActivityArtistProfileTopSongsAdapter(shimmerData))
        b.topAlbumsRecyclerview.setAdapter(
            ActivityArtistProfileTopAlbumsAdapter(
                shimmerDataAlbum
            )
        )
        b.topSinglesRecyclerview.setAdapter(
            ActivityArtistProfileTopAlbumsAdapter(
                shimmerDataAlbum
            )
        )

        if (artistId.isNotBlank() && artistId != "9999") {
            val offlineData: ArtistSearch? =
                SharedPreferenceManager.getInstance(this).getArtistData(artistId)
            if (offlineData != null) {
                artistSearch = offlineData
                display()
            }
        }
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            finish()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    fun backPress(v: View?) {
        finish()
    }

    companion object {
        private val shimmerData: MutableList<Song?>
            get() {
                val shimmerData: MutableList<Song?> = ArrayList()
                for (i in 0..10) {
                    shimmerData.add(
                        Song(
                            "<shimmer>",
                            "",
                            "",
                            "",
                            "",
                            0.0,
                            "",
                            false,
                            0,
                            "",
                            false,
                            "",
                            Lyrics("", "", ""),
                            "",
                            "",
                            Album("", "", ""),
                            SongResponse.Artists(
                                ArrayList(),
                                ArrayList(),
                                ArrayList()
                            ),
                            ArrayList(),
                            ArrayList()
                        )
                    )
                }
                return shimmerData
            }
    }
}
