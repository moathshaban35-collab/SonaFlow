package com.sonaflow.player.ui.views

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import kotlin.math.min

/**
 * Custom decorative vinyl + citrus orange-slice graphic for the Home screen Hero Card ("مزيجك المنعش").
 */
class HeroCitrusArtView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val vinylPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1A110B")
    }
    private val vinylGroovePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        color = Color.parseColor("#382518")
    }
    private val vinylCenterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF9E3D")
    }
    private val citrusOuterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFF0D8")
    }
    private val citrusFleshPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF7A14")
    }
    private val citrusSegmentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFB65C")
    }
    private val spindlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#120C08")
    }
    private val arcRect = RectF()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val r = min(w, h) * 0.42f

        // 1. Dark Vinyl Disc offset slightly to one side
        val vx = w * 0.60f
        val vy = h * 0.50f
        canvas.drawCircle(vx, vy, r, vinylPaint)
        for (i in 1..4) {
            canvas.drawCircle(vx, vy, r * (0.45f + i * 0.12f), vinylGroovePaint)
        }
        canvas.drawCircle(vx, vy, r * 0.34f, vinylCenterPaint)
        canvas.drawCircle(vx, vy, r * 0.10f, spindlePaint)

        // 2. Fresh Citrus Slice overlapping nicely on the opposite side
        val cx = w * 0.36f
        val cy = h * 0.56f
        val cr = r * 0.84f

        canvas.drawCircle(cx, cy, cr, citrusOuterPaint)
        canvas.drawCircle(cx, cy, cr * 0.90f, citrusFleshPaint)

        val segR = cr * 0.82f
        arcRect.set(cx - segR, cy - segR, cx + segR, cy + segR)
        for (i in 0 until 8) {
            canvas.drawArc(arcRect, i * 45f + 5f, 35f, true, citrusSegmentPaint)
        }
        canvas.drawCircle(cx, cy, cr * 0.14f, citrusOuterPaint)
    }
}
