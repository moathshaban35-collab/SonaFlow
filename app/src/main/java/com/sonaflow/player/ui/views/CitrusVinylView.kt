package com.sonaflow.player.ui.views

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Custom animated spinning Citrus Orange Vinyl Disc view for Audio-Only mode in the Player screen.
 */
class CitrusVinylView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var spinAngle = 0f
    private var centerArt: Bitmap? = null

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val discPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#14100D")
    }
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val groovePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f
        color = Color.parseColor("#2A2018")
    }
    private val orangeRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f
        color = Color.parseColor("#FF8A24")
    }
    private val citrusBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF8A24")
    }
    private val citrusSegmentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFB55E")
    }
    private val citrusPithPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        color = Color.parseColor("#FFE0B8")
    }
    private val spindleOuterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1A120D")
    }
    private val spindleInnerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF9D42")
    }
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val clipPath = Path()
    private val artRect = RectF()
    private val segmentRect = RectF()

    private var animator: ValueAnimator? = null
    private var isCurrentlySpinning = false

    fun setCenterArtwork(bitmap: Bitmap?) {
        centerArt = bitmap
        invalidate()
    }

    fun setSpinning(spinning: Boolean) {
        if (spinning == isCurrentlySpinning) return
        isCurrentlySpinning = spinning
        if (spinning) {
            val anim = animator
            if (anim == null) {
                animator = ObjectAnimator.ofFloat(0f, 360f).apply {
                    duration = 11_000L
                    repeatCount = ValueAnimator.INFINITE
                    interpolator = LinearInterpolator()
                    addUpdateListener {
                        spinAngle = it.animatedValue as Float
                        invalidate()
                    }
                    start()
                }
            } else if (anim.isPaused) {
                anim.resume()
            } else if (!anim.isRunning) {
                anim.start()
            }
        } else {
            animator?.pause()
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        isCurrentlySpinning = false
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w / 2f
        val cy = h / 2f
        val maxRadius = min(w, h) / 2f
        val discRadius = maxRadius * 0.84f

        // 1. Warm Citrus Ambient Glow
        glowPaint.shader = RadialGradient(
            cx, cy, maxRadius,
            intArrayOf(
                Color.parseColor("#66FF8A24"),
                Color.parseColor("#24FF8A24"),
                Color.TRANSPARENT
            ),
            floatArrayOf(0.45f, 0.78f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, maxRadius, glowPaint)

        // Rotate vinyl + label smoothly
        canvas.save()
        canvas.rotate(spinAngle, cx, cy)

        // 2. Glossy Vinyl Disc Body
        canvas.drawCircle(cx, cy, discRadius, discPaint)

        // Subtle metallic vinyl sheen
        sheenPaint.shader = SweepGradient(
            cx, cy,
            intArrayOf(
                Color.parseColor("#00FFFFFF"),
                Color.parseColor("#24FFAC54"),
                Color.parseColor("#00FFFFFF"),
                Color.parseColor("#18FFFFFF"),
                Color.parseColor("#00FFFFFF")
            ),
            floatArrayOf(0f, 0.22f, 0.48f, 0.72f, 1f)
        )
        canvas.drawCircle(cx, cy, discRadius, sheenPaint)

        // 3. Concentric Vinyl Grooves
        val grooveCount = 9
        for (i in 1..grooveCount) {
            val r = discRadius * (0.48f + (i / grooveCount.toFloat()) * 0.48f)
            canvas.drawCircle(cx, cy, r, groovePaint)
        }

        // Outer Citrus Accent Rim
        canvas.drawCircle(cx, cy, discRadius - 2f, orangeRingPaint)

        // 4. Center Citrus Orange Label
        val labelRadius = discRadius * 0.44f
        canvas.drawCircle(cx, cy, labelRadius, citrusBgPaint)

        val art = centerArt
        if (art != null && !art.isRecycled) {
            // Draw circular album art inside a bright citrus border
            val artRadius = labelRadius * 0.86f
            canvas.save()
            clipPath.reset()
            clipPath.addCircle(cx, cy, artRadius, Path.Direction.CW)
            canvas.clipPath(clipPath)

            val scale = maxOf(
                (artRadius * 2f) / art.width,
                (artRadius * 2f) / art.height
            )
            val drawW = art.width * scale
            val drawH = art.height * scale
            artRect.set(cx - drawW / 2f, cy - drawH / 2f, cx + drawW / 2f, cy + drawH / 2f)
            canvas.drawBitmap(art, null, artRect, bitmapPaint)
            canvas.restore()

            // Citrus ring overlay around art
            citrusPithPaint.strokeWidth = 5f
            citrusPithPaint.color = Color.parseColor("#FF8A24")
            canvas.drawCircle(cx, cy, artRadius, citrusPithPaint)
        } else {
            // Draw stylized citrus orange slice segments when no bitmap yet
            segmentRect.set(
                cx - labelRadius * 0.85f,
                cy - labelRadius * 0.85f,
                cx + labelRadius * 0.85f,
                cy + labelRadius * 0.85f
            )
            for (seg in 0 until 8) {
                val startAngle = seg * 45f + 4f
                canvas.drawArc(segmentRect, startAngle, 37f, true, citrusSegmentPaint)
            }
            citrusPithPaint.strokeWidth = 3f
            citrusPithPaint.color = Color.parseColor("#FFE4C4")
            canvas.drawCircle(cx, cy, labelRadius * 0.88f, citrusPithPaint)
        }

        // 5. Center Vinyl Spindle
        canvas.drawCircle(cx, cy, labelRadius * 0.24f, spindleOuterPaint)
        canvas.drawCircle(cx, cy, labelRadius * 0.11f, spindleInnerPaint)

        canvas.restore()
    }
}
