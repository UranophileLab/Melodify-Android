package dev.melodify.uranophilelab.utils.customview

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Outline
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.widget.NestedScrollView
import dev.melodify.uranophilelab.R
import dev.melodify.uranophilelab.databinding.ViewMelodifyGlassNavBarBinding
import dev.melodify.uranophilelab.utils.HapticUtil

/**
 * Apple Music iOS 26-inspired Liquid Glass Floating Navigation Bar:
 * - Frosted stadium glass capsule containing Home, Favorites, and Library
 * - Detached floating circular frosted Search orb on the right
 * - Traveling frosted oval lens indicator with spring interpolation
 * - Vibrant brand coral-red active tab icon/label matching Light & Dark themes
 */
class MelodifyGlassNavBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private val binding: ViewMelodifyGlassNavBarBinding

    var onTabSelectedListener: ((tabId: Int) -> Unit)? = null
    private var currentSelectedTabId: Int = R.id.nav_home

    private val capsuleTabViews = mutableMapOf<Int, View>()
    private val tabIcons = mutableMapOf<Int, ImageView>()
    private val tabLabels = mutableMapOf<Int, TextView>()

    private var pillAnimator: ValueAnimator? = null

    init {
        binding = ViewMelodifyGlassNavBarBinding.inflate(LayoutInflater.from(context), this)
        clipChildren = false
        clipToPadding = false

        capsuleTabViews[R.id.nav_home] = binding.tabHome
        capsuleTabViews[R.id.nav_favorites] = binding.tabFavorites
        capsuleTabViews[R.id.nav_radio] = binding.tabRadio
        capsuleTabViews[R.id.nav_library] = binding.tabLibrary

        tabIcons[R.id.nav_home] = binding.tabHomeIcon
        tabIcons[R.id.nav_favorites] = binding.tabFavoritesIcon
        tabIcons[R.id.nav_radio] = binding.tabRadioIcon
        tabIcons[R.id.nav_library] = binding.tabLibraryIcon

        tabLabels[R.id.nav_home] = binding.tabHomeLabel
        tabLabels[R.id.nav_favorites] = binding.tabFavoritesLabel
        tabLabels[R.id.nav_radio] = binding.tabRadioLabel
        tabLabels[R.id.nav_library] = binding.tabLibraryLabel

        setupClickListeners()
        setupGlassOutlines()

        post {
            movePillToTab(currentSelectedTabId, animate = false)
        }
    }

    private fun setupGlassOutlines() {
        val pillOutlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                if (view.width > 0 && view.height > 0) {
                    val radius = minOf(view.width, view.height) / 2f
                    outline.setRoundRect(0, 0, view.width, view.height, radius)
                }
            }
        }
        binding.navGlassContainer.outlineProvider = pillOutlineProvider
        binding.navGlassContainer.clipToOutline = true

        binding.tabSearch.outlineProvider = pillOutlineProvider
        binding.tabSearch.clipToOutline = true
    }

    fun attachBackdrop(nestedScrollView: NestedScrollView, scrollableContent: View) {
        binding.navBlurBg.attachToScrollView(nestedScrollView, scrollableContent)
        binding.searchBlurBg.attachToScrollView(nestedScrollView, scrollableContent)

        val overlayAlpha = if (binding.navBlurBg.isLiveBlurSupported) 0.50f else 1.0f
        binding.navGlassOverlay.alpha = overlayAlpha
        binding.searchGlassOverlay.alpha = overlayAlpha
    }

    fun refreshBackdrop() {
        binding.navBlurBg.refresh()
        binding.searchBlurBg.refresh()
    }

    private fun setupClickListeners() {
        capsuleTabViews.forEach { (tabId, view) ->
            view.setOnClickListener {
                HapticUtil.tap(this)
                if (currentSelectedTabId != tabId) {
                    selectTab(tabId)
                }
                onTabSelectedListener?.invoke(tabId)
            }
        }

        binding.tabSearch.setOnClickListener {
            HapticUtil.tap(this)
            onTabSelectedListener?.invoke(R.id.nav_search)
        }
    }

    fun selectTab(tabId: Int, animate: Boolean = true) {
        if (!capsuleTabViews.containsKey(tabId)) return
        currentSelectedTabId = tabId
        updateTabStyles()
        movePillToTab(tabId, animate)
    }

    private fun updateTabStyles() {
        val activeColor = ContextCompat.getColor(context, R.color.spotify_green)
        val inactiveColor = ContextCompat.getColor(context, R.color.glass_icon_inactive)

        capsuleTabViews.keys.forEach { tabId ->
            val isSelected = tabId == currentSelectedTabId
            val icon = tabIcons[tabId]
            val label = tabLabels[tabId]

            if (isSelected) {
                icon?.setColorFilter(activeColor)
                label?.setTextColor(activeColor)
                label?.alpha = 1.0f
                icon?.alpha = 1.0f
            } else {
                icon?.setColorFilter(inactiveColor)
                label?.setTextColor(inactiveColor)
                label?.alpha = 0.85f
                icon?.alpha = 0.85f
            }
        }
    }

    private fun movePillToTab(tabId: Int, animate: Boolean) {
        val targetTab = capsuleTabViews[tabId] ?: return
        if (targetTab.width == 0) {
            targetTab.post { movePillToTab(tabId, animate) }
            return
        }

        val pill = binding.activeTabPill
        val targetLeft = targetTab.left
        val targetWidth = targetTab.width

        pillAnimator?.cancel()

        if (!animate) {
            val lp = pill.layoutParams as FrameLayout.LayoutParams
            lp.width = targetWidth
            lp.leftMargin = targetLeft
            pill.layoutParams = lp
            updateTabStyles()
            return
        }

        val initialLeft = (pill.layoutParams as FrameLayout.LayoutParams).leftMargin
        val initialWidth = pill.width

        pillAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 320
            interpolator = OvershootInterpolator(1.08f)
            addUpdateListener { animator ->
                val fraction = animator.animatedValue as Float
                val currentLeft = (initialLeft + (targetLeft - initialLeft) * fraction).toInt()
                val currentWidth = (initialWidth + (targetWidth - initialWidth) * fraction).toInt()

                val lp = pill.layoutParams as FrameLayout.LayoutParams
                lp.width = currentWidth
                lp.leftMargin = currentLeft
                pill.layoutParams = lp
            }
            start()
        }
    }
}
