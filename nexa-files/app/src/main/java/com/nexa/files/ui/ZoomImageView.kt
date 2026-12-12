package com.nexa.files.ui

import android.content.Context
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import androidx.appcompat.widget.AppCompatImageView

/** ImageView with pinch-zoom, double-tap zoom and panning; cooperates with ViewPager2 paging. */
class ZoomImageView @JvmOverloads constructor(c: Context, a: AttributeSet? = null) : AppCompatImageView(c, a) {
    private val m = Matrix()
    private val vals = FloatArray(9)
    private var minScale = 1f
    var onTap: (() -> Unit)? = null

    private val scaleDetector = ScaleGestureDetector(c, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            val cur = currentScale()
            val target = (cur * d.scaleFactor).coerceIn(minScale * 0.9f, minScale * 6f)
            val f = target / cur
            m.postScale(f, f, d.focusX, d.focusY)
            fix(); imageMatrix = m
            return true
        }

        override fun onScaleEnd(d: ScaleGestureDetector) {
            if (currentScale() < minScale) fit()
        }
    })

    private val gestures = GestureDetector(c, object : GestureDetector.SimpleOnGestureListener() {
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean { onTap?.invoke(); return true }
        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (currentScale() > minScale * 1.05f) fit() else {
                val f = (minScale * 2.5f) / currentScale()
                m.postScale(f, f, e.x, e.y); fix(); imageMatrix = m
            }
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (currentScale() > minScale * 1.02f && !scaleDetector.isInProgress) {
                m.postTranslate(-dx, -dy); fix(); imageMatrix = m
                return true
            }
            return false
        }

        override fun onDown(e: MotionEvent) = true
    })

    init { scaleType = ScaleType.MATRIX }

    private fun currentScale(): Float { m.getValues(vals); return vals[Matrix.MSCALE_X] }

    private fun fit() {
        val d = drawable ?: return
        val vw = width.toFloat(); val vh = height.toFloat()
        val dw = d.intrinsicWidth.toFloat(); val dh = d.intrinsicHeight.toFloat()
        if (vw <= 0 || vh <= 0 || dw <= 0 || dh <= 0) return
        val s = minOf(vw / dw, vh / dh)
        m.reset()
        m.postScale(s, s)
        m.postTranslate((vw - dw * s) / 2f, (vh - dh * s) / 2f)
        minScale = s
        imageMatrix = m
    }

    private fun fix() {
        val d = drawable ?: return
        val r = RectF(0f, 0f, d.intrinsicWidth.toFloat(), d.intrinsicHeight.toFloat())
        m.mapRect(r)
        var dx = 0f; var dy = 0f
        if (r.width() <= width) dx = (width - r.width()) / 2f - r.left
        else { if (r.left > 0) dx = -r.left; if (r.right < width) dx = width - r.right }
        if (r.height() <= height) dy = (height - r.height()) / 2f - r.top
        else { if (r.top > 0) dy = -r.top; if (r.bottom < height) dy = height - r.bottom }
        m.postTranslate(dx, dy)
    }

    override fun setImageDrawable(drawable: Drawable?) { super.setImageDrawable(drawable); fit() }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { super.onSizeChanged(w, h, ow, oh); fit() }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(e)
        gestures.onTouchEvent(e)
        val zoomed = currentScale() > minScale * 1.02f
        parent?.requestDisallowInterceptTouchEvent(zoomed || e.pointerCount > 1)
        return true
    }
}
