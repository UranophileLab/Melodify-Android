package dev.melodify.uranophilelab.adapters

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.graphics.toColorInt
import androidx.core.net.toUri
import androidx.palette.graphics.Palette
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.transition.Transition
import com.facebook.shimmer.ShimmerFrameLayout
import com.google.android.material.card.MaterialCardView
import com.google.gson.Gson
import dev.melodify.uranophilelab.R
import dev.melodify.uranophilelab.activities.ListActivity
import dev.melodify.uranophilelab.activities.MusicOverviewActivity
import dev.melodify.uranophilelab.model.AlbumItem
import dev.melodify.uranophilelab.utils.AnimatedMenuHelper
import dev.melodify.uranophilelab.utils.HapticUtil
import dev.melodify.uranophilelab.utils.MusicPlayerManager

class ActivityMainHeroAdapter(
    private val data: MutableList<AlbumItem?>
) : RecyclerView.Adapter<ActivityMainHeroAdapter.ViewHolder>() {

    private val eyebrowLabels = listOf(
        "Made for You",
        "New Pick",
        "Your Mix",
        "Top Selection",
        "Heavy Rotation",
        "Curated Mix"
    )

    private val fallbackFooterColors = listOf(
        "#8C3B2B".toColorInt(),
        "#5F5753".toColorInt(),
        "#2B4C65".toColorInt(),
        "#4B3B5E".toColorInt(),
        "#2F5A4B".toColorInt(),
        "#7A4B2A".toColorInt()
    )

    private val footerColorCache = HashMap<String, Int>()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val layoutRes = if (viewType == 0) {
            R.layout.activity_main_hero_item
        } else {
            R.layout.activity_main_hero_shimmer
        }
        val view = LayoutInflater.from(parent.context).inflate(layoutRes, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        if (getItemViewType(position) == 1) {
            (holder.itemView.findViewById<View?>(R.id.shimmer) as? ShimmerFrameLayout)?.startShimmer()
            return
        }

        val item = data.getOrNull(position) ?: return
        val card = holder.itemView.findViewById<MaterialCardView?>(R.id.hero_card)
        val footer = holder.itemView.findViewById<LinearLayout?>(R.id.hero_footer)
        val scrim = holder.itemView.findViewById<View?>(R.id.hero_artwork_scrim)
        val eyebrow = holder.itemView.findViewById<TextView?>(R.id.hero_eyebrow)
        val title = holder.itemView.findViewById<TextView?>(R.id.albumTitle)
        val subtitle = holder.itemView.findViewById<TextView?>(R.id.albumSubTitle)
        val coverImage = holder.itemView.findViewById<ImageView?>(R.id.coverImage)
        val moreBtn = holder.itemView.findViewById<View?>(R.id.more)

        eyebrow?.text = when (item.type) {
            "album" -> "Featured Album"
            "playlist" -> "Curated Playlist"
            else -> eyebrowLabels[position % eyebrowLabels.size]
        }

        title?.text = item.albumTitle()
        val sub = item.albumSubTitle()
        val resolvedSub = if (sub.isBlank()) "Tailored for you" else sub
        subtitle?.text = resolvedSub
        subtitle?.visibility = View.VISIBLE

        val fallbackColor = fallbackFooterColors[position % fallbackFooterColors.size]
        val coverUrl = item.albumCover
        val initialFooterColor = coverUrl?.let { footerColorCache[it] } ?: fallbackColor
        applyFooterColor(card, footer, scrim, initialFooterColor)

        if (!coverUrl.isNullOrEmpty() && coverUrl != "<shimmer>" && coverImage != null) {
            coverImage.tag = coverUrl
            Glide.with(coverImage.context)
                .asBitmap()
                .load(coverUrl.toUri())
                .placeholder(R.color.home_shimmer_surface)
                .centerCrop()
                .into(object : CustomTarget<Bitmap>() {
                    override fun onResourceReady(resource: Bitmap, transition: Transition<in Bitmap>?) {
                        if (coverImage.tag != coverUrl) return
                        coverImage.setImageBitmap(resource)

                        val cached = footerColorCache[coverUrl]
                        if (cached != null) {
                            applyFooterColor(card, footer, scrim, cached)
                            return
                        }

                        Palette.from(resource).generate { palette ->
                            if (coverImage.tag != coverUrl) return@generate
                            val rawColor = palette?.getDarkMutedColor(
                                palette.getMutedColor(
                                    palette.getDarkVibrantColor(
                                        palette.getDominantColor(fallbackColor)
                                    )
                                )
                            ) ?: fallbackColor
                            val refined = refineFooterColor(rawColor)
                            footerColorCache[coverUrl] = refined
                            applyFooterColor(card, footer, scrim, refined)
                        }
                    }

                    override fun onLoadCleared(placeholder: Drawable?) {
                        coverImage.setImageDrawable(placeholder)
                    }
                })
        } else if (coverImage != null) {
            coverImage.setImageResource(R.drawable.baseline_album_24)
            applyFooterColor(
                card,
                footer,
                scrim,
                ContextCompat.getColor(coverImage.context, R.color.home_hero_default_footer)
            )
        }

        moreBtn?.setOnClickListener { v ->
            HapticUtil.tap(v)
            val currentPos = holder.bindingAdapterPosition
            val currentItem = data.getOrNull(currentPos) ?: return@setOnClickListener
            if (currentItem.type == "album" || currentItem.type == "playlist") {
                AnimatedMenuHelper.showAnimatedAlbumMenu(
                    context = v.context,
                    albumItem = currentItem
                )
            } else {
                val songId = currentItem.id ?: return@setOnClickListener
                AnimatedMenuHelper.showAnimatedSongMenu(
                    context = v.context,
                    songId = songId,
                    title = currentItem.albumTitle(),
                    artist = currentItem.albumSubTitle(),
                    coverUrl = currentItem.albumCover ?: ""
                )
            }
        }

        holder.itemView.setOnClickListener { v ->
            HapticUtil.tap(v)
            val currentPos = holder.bindingAdapterPosition
            val currentItem = data.getOrNull(currentPos) ?: return@setOnClickListener
            val itemId = currentItem.id ?: return@setOnClickListener
            if (itemId == "<shimmer>") return@setOnClickListener

            if (currentItem.type == "album" || currentItem.type == "playlist") {
                v.context.startActivity(
                    Intent(v.context, ListActivity::class.java)
                        .putExtra("data", Gson().toJson(currentItem))
                        .putExtra("type", currentItem.type)
                        .putExtra("id", itemId)
                )
            } else {
                MusicPlayerManager.trackQueue?.clear()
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
                v.context.startActivity(
                    Intent(v.context, MusicOverviewActivity::class.java).putExtra("id", itemId)
                )
            }
        }
    }

    private fun refineFooterColor(color: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        // Rich, warm, legible background for crisp white editorial text
        hsv[1] = hsv[1].coerceAtMost(0.62f)
        hsv[2] = hsv[2].coerceIn(0.24f, 0.48f)
        return Color.HSVToColor(hsv)
    }

    private fun applyFooterColor(
        card: MaterialCardView?,
        footer: LinearLayout?,
        scrim: View?,
        color: Int
    ) {
        card?.setCardBackgroundColor(color)
        footer?.setBackgroundColor(color)
        val transparent = Color.argb(0, Color.red(color), Color.green(color), Color.blue(color))
        scrim?.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(transparent, color)
        )
    }

    override fun getItemCount(): Int = data.size

    override fun getItemViewType(position: Int): Int {
        val item = data.getOrNull(position) ?: return 0
        return if (item.albumTitle() == "<shimmer>") 1 else 0
    }

    class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView)
}
