package dev.melodify.uranophilelab.adapters

import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.google.gson.Gson
import dev.melodify.uranophilelab.R
import dev.melodify.uranophilelab.activities.ListActivity
import dev.melodify.uranophilelab.model.AlbumItem
import dev.melodify.uranophilelab.records.sharedpref.SavedLibraries.Library
import com.bumptech.glide.Glide
import androidx.core.net.toUri
import dev.melodify.uranophilelab.utils.MusicPlayerManager
import android.widget.Toast

class SavedLibrariesAdapter(
    private val data: MutableList<Library?>,
    private val isHorizontalCard: Boolean = false
) : RecyclerView.Adapter<SavedLibrariesAdapter.ViewHolder>() {
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val layoutRes = if (isHorizontalCard) R.layout.activity_main_saved_item else R.layout.activity_list_song_item
        val v = android.view.LayoutInflater.from(parent.context)
            .inflate(layoutRes, parent, false)
        return ViewHolder(v)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val library = data.getOrNull(position) ?: return
        holder.title.text = library.name
        holder.artist.text = library.description

        // Prefer the actual song cover from playlist songs if available, else library.image
        val coverUrl = library.songs?.firstOrNull { !it?.image.isNullOrBlank() && it?.image != "<shimmer>" }?.image
            ?: library.image?.takeIf { it.isNotBlank() && it != "<shimmer>" }
        if (!coverUrl.isNullOrBlank() && coverUrl != "<shimmer>") {
            holder.coverImage?.let { 
                it.clearColorFilter()
                Glide.with(it.context).load(coverUrl.toUri())
                    .placeholder(if (library.id == "liked_songs") R.drawable.favorite_24px else R.drawable.baseline_album_24)
                    .error(if (library.id == "liked_songs") R.drawable.favorite_24px else R.drawable.baseline_album_24)
                    .into(it) 
            }
        } else {
            holder.coverImage?.let { Glide.with(it.context).clear(it) }
            if (library.id == "liked_songs") {
                holder.coverImage?.setImageResource(R.drawable.favorite_24px)
                holder.coverImage?.setColorFilter(holder.itemView.context.resources.getColor(R.color.spotify_green, null))
            } else {
                holder.coverImage?.setImageResource(R.drawable.baseline_album_24)
                holder.coverImage?.clearColorFilter()
            }
        }

        // 3-dots more menu
        val moreIcon = holder.itemView.findViewById<ImageView>(R.id.more)
        moreIcon?.setOnClickListener { v ->
            val currentPos = holder.bindingAdapterPosition
            val currentLib = data.getOrNull(currentPos) ?: return@setOnClickListener
            val popup = androidx.appcompat.widget.PopupMenu(v.context, v)
            popup.menu.add("Play All")
            if (currentLib.isCreatedByUser && currentLib.id != "liked_songs") {
                popup.menu.add("Delete Playlist")
            }
            popup.setOnMenuItemClickListener { menuItem ->
                when (menuItem.title) {
                    "Play All" -> {
                        val songIds = currentLib.songs?.mapNotNull { it?.id } ?: emptyList()
                        if (songIds.isNotEmpty()) {
                            MusicPlayerManager.trackQueue = ArrayList(songIds)
                            MusicPlayerManager.track_position = 0
                            val intent = Intent(v.context, dev.melodify.uranophilelab.activities.MusicOverviewActivity::class.java)
                                .putExtra("id", songIds[0])
                            v.context.startActivity(intent)
                        } else {
                            Toast.makeText(v.context, "No songs in this library", Toast.LENGTH_SHORT).show()
                        }
                        true
                    }
                    "Delete Playlist" -> {
                        val posNow = holder.bindingAdapterPosition
                        if (posNow >= 0 && posNow < data.size) {
                            val prefs = dev.melodify.uranophilelab.utils.SharedPreferenceManager.getInstance(v.context)
                            val saved = prefs.savedLibrariesData
                            val lists = saved?.lists ?: mutableListOf()
                            val idx = lists.indexOfFirst { it?.id == currentLib.id }
                            if (idx >= 0) {
                                prefs.removeLibraryFromSavedLibraries(idx)
                            }
                            data.removeAt(posNow)
                            notifyItemRemoved(posNow)
                            notifyItemRangeChanged(posNow, data.size - posNow)
                            Toast.makeText(v.context, "Playlist deleted", Toast.LENGTH_SHORT).show()
                        }
                        true
                    }
                    else -> false
                }
            }
            popup.show()
        }

        holder.itemView.setOnClickListener(View.OnClickListener { v: View? ->
            val currentPos = holder.bindingAdapterPosition
            val currentLib = data.getOrNull(currentPos) ?: return@OnClickListener
            val currentCoverUrl = currentLib.songs?.firstOrNull { !it?.image.isNullOrBlank() && it?.image != "<shimmer>" }?.image
                ?: currentLib.image?.takeIf { it.isNotBlank() && it != "<shimmer>" }
            val context = v?.context ?: return@OnClickListener
            val albumItem = AlbumItem(
                currentLib.name,
                currentLib.description,
                currentCoverUrl,
                currentLib.id
            )
            if (currentLib.isCreatedByUser) {
                context.startActivity(
                    Intent(context, ListActivity::class.java)
                        .putExtra("id", currentLib.id)
                        .putExtra("data", Gson().toJson(albumItem))
                        .putExtra("type", "playlist")
                        .putExtra("createdByUser", true)
                )
                return@OnClickListener
            }
            context.startActivity(
                Intent(context, ListActivity::class.java)
                    .putExtra("data", Gson().toJson(albumItem))
                    .putExtra("type", if (currentLib.isAlbum) "album" else "playlist")
                    .putExtra("id", currentLib.id)
            )
        })
    }

    override fun getItemCount(): Int {
        return data.size
    }

    class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val coverImage: ImageView? = itemView.findViewById(R.id.coverImage)
        val title: TextView = itemView.findViewById(R.id.title)
        val artist: TextView = itemView.findViewById(R.id.artist)
    }
}
