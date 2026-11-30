package dev.melodify.uranophilelab.utils.customview

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.util.TypedValue
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import dev.melodify.uranophilelab.R
import kotlin.math.abs
import kotlin.math.roundToInt

class EqBandSliderView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private fun dp(value: Float): Float = value * resources.displayMetrics.density
    private fun sp95(): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_SP,
        9.5f,
        resources.displayMetrics
    )

    var bandIndex: Int = 0
    var minGain: Float = -12f
    var maxGain: Float = 12f
    var currentGain: Float = 0f
        private set

    var onGainChangedListener: ((bandIndex: Int, gainDb: Float) -> Unit)? = null

    private var isDragging = false
    private var lastClickTime: Long = 0L

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#38888888")
        style = Paint.Style.FILL
    }

    private val centerTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#77888888")
        strokeWidth = dp(1f)
        style = Paint.Style.STROKE
    }

    private val activeTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F43F5E")
        style = Paint.Style.FILL
    }

    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#888888")
        style = Paint.Style.FILL
    }

    private val thumbBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.background)
        strokeWidth = dp(1.5f)
        style = Paint.Style.STROKE
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = sp95()
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private val rectF = RectF()

    fun setGain(gain: Float, notify: Boolean = false) {
        val rounded = gain.coerceIn(minGain, maxGain).roundToInt().toFloat()
        if (rounded != currentGain) {
            currentGain = rounded
            invalidate()
            if (notify) {
                onGainChangedListener?.invoke(bandIndex, currentGain)
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false

        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                val now = System.currentTimeMillis()
                if (now - lastClickTime < 300) {
                    // Double tap detected: reset to 0
                    setGain(0f, notify = true)
                    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    isDragging = false
                    lastClickTime = 0L
                    invalidate()
                    return true
                }
                lastClickTime = now
                isDragging = true
                parent.requestDisallowInterceptTouchEvent(true)
                updateGainFromTouch(event.y)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                isDragging = true
                parent.requestDisallowInterceptTouchEvent(true)
                updateGainFromTouch(event.y)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isDragging = false
                parent.requestDisallowInterceptTouchEvent(false)
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun updateGainFromTouch(y: Float) {
        val h = height.toFloat()
        if (h <= 0) return

        val padding = dp(12f)
        val usableH = (h - 2 * padding).coerceAtLeast(1f)
        val clampedY = (y - padding).coerceIn(0f, usableH)

        val fraction = 1f - (clampedY / usableH)
        val calculatedGain = (minGain + fraction * (maxGain - minGain)).roundToInt().toFloat()

        if (calculatedGain != currentGain) {
            if (calculatedGain == 0f || currentGain == 0f) {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            } else {
                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            }
            currentGain = calculatedGain
            invalidate()
            onGainChangedListener?.invoke(bandIndex, currentGain)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0 || h <= 0) return

        val cx = w / 2f
        val padding = dp(12f)
        val usableH = (h - 2 * padding).coerceAtLeast(1f)

        fun gainToY(g: Float): Float {
            val fraction = 1f - ((g - minGain) / (maxGain - minGain))
            return padding + fraction * usableH
        }

        val trackWidth = dp(4f)
        // Inactive track
        rectF.set(cx - trackWidth / 2f, padding, cx + trackWidth / 2f, h - padding)
        canvas.drawRoundRect(rectF, trackWidth / 2f, trackWidth / 2f, trackPaint)

        val centerY = gainToY(0f)

        // Center tick at 0 dB
        val tickHalf = dp(6f)
        canvas.drawLine(cx - tickHalf, centerY, cx + tickHalf, centerY, centerTickPaint)

        // Active fill
        val thumbY = gainToY(currentGain)
        val fillTop = Math.min(centerY, thumbY)
        val fillBottom = Math.max(centerY, thumbY)

        val isChanged = abs(currentGain) > 0.1f
        if (isChanged && isEnabled) {
            rectF.set(cx - trackWidth / 2f, fillTop, cx + trackWidth / 2f, fillBottom)
            canvas.drawRoundRect(rectF, trackWidth / 2f, trackWidth / 2f, activeTrackPaint)
        }

        // Thumb styling: neutral gray at 0 dB, accent red when changed or dragging
        thumbPaint.color = if ((isChanged || isDragging) && isEnabled) {
            Color.parseColor("#F43F5E")
        } else {
            Color.parseColor("#757575")
        }

        val thumbWidth = (w * 0.86f).coerceIn(dp(20f), dp(32f))
        val thumbHeight = if (isDragging && isEnabled) dp(22f) else dp(18f)
        val thumbTop = (thumbY - thumbHeight / 2f).coerceIn(dp(2f), h - dp(2f) - thumbHeight)
        val thumbRadius = dp(6f)

        rectF.set(cx - thumbWidth / 2f, thumbTop, cx + thumbWidth / 2f, thumbTop + thumbHeight)

        val currentAlpha = if (isEnabled) 255 else 90
        thumbPaint.alpha = currentAlpha
        activeTrackPaint.alpha = currentAlpha

        canvas.drawRoundRect(rectF, thumbRadius, thumbRadius, thumbPaint)
        canvas.drawRoundRect(rectF, thumbRadius, thumbRadius, thumbBorderPaint)

        // Gain value text on thumb
        val gainInt = currentGain.roundToInt()
        val textStr = if (gainInt > 0) "+$gainInt" else "$gainInt"
        val textY = rectF.centerY() - ((textPaint.descent() + textPaint.ascent()) / 2f)
        textPaint.alpha = if (isEnabled) 255 else 140
        canvas.drawText(textStr, cx, textY, textPaint)
    }
}
