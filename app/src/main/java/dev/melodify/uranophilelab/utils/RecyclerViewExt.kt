package dev.melodify.uranophilelab.utils

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.recyclerview.widget.RecyclerView
import me.everything.android.ui.overscroll.HorizontalOverScrollBounceEffectDecorator
import me.everything.android.ui.overscroll.IOverScrollState
import me.everything.android.ui.overscroll.adapters.RecyclerViewOverScrollDecorAdapter
import kotlin.math.abs

/**
 * Attaches a StartSnapHelper so RecyclerView items snap smoothly to the
 * START edge when scrolling stops — like the fluid "magnetic" feel in Apple apps.
 *
 * Uses StartSnapHelper (not LinearSnapHelper) to prevent the first / last item
 * from being clipped when they can't reach the viewport center.
 *
 * Safe to call multiple times; will not attach duplicate helpers.
 */
fun RecyclerView.attachSnapHelper() {
    // Avoid attaching multiple snap helpers
    if (onFlingListener != null) return
    StartSnapHelper().attachToRecyclerView(this)
}

/**
 * Attaches horizontal iOS-style bounce overscroll that avoids trapping touches
 * inside a parent NestedScrollView/SwipeRefreshLayout:
 * - Disables overscroll when the list cannot scroll horizontally at all
 *   (e.g., a single-item carousel leaving empty space on the right).
 * - Requires touch slop and clear horizontal intent before engaging overscroll,
 *   so vertical scrolling is never blocked by slight horizontal jitter.
 * - Always releases parent intercept disallow on UP/CANCEL.
 */
@SuppressLint("ClickableViewAccessibility")
fun RecyclerView.attachSafeHorizontalOverScroll() {
    val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    val adapter = object : RecyclerViewOverScrollDecorAdapter(this) {
        override fun isInAbsoluteStart(): Boolean {
            return (canScrollHorizontally(-1) || canScrollHorizontally(1)) &&
                super.isInAbsoluteStart()
        }

        override fun isInAbsoluteEnd(): Boolean {
            return (canScrollHorizontally(-1) || canScrollHorizontally(1)) &&
                super.isInAbsoluteEnd()
        }
    }
    val decorator = HorizontalOverScrollBounceEffectDecorator(adapter)

    var downX = 0f
    var downY = 0f
    var gestureDecided = false
    var isHorizontalGesture = false

    setOnTouchListener { v, event ->
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.rawX
                downY = event.rawY
                gestureDecided = false
                isHorizontalGesture = false
                decorator.onTouch(v, event)
            }
            MotionEvent.ACTION_MOVE -> {
                if (!canScrollHorizontally(-1) && !canScrollHorizontally(1)) {
                    if (decorator.currentState != IOverScrollState.STATE_IDLE) {
                        val cancel = MotionEvent.obtain(event).apply {
                            action = MotionEvent.ACTION_CANCEL
                        }
                        decorator.onTouch(v, cancel)
                        cancel.recycle()
                    }
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return@setOnTouchListener false
                }
                if (!gestureDecided) {
                    val dx = abs(event.rawX - downX)
                    val dy = abs(event.rawY - downY)
                    if (dx > touchSlop || dy > touchSlop) {
                        gestureDecided = true
                        isHorizontalGesture = dx > dy
                        if (!isHorizontalGesture) {
                            parent?.requestDisallowInterceptTouchEvent(false)
                            return@setOnTouchListener false
                        }
                    } else {
                        return@setOnTouchListener false
                    }
                }
                if (!isHorizontalGesture) {
                    return@setOnTouchListener false
                }
                decorator.onTouch(v, event)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                gestureDecided = false
                isHorizontalGesture = false
                val handled = decorator.onTouch(v, event)
                parent?.requestDisallowInterceptTouchEvent(false)
                handled
            }
            else -> decorator.onTouch(v, event)
        }
    }
}

