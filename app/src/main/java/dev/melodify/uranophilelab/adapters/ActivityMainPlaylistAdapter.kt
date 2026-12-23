package dev.melodify.uranophilelab.adapters

import android.content.Intent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.net.toUri
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.facebook.shimmer.ShimmerFrameLayout
import com.google.gson.Gson
import dev.melodify.uranophilelab.R
import dev.melodify.uranophilelab.activities.ListActivity
import dev.melodify.uranophilelab.adapters.ActivityMainPlaylistAdapter.PlaylistAdapterViewHolder
import dev.melodify.uranophilelab.model.AlbumItem
import dev.melodify.uranophilelab.utils.AnimatedMenuHelper

class ActivityMainPlaylistAdapter(private val data: MutableList<AlbumItem?>) :
    RecyclerView.Adapter<PlaylistAdapterViewHolder?>() {
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PlaylistAdapterViewHolder {
        val layoutRes = if (viewType == 0) R.layout.activity_main_playlist_item else R.layout.main_playlist_item_shimmer
        val v = LayoutInflater.from(parent.context).inflate(layoutRes, parent, false)
        return PlaylistAdapterViewHolder(v)
    }

    override fun getItemCount(): Int {
        return data.size
    }

    override fun onBindViewHolder(holder: PlaylistAdapterViewHolder, position: Int) {
        if (getItemViewType(position) == 1) {
            (holder.itemView.findViewById<View?>(R.id.shimmer) as? ShimmerFrameLayout)?.startShimmer()
            return
        }

        val item = data.getOrNull(position) ?: return

        holder.itemView.findViewById<TextView?>(R.id.title)?.text = item.albumTitle()
        val imageView = holder.itemView.findViewById<ImageView?>(R.id.imageView)
        val coverUrl: String? = item.albumCover
        if (imageView != null) {
            if (!coverUrl.isNullOrEmpty() && coverUrl != "<shimmer>") {
                Glide.with(imageView.context)
                    .load(coverUrl.toUri())
                    .placeholder(R.color.home_shimmer_surface)
                    .error(R.drawable.baseline_album_24)
                    .centerCrop()
                    .into(imageView)
            } else {
                Glide.with(imageView.context).clear(imageView)
                imageView.setImageResource(R.drawable.baseline_album_24)
            }
        }

        holder.itemView.findViewById<View?>(R.id.more)?.setOnClickListener { v ->
            val currentPos = holder.bindingAdapterPosition
            val playlistItem = data.getOrNull(currentPos) ?: return@setOnClickListener
            AnimatedMenuHelper.showAnimatedAlbumMenu(
                context = v.context,
                albumItem = playlistItem
            )
        }

        holder.itemView.setOnClickListener { v: View? ->
            val currentPos = holder.bindingAdapterPosition
            val playlistItem = data.getOrNull(currentPos) ?: return@setOnClickListener
            v?.context?.startActivity(
                Intent(v.context, ListActivity::class.java)
                    .putExtra("data", Gson().toJson(playlistItem))
                    .putExtra("type", "playlist")
                    .putExtra("id", playlistItem.id)
            )
        }
    }

    override fun getItemViewType(position: Int): Int {
        val item = data.getOrNull(position) ?: return 0
        return if (item.id == "<shimmer>") 1 else 0
    }

    class PlaylistAdapterViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView)
}
