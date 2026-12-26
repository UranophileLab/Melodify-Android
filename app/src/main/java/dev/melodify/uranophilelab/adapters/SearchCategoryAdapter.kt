package dev.melodify.uranophilelab.adapters

import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import dev.melodify.uranophilelab.R
import dev.melodify.uranophilelab.utils.MoodCategoryCurator
import dev.melodify.uranophilelab.utils.MoodGenre

class SearchCategoryAdapter(
    private val categories: List<MoodGenre>,
    private val onCategoryClick: (MoodGenre) -> Unit
) : RecyclerView.Adapter<SearchCategoryAdapter.ViewHolder>() {

    class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val gradientBg: FrameLayout = itemView.findViewById(R.id.category_gradient_bg)
        val titleText: TextView = itemView.findViewById(R.id.category_title)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_search_category, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val category = categories[position]
        val curated = MoodCategoryCurator.curate(category)
        holder.titleText.text = curated.title
        holder.gradientBg.background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(curated.startColor, curated.endColor)
        )
        holder.itemView.setOnClickListener {
            onCategoryClick(category)
        }
    }

    override fun getItemCount(): Int = categories.size
}
