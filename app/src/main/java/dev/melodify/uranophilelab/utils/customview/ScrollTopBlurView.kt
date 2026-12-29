package dev.melodify.uranophilelab.utils.customview

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.os.Build
import android.util.AttributeSet
import android.view.View
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.widget.NestedScrollView
import dev.melodify.uranophilelab.R

/**
 * Scroll-driven frosted blur overlay pinned to the top edge of the Home screen.
 * - Invisible at scrollY == 0 so the header and pull-to-refresh remain completely crisp.
 * - Fades in smoothly as the user scrolls, applying a live hardware RenderNode + RenderEffect
 *   backdrop blur (API 31+) with a feathered bottom gradient mask and theme-adaptive tint.
 * - Falls back gracefully to a frosted translucent gradient scrim on API < 31.
 */
class ScrollTopBlurView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var scrollView: NestedScrollView? = null
    private var contentView: View? = null

    private var blurProgress: Float = 0f
    private val fadeDistancePx: Float = 44f * resources.displayMetrics.density

    private val baseBgColor: Int = ContextCompat.getColor(context, R.color.background)
    private val glassTintColor: Int = ContextCompat.getColor(context, R.color.glass_nav_background)

    private val tintPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fallbackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }

    private val scrollLoc = IntArray(2)
    private val selfLoc = IntArray(2)

    private var blurNode: Any? = null
    private var cachedBlurEffect: Any? = null
    private var isRecordingBackdrop = false
    private var lastWidth = 0
    private var lastHeight = 0

    private val treeScrollListener = android.view.ViewTreeObserver.OnScrollChangedListener {
        val sv = scrollView ?: return@OnScrollChangedListener
        if (blurProgress > 0.005f || sv.scrollY > 0) {
            updateForScroll(sv.scrollY)
        }
    }

    private val scrollChangeListener = NestedScrollView.OnScrollChangeListener { _, _, scrollY, _, _ ->
        updateForScroll(scrollY)
    }

    init {
        alpha = 0f
        visibility = INVISIBLE
        isClickable = false
        isFocusable = false
    }

    fun attachToScrollView(nestedScrollView: NestedScrollView, scrollableContent: View) {
        this.scrollView?.setOnScrollChangeListener(null as NestedScrollView.OnScrollChangeListener?)
        this.scrollView = nestedScrollView
        this.contentView = scrollableContent

        nestedScrollView.setOnScrollChangeListener(scrollChangeListener)
        if (isAttachedToWindow) {
            nestedScrollView.viewTreeObserver.removeOnScrollChangedListener(treeScrollListener)
            nestedScrollView.viewTreeObserver.addOnScrollChangedListener(treeScrollListener)
        }
        updateForScroll(nestedScrollView.scrollY)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        scrollView?.setOnScrollChangeListener(scrollChangeListener)
        scrollView?.viewTreeObserver?.let { vto ->
            vto.removeOnScrollChangedListener(treeScrollListener)
            vto.addOnScrollChangedListener(treeScrollListener)
        }
    }

    override fun onDetachedFromWindow() {
        scrollView?.setOnScrollChangeListener(null as NestedScrollView.OnScrollChangeListener?)
        scrollView?.viewTreeObserver?.let { vto ->
            if (vto.isAlive) {
                vto.removeOnScrollChangedListener(treeScrollListener)
            }
        }
        super.onDetachedFromWindow()
    }

    private fun updateForScroll(scrollY: Int) {
        val raw = (scrollY / fadeDistancePx).coerceIn(0f, 1f)
        val eased = raw * raw * (3f - 2f * raw)
        blurProgress = eased
        alpha = eased
        if (eased <= 0.005f) {
            if (visibility != INVISIBLE) visibility = INVISIBLE
        } else {
            if (visibility != VISIBLE) visibility = VISIBLE
            invalidate()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        lastWidth = w
        lastHeight = h

        val topTint = ColorUtils.setAlphaComponent(glassTintColor, 150)
        val midTint = ColorUtils.setAlphaComponent(glassTintColor, 90)
        val bottomTint = ColorUtils.setAlphaComponent(glassTintColor, 0)
        tintPaint.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            intArrayOf(topTint, midTint, bottomTint),
            floatArrayOf(0f, 0.58f, 1f),
            Shader.TileMode.CLAMP
        )

        val fallbackTop = ColorUtils.setAlphaComponent(baseBgColor, 232)
        val fallbackMid = ColorUtils.setAlphaComponent(baseBgColor, 168)
        val fallbackBottom = ColorUtils.setAlphaComponent(baseBgColor, 0)
        fallbackPaint.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            intArrayOf(fallbackTop, fallbackMid, fallbackBottom),
            floatArrayOf(0f, 0.60f, 1f),
            Shader.TileMode.CLAMP
        )

        maskPaint.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            intArrayOf(Color.BLACK, Color.BLACK, Color.TRANSPARENT),
            floatArrayOf(0f, 0.56f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        if (isRecordingBackdrop || blurProgress <= 0.005f || width <= 0 || height <= 0 || !isShown || windowVisibility != VISIBLE) return

        val sv = scrollView
        val content = contentView
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            canvas.isHardwareAccelerated &&
            sv != null &&
            content != null &&
            sv.isLaidOut &&
            content.isLaidOut
        ) {
            if (drawRenderEffectBlur(canvas, sv, content)) {
                return
            }
        }

        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fallbackPaint)
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun drawRenderEffectBlur(
        canvas: Canvas,
        sv: NestedScrollView,
        content: View
    ): Boolean {
        isRecordingBackdrop = true
        var recordingStarted = false
        var activeNode: RenderNode? = null
        return try {
            val node = (blurNode as? RenderNode) ?: RenderNode("HomeScrollTopBlur").also {
                blurNode = it
            }
            activeNode = node

            val scale = 0.25f
            val scaledW = (width * scale).toInt().coerceAtLeast(1)
            val scaledH = (height * scale).toInt().coerceAtLeast(1)
            val blurRadius = 7.5f

            val effect = (cachedBlurEffect as? RenderEffect)
                ?: RenderEffect.createBlurEffect(blurRadius, blurRadius, Shader.TileMode.CLAMP).also {
                    cachedBlurEffect = it
                }

            node.setPosition(0, 0, scaledW, scaledH)
            node.setRenderEffect(effect)

            sv.getLocationInWindow(scrollLoc)
            getLocationInWindow(selfLoc)
            val dx = (scrollLoc[0] - selfLoc[0] + content.left - sv.scrollX).toFloat()
            val dy = (scrollLoc[1] - selfLoc[1] + content.top - sv.scrollY).toFloat()

            val recCanvas = node.beginRecording(scaledW, scaledH)
            recordingStarted = true
            recCanvas.drawColor(baseBgColor)
            recCanvas.scale(scale, scale)
            recCanvas.translate(dx, dy)
            content.draw(recCanvas)
            node.endRecording()
            recordingStarted = false

            val layerSave = canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), null)
            val nodeSave = canvas.save()
            canvas.scale(width.toFloat() / scaledW.toFloat(), height.toFloat() / scaledH.toFloat())
            canvas.drawRenderNode(node)
            canvas.restoreToCount(nodeSave)

            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), tintPaint)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), maskPaint)
            canvas.restoreToCount(layerSave)
            true
        } catch (_: Throwable) {
            if (recordingStarted) {
                try {
                    activeNode?.endRecording()
                } catch (_: Throwable) {
                }
            }
            false
        } finally {
            isRecordingBackdrop = false
        }
    }
}
