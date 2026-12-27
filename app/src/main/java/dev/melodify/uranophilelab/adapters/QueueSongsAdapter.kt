package dev.melodify.uranophilelab.adapters

import android.graphics.Typeface
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import dev.melodify.uranophilelab.R
import dev.melodify.uranophilelab.records.SongResponse.Song
import dev.melodify.uranophilelab.utils.HapticUtil
import dev.melodify.uranophilelab.utils.MusicPlayerManager
import com.bumptech.glide.Glide

class QueueSongsAdapter(
    val data: MutableList<Song>,
    private val onSongClick: (Int) -> Unit,
    private val onRemoveClick: (Int) -> Unit,
    /** Called whenever a drag-reorder completes so the caller can sync MusicPlayerManager.trackQueue */
    private val onOrderChanged: (() -> Unit)? = null
) : RecyclerView.Adapter<QueueSongsAdapter.ViewHolder>() {

    // ── Drag-to-reorder support ───────────────────────────────────────────────

    /** Attach an ItemTouchHelper that allows vertical drag-reordering */
    fun attachDragHelper(recyclerView: RecyclerView) {
        val callback = object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN,  // drag directions
            0                                             // no swipe
        ) {
            private var dragFrom = -1
            private var dragTo   = -1

            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean {
                val from = viewHolder.bindingAdapterPosition
                val to = target.bindingAdapterPosition
                if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION) return false
                if (dragFrom == -1) dragFrom = from
                dragTo = to
                HapticUtil.tick(recyclerView)
                // Immediately animate the swap in the adapter
                val item = data.removeAt(from)
                data.add(to, item)
                notifyItemMoved(from, to)
                return true
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                // No swipe configured, nothing to do
            }

            override fun clearView(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder
            ) {
                super.clearView(recyclerView, viewHolder)
                // Notify caller only once the drag is fully released
                if (dragFrom != -1 && dragTo != -1 && dragFrom != dragTo) {
                    HapticUtil.confirm(recyclerView)
                    onOrderChanged?.invoke()
                }
                dragFrom = -1
                dragTo   = -1
                viewHolder.itemView.alpha = 1f
            }

            override fun onSelectedChanged(
                viewHolder: RecyclerView.ViewHolder?,
                actionState: Int
            ) {
                super.onSelectedChanged(viewHolder, actionState)
                if (actionState == ItemTouchHelper.ACTION_STATE_DRAG) {
                    // Slightly dim the dragged item so it feels "lifted"
                    viewHolder?.itemView?.alpha = 0.7f
                }
            }
        }
        ItemTouchHelper(callback).attachToRecyclerView(recyclerView)
    }

    // ─────────────────────────────────────────────────────────────────────────

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = android.view.LayoutInflater.from(parent.context)
            .inflate(R.layout.activity_list_song_item, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val song = data[position]
        
        val titleText  = holder.itemView.findViewById<TextView>(R.id.title)
        val artistText = holder.itemView.findViewById<TextView>(R.id.artist)
        val coverImage = holder.itemView.findViewById<ImageView>(R.id.coverImage)
        val moreIcon   = holder.itemView.findViewById<ImageView>(R.id.more)

        titleText.isSelected  = true
        artistText.isSelected = true

        val isCurrentPlaying = !song.id.isNullOrEmpty() && (song.id == MusicPlayerManager.MUSIC_ID)
        titleText.text = song.name()
        if (isCurrentPlaying) {
            titleText.setTextColor(ContextCompat.getColor(holder.itemView.context, R.color.spotify_green))
            titleText.setTypeface(null, Typeface.BOLD)
        } else {
            titleText.setTextColor(ContextCompat.getColor(holder.itemView.context, R.color.text_light))
            titleText.setTypeface(null, Typeface.NORMAL)
        }
        
        val artistsNames = StringBuilder()
        val artistsList  = song.artists?.all ?: emptyList()
        for (i in artistsList.indices) {
            val artistName = artistsList[i]?.name() ?: continue
            if (artistsNames.toString().contains(artistName)) continue
            artistsNames.append(artistName)
            artistsNames.append(", ")
        }
        val artistTextStr = artistsNames.toString().removeSuffix(", ")
        artistText.text = if (artistTextStr.isNotEmpty()) "• $artistTextStr" else ""
        
        val images = song.image
        val imgUrl = if (images.isNullOrEmpty()) "" else images[images.size - 1]?.url ?: ""
        if (imgUrl.isNotEmpty() && imgUrl != "<shimmer>") {
            Glide.with(coverImage.context)
                .load(imgUrl.toUri())
                .placeholder(R.drawable.headphone)
                .error(R.drawable.headphone)
                .into(coverImage)
        } else {
            Glide.with(coverImage.context).clear(coverImage)
            coverImage.setImageResource(R.drawable.headphone)
        }
        
        // Use the "more" icon as the remove button
        moreIcon.visibility = View.VISIBLE
        moreIcon.setImageResource(R.drawable.baseline_clear_24)
        moreIcon.setOnClickListener {
            HapticUtil.tap(it)
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) onRemoveClick(pos)
        }

        holder.itemView.setOnClickListener {
            HapticUtil.tap(it)
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) onSongClick(pos)
        }
    }

    override fun getItemCount(): Int = data.size

    class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView)
}
