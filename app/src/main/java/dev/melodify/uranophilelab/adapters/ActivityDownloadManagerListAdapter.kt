package dev.melodify.uranophilelab.adapters

import android.content.Intent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.RecyclerView
import com.facebook.shimmer.ShimmerFrameLayout
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.melodify.uranophilelab.R
import dev.melodify.uranophilelab.activities.MusicOverviewActivity
import dev.melodify.uranophilelab.databinding.DownloadManagerMoreViewBinding
import dev.melodify.uranophilelab.utils.TrackDownloader
import dev.melodify.uranophilelab.utils.TrackDownloader.DownloadedTrack

class ActivityDownloadManagerListAdapter(private val data: MutableList<DownloadedTrack>) :
    RecyclerView.Adapter<ActivityDownloadManagerListAdapter.ViewHolder?>() {
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val layoutRes = if (viewType == 0) R.layout.download_manager_list_item else R.layout.activity_list_shimmer
        val v = LayoutInflater.from(parent.context).inflate(layoutRes, parent, false)
        return ViewHolder(v)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        if (getItemViewType(position) == 1) {
            (holder.itemView.findViewById<View?>(R.id.shimmer) as? ShimmerFrameLayout)?.startShimmer()
            return
        }

        holder.itemView.findViewById<View>(R.id.title).isSelected = true
        holder.itemView.findViewById<View>(R.id.artist).isSelected = true

        val item = data[position]

        (holder.itemView.findViewById<View?>(R.id.title) as TextView).text = item.title
        (holder.itemView.findViewById<View?>(R.id.artist) as TextView).text = item.artist

        if (item.coverImage != null) {
            (holder.itemView.findViewById<View?>(R.id.coverImage) as ImageView).setImageBitmap(item.coverImage)
        } else {
            (holder.itemView.findViewById<View?>(R.id.coverImage) as ImageView).setImageResource(R.drawable.headphone)
        }

        holder.itemView.setOnClickListener { view: View? ->
            val pos = holder.bindingAdapterPosition
            if (pos == RecyclerView.NO_POSITION || pos >= data.size || view == null) return@setOnClickListener
            showDialog(data[pos], pos, view)
        }
    }

    private fun showDialog(track: DownloadedTrack, adapterPos: Int, view: View) {
        val bottomSheetDialog =
            BottomSheetDialog(view.context, R.style.MyBottomSheetDialogTheme)
        val _binding =
            DownloadManagerMoreViewBinding.inflate(LayoutInflater.from(view.context))
        _binding.songTitle.text = track.title
        _binding.songSubTitle.text = track.artist
        if (track.coverImage != null) {
            _binding.coverImage.setImageBitmap(track.coverImage)
        } else {
            _binding.coverImage.setImageResource(R.drawable.headphone)
        }
        _binding.albumTitle.text = track.album
        _binding.songYear.text = track.year
        _binding.bitrate.text = "${track.bitrate ?: "320"} kbps"
        _binding.duration.text = "${track.trackLength ?: "0"} Seconds"
        _binding.button.setOnClickListener { v: View? ->
            val ctx = v?.context ?: view.context
            val file = track.file
            if (!track.trackUID.isNullOrEmpty()) {
                ctx.startActivity(
                    Intent(ctx, MusicOverviewActivity::class.java).putExtra(
                        "type",
                        "clear"
                    ).putExtra("id", track.trackUID)
                )
            } else if (file != null && file.exists()) {
                dev.melodify.uranophilelab.utils.MusicPlayerManager.playLocalTrack(
                    file,
                    track.title,
                    track.artist,
                    track.coverImage
                )
            }
            bottomSheetDialog.dismiss()
        }
        _binding.deleteButton.setOnClickListener { v: View ->
            val ctx = v.context
            MaterialAlertDialogBuilder(ctx)
                .setTitle("Delete download?")
                .setMessage("Remove \"${track.title ?: "this track"}\" from device storage?")
                .setPositiveButton("Delete") { _, _ ->
                    if (TrackDownloader.deleteDownloadedTrack(ctx, track)) {
                        val currentPos = data.indexOf(track).takeIf { it >= 0 } ?: adapterPos
                        if (currentPos in data.indices) {
                            data.removeAt(currentPos)
                            notifyItemRemoved(currentPos)
                            notifyItemRangeChanged(currentPos, data.size - currentPos)
                        }
                        Toast.makeText(ctx, "Deleted", Toast.LENGTH_SHORT).show()
                        bottomSheetDialog.dismiss()
                    } else {
                        Toast.makeText(ctx, "Failed to delete file", Toast.LENGTH_SHORT).show()
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
        bottomSheetDialog.setContentView(_binding.getRoot())
        bottomSheetDialog.show()
    }

    override fun getItemCount(): Int {
        return data.size
    }

    override fun getItemViewType(position: Int): Int {
        return if (data[position].title == "<shimmer>") 1 else 0
    }

    class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView)
}
