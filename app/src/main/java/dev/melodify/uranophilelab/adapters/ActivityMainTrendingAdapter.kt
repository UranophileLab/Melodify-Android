package dev.melodify.uranophilelab.adapters

import android.content.Intent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.facebook.shimmer.ShimmerFrameLayout
import com.google.gson.Gson
import dev.melodify.uranophilelab.R
import dev.melodify.uranophilelab.activities.ListActivity
import dev.melodify.uranophilelab.activities.MusicOverviewActivity
import dev.melodify.uranophilelab.model.AlbumItem
import dev.melodify.uranophilelab.utils.AnimatedMenuHelper

import dev.melodify.uranophilelab.utils.MusicPlayerManager

class ActivityMainTrendingAdapter(private val data: List<AlbumItem?>) :
    RecyclerView.Adapter<ActivityMainTrendingAdapter.ViewHolder>() {

    class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val title: TextView? = itemView.findViewById(R.id.trending_title)
        val cover: ImageView? = itemView.findViewById(R.id.trending_cover)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.activity_main_trending_item, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = data[position] ?: return

        holder.title?.text = item.albumTitle() ?: ""

        val imageUrl = item.albumCover
        if (!imageUrl.isNullOrBlank() && imageUrl != "<shimmer>") {
            holder.cover?.let {
                Glide.with(it.context)
                    .load(imageUrl)
                    .placeholder(R.drawable.baseline_album_24)
                    .centerCrop()
                    .into(it)
            }
        } else {
            holder.cover?.setImageResource(R.drawable.baseline_album_24)
        }

        holder.itemView.findViewById<View?>(R.id.more)?.setOnClickListener { v ->
            val currentPos = holder.bindingAdapterPosition
            val currentItem = data.getOrNull(currentPos) ?: return@setOnClickListener
            if (currentItem.type == "song") {
                AnimatedMenuHelper.showAnimatedSongMenu(
                    context = v.context,
                    songId = currentItem.id ?: "",
                    title = currentItem.albumTitle(),
                    artist = currentItem.albumSubTitle(),
                    coverUrl = currentItem.albumCover ?: ""
                )
            } else {
                AnimatedMenuHelper.showAnimatedAlbumMenu(
                    context = v.context,
                    albumItem = currentItem
                )
            }
        }

        holder.itemView.setOnClickListener { view ->
            val currentPos = holder.bindingAdapterPosition
            val currentItem = data.getOrNull(currentPos) ?: return@setOnClickListener
            val context = view.context
            if (!currentItem.id.isNullOrBlank()) {
                if (currentItem.type == "song") {
                    MusicPlayerManager.trackQueue = arrayListOf(currentItem.id)
                    MusicPlayerManager.track_position = 0
                    val intent = Intent(context, MusicOverviewActivity::class.java).apply {
                        putExtra("id", currentItem.id)
                    }
                    context.startActivity(intent)
                } else {
                    val intent = Intent(context, ListActivity::class.java).apply {
                        putExtra("data", Gson().toJson(currentItem))
                        putExtra("id", currentItem.id)
                        putExtra("type", if (currentItem.type == "playlist") "playlist" else "album")
                    }
                    context.startActivity(intent)
                }
            }
        }
    }

    override fun getItemCount(): Int {
        return data.size
    }
}
