package dev.melodify.uranophilelab.adapters

import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import dev.melodify.uranophilelab.R
import dev.melodify.uranophilelab.utils.MusicCategory

class MusicCategoryAdapter(
    private val categories: List<MusicCategory>,
    private val onCategorySelected: (MusicCategory) -> Unit
) : RecyclerView.Adapter<MusicCategoryAdapter.CategoryViewHolder>() {

    class CategoryViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val backgroundContainer: FrameLayout = itemView.findViewById(R.id.category_card_bg)
        val titleView: TextView = itemView.findViewById(R.id.category_card_title)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CategoryViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_category_card, parent, false)
        return CategoryViewHolder(view)
    }

    override fun onBindViewHolder(holder: CategoryViewHolder, position: Int) {
        val category = categories[position]
        holder.titleView.text = category.title
        holder.backgroundContainer.background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(category.startColor, category.endColor)
        )
        holder.itemView.setOnClickListener { onCategorySelected(category) }
    }

    override fun getItemCount(): Int = categories.size
}
