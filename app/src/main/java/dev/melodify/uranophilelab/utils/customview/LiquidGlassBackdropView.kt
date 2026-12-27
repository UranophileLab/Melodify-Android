package dev.melodify.uranophilelab.utils.customview

import android.content.Context
import android.graphics.Canvas
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.os.Build
import android.util.AttributeSet
import android.view.View
import android.view.ViewTreeObserver
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.core.widget.NestedScrollView
import dev.melodify.uranophilelab.R

/**
 * Live backdrop blur view for floating Liquid Glass pills/orbs.
 * Captures the scrolled content region directly beneath the view into a downscaled
 * hardware RenderNode and applies a GPU RenderEffect blur (API 31+).
 */
class LiquidGlassBackdropView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private var scrollTarget: View? = null
    private var contentView: View? = null

    private val baseBgColor: Int = ContextCompat.getColor(context, R.color.background)
    private val scrollLoc = IntArray(2)
    private val selfLoc = IntArray(2)
    private val bgLoc = IntArray(2)
    private var blurNode: Any? = null

    private val treeScrollListener = ViewTreeObserver.OnScrollChangedListener {
        if (isAttachedToWindow && isShown) {
            invalidate()
        }
    }

    private val contentLayoutListener = OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        if (isAttachedToWindow && isShown) {
            invalidate()
        }
    }

    init {
        isClickable = false
        isFocusable = false
    }

    val isLiveBlurSupported: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    val hasTarget: Boolean
        get() = scrollTarget != null && contentView != null

    fun attachToScrollView(nestedScrollView: NestedScrollView, scrollableContent: View) {
        attachToView(nestedScrollView, scrollableContent)
    }

    fun attachToView(scrollContainer: View, scrollableContent: View) {
        detachListeners()
        this.scrollTarget = scrollContainer
        this.contentView = scrollableContent

        if (isAttachedToWindow) {
            attachListeners()
        }
        invalidate()
    }

    fun refresh() {
        if (isAttachedToWindow && isShown) {
            invalidate()
        }
    }

    private fun attachListeners() {
        val sv = scrollTarget ?: return
        val content = contentView ?: return
        sv.viewTreeObserver.removeOnScrollChangedListener(treeScrollListener)
        sv.viewTreeObserver.addOnScrollChangedListener(treeScrollListener)
        content.removeOnLayoutChangeListener(contentLayoutListener)
        content.addOnLayoutChangeListener(contentLayoutListener)
    }

    private fun detachListeners() {
        scrollTarget?.viewTreeObserver?.let { vto ->
            if (vto.isAlive) {
                vto.removeOnScrollChangedListener(treeScrollListener)
            }
        }
        contentView?.removeOnLayoutChangeListener(contentLayoutListener)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attachListeners()
        post { refresh() }
    }

    override fun onDetachedFromWindow() {
        detachListeners()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            post { refresh() }
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        val sv = scrollTarget ?: return
        val content = contentView ?: return

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && canvas.isHardwareAccelerated) {
            drawRenderEffectBlur(canvas, sv, content)
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun drawRenderEffectBlur(
        canvas: Canvas,
        sv: View,
        content: View,
    ) {
        try {
            val node = (blurNode as? RenderNode) ?: RenderNode("LiquidGlassBackdropBlur").also {
                blurNode = it
            }

            val scale = 0.25f
            val scaledW = (width * scale).toInt().coerceAtLeast(1)
            val scaledH = (height * scale).toInt().coerceAtLeast(1)
            val blurRadius = 8.0f

            node.setPosition(0, 0, scaledW, scaledH)
            node.setRenderEffect(
                RenderEffect.createBlurEffect(blurRadius, blurRadius, Shader.TileMode.CLAMP),
            )

            sv.getLocationInWindow(scrollLoc)
            getLocationInWindow(selfLoc)
            val offsetX = if (sv === content) 0 else content.left
            val offsetY = if (sv === content) 0 else content.top
            val dx = (scrollLoc[0] - selfLoc[0] + offsetX - sv.scrollX).toFloat()
            val dy = (scrollLoc[1] - selfLoc[1] + offsetY - sv.scrollY).toFloat()

            val recCanvas = node.beginRecording(scaledW, scaledH)
            recCanvas.drawColor(baseBgColor)
            recCanvas.scale(scale, scale)

            // Draw the root container's background (e.g. dynamic album/playlist gradient) so the blur
            // reflects both gradient surfaces and scrolled items instead of falling back to solid black.
            val bgView = rootView?.findViewById<View>(R.id.main)
            val bgDrawable = bgView?.background
            if (bgView != null && bgDrawable != null) {
                bgView.getLocationInWindow(bgLoc)
                val saveBg = recCanvas.save()
                recCanvas.translate(
                    (bgLoc[0] - selfLoc[0]).toFloat(),
                    (bgLoc[1] - selfLoc[1]).toFloat(),
                )
                bgDrawable.draw(recCanvas)
                recCanvas.restoreToCount(saveBg)
            }

            recCanvas.translate(dx, dy)
            content.draw(recCanvas)
            node.endRecording()

            val saveCount = canvas.save()
            canvas.scale(width.toFloat() / scaledW.toFloat(), height.toFloat() / scaledH.toFloat())
            canvas.drawRenderNode(node)
            canvas.restoreToCount(saveCount)
        } catch (_: Throwable) {
            // Fall back silently to the translucent glass drawable overlay above this view
        }
    }
}
