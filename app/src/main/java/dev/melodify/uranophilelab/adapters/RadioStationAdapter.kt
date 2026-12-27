package dev.melodify.uranophilelab.adapters

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.graphics.ColorUtils
import androidx.core.net.toUri
import androidx.palette.graphics.Palette
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.transition.Transition
import dev.melodify.uranophilelab.R
import dev.melodify.uranophilelab.activities.MusicOverviewActivity
import dev.melodify.uranophilelab.model.AlbumItem
import dev.melodify.uranophilelab.utils.HapticUtil
import dev.melodify.uranophilelab.utils.MusicPlayerManager

data class RadioStationItem(
    val name: String,
    val tagline: String,
    val schedule: String,
    val tracks: List<AlbumItem>,
    val featuredTrack: AlbumItem = tracks.first()
)

class RadioStationAdapter(
    private val stations: List<RadioStationItem>
) : RecyclerView.Adapter<RadioStationAdapter.ViewHolder>() {

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val stationName: TextView = view.findViewById(R.id.radio_station_name)
        val stationTagline: TextView = view.findViewById(R.id.radio_station_tagline)
        val scheduleBtn: View = view.findViewById(R.id.radio_schedule_btn)
        val card: View = view.findViewById(R.id.radio_card)
        val coverImage: ImageView = view.findViewById(R.id.radio_cover_image)
        val footer: LinearLayout = view.findViewById(R.id.radio_footer)
        val scheduleText: TextView = view.findViewById(R.id.radio_schedule_text)
        val trackTitle: TextView = view.findViewById(R.id.radio_track_title)
        val trackArtist: TextView = view.findViewById(R.id.radio_track_artist)
        val playBtn: View = view.findViewById(R.id.radio_play_btn)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_radio_station, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val station = stations[position]
        val featured = station.featuredTrack

        holder.stationName.text = station.name
        holder.stationTagline.text = station.tagline
        holder.scheduleText.text = station.schedule
        holder.trackTitle.text = featured.albumTitle()
        holder.trackArtist.text = featured.albumSubTitle().substringBefore(" · ").trim()

        val defaultFooterColor = Color.parseColor("#535353")
        holder.footer.setBackgroundColor(defaultFooterColor)

        val coverUrl = featured.albumCover
        if (!coverUrl.isNullOrBlank() && coverUrl != "<shimmer>") {
            holder.coverImage.tag = coverUrl
            Glide.with(holder.coverImage.context)
                .asBitmap()
                .load(coverUrl.toUri())
                .placeholder(R.drawable.baseline_album_24)
                .error(R.drawable.baseline_album_24)
                .into(object : CustomTarget<Bitmap>() {
                    override fun onResourceReady(
                        resource: Bitmap,
                        transition: Transition<in Bitmap>?
                    ) {
                        if (holder.coverImage.tag != coverUrl) return
                        holder.coverImage.setImageBitmap(resource)
                        Palette.from(resource).generate { palette ->
                            if (holder.coverImage.tag != coverUrl || palette == null) return@generate
                            val baseColor = palette.getDarkMutedColor(
                                palette.getMutedColor(
                                    palette.getDominantColor(defaultFooterColor)
                                )
                            )
                            val slateTint = ColorUtils.blendARGB(baseColor, Color.parseColor("#3E3E42"), 0.55f)
                            holder.footer.setBackgroundColor(slateTint)
                        }
                    }

                    override fun onLoadCleared(placeholder: Drawable?) {
                        holder.coverImage.setImageDrawable(placeholder)
                    }
                })
        } else {
            holder.coverImage.setImageResource(R.drawable.baseline_album_24)
        }

        val launchStation = View.OnClickListener { v ->
            HapticUtil.tap(v)
            val validTracks = station.tracks.filter { !it.id.isNullOrBlank() && it.id != "<shimmer>" }
            if (validTracks.isEmpty()) return@OnClickListener
            val queue = ArrayList(validTracks.mapNotNull { it.id })
            val startIdx = queue.indexOf(featured.id).takeIf { it >= 0 } ?: 0
            MusicPlayerManager.trackQueue = queue
            MusicPlayerManager.track_position = startIdx
            v.context.startActivity(
                Intent(v.context, MusicOverviewActivity::class.java)
                    .putExtra("id", queue[startIdx])
            )
        }

        holder.card.setOnClickListener(launchStation)
        holder.playBtn.setOnClickListener(launchStation)
        holder.scheduleBtn.setOnClickListener { v ->
            HapticUtil.tap(v)
            Toast.makeText(
                v.context,
                "${station.name} • ${station.schedule}",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    override fun getItemCount(): Int = stations.size
}
