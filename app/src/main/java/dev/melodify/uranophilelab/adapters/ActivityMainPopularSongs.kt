package dev.melodify.uranophilelab.adapters

import android.content.Intent
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.net.toUri
import androidx.recyclerview.widget.RecyclerView
import com.facebook.shimmer.ShimmerFrameLayout
import com.bumptech.glide.Glide
import dev.melodify.uranophilelab.R
import dev.melodify.uranophilelab.activities.MusicOverviewActivity
import dev.melodify.uranophilelab.model.AlbumItem
import dev.melodify.uranophilelab.utils.AnimatedMenuHelper
import dev.melodify.uranophilelab.utils.HapticUtil
import dev.melodify.uranophilelab.utils.MusicPlayerManager

class ActivityMainPopularSongs(private val data: MutableList<AlbumItem?>) :
    RecyclerView.Adapter<ActivityMainPopularSongs.ViewHolder?>() {
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val layoutRes = if (viewType == 0) R.layout.activity_main_songs_item else R.layout.songs_item_shimmer
        val v = LayoutInflater.from(parent.context).inflate(layoutRes, parent, false)
        return ViewHolder(v)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        if (getItemViewType(position) == 1) {
            (holder.itemView.findViewById<View?>(R.id.shimmer) as? ShimmerFrameLayout)?.startShimmer()
            return
        }

        val item = if (position in 0 until data.size) data[position] else return
        if (item == null) return

        holder.itemView.findViewById<TextView?>(R.id.albumTitle)?.text = item.albumTitle()
        holder.itemView.findViewById<TextView?>(R.id.albumSubTitle)?.text = item.albumSubTitle()

        holder.itemView.findViewById<View?>(R.id.albumTitle)?.isSelected = true
        holder.itemView.findViewById<View?>(R.id.albumSubTitle)?.isSelected = true

        val coverImage = holder.itemView.findViewById<ImageView?>(R.id.coverImage)
        val coverUrl = item.albumCover
        if (!coverUrl.isNullOrEmpty() && coverUrl != "<shimmer>" && coverImage != null) {
            Glide.with(coverImage.context)
                .load(coverUrl.toUri())
                .placeholder(R.drawable.baseline_album_24)
                .error(R.drawable.baseline_album_24)
                .into(coverImage)
        } else {
            coverImage?.setImageResource(R.drawable.baseline_album_24)
        }

        holder.itemView.findViewById<View?>(R.id.more)?.setOnClickListener { v ->
            HapticUtil.tap(v)
            val currentPos = holder.bindingAdapterPosition
            val currentItem = data.getOrNull(currentPos) ?: return@setOnClickListener
            val songId = currentItem.id ?: return@setOnClickListener
            val cleanArtist = currentItem.albumSubTitle().substringBefore(" · ").trim()
            AnimatedMenuHelper.showAnimatedSongMenu(
                context = v.context,
                songId = songId,
                title = currentItem.albumTitle(),
                artist = cleanArtist,
                coverUrl = currentItem.albumCover ?: ""
            )
        }

        holder.itemView.setOnClickListener { v: View? ->
            HapticUtil.tap(v)
            val currentPos = holder.bindingAdapterPosition
            val currentItem = data.getOrNull(currentPos) ?: return@setOnClickListener
            MusicPlayerManager.trackQueue?.clear()
            Log.d(
                "AdapterDebug",
                "Click at pos: $currentPos. Populating queue with ${data.size} items."
            )
            var clickIndex = 0
            var validIndex = 0
            for (i in data.indices) {
                val songItem = data[i] ?: continue
                val id = songItem.id
                if (!id.isNullOrBlank() && id != "<shimmer>") {
                    MusicPlayerManager.trackQueue?.add(id)
                    if (i == currentPos) clickIndex = validIndex
                    validIndex++
                }
            }
            MusicPlayerManager.track_position = clickIndex
            v?.context?.startActivity(
                Intent(v.context, MusicOverviewActivity::class.java).putExtra(
                    "id",
                    currentItem.id
                )
            )
        }
    }

    override fun getItemCount(): Int {
        return data.size
    }

    override fun getItemViewType(position: Int): Int {
        val item = if (position in 0 until data.size) data[position] else return 0
        return if (item?.albumTitle() == "<shimmer>") 1 else 0
    }

    class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView)
}
