package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.widget.ImageView
import kotlin.math.abs

/** Keeps the fitted page stable while zooming and pans within the visible page. */
internal class NexusReaderImageView(context: Context, private val pageBy: (Int) -> Unit) : ImageView(context) {
    private val pageMatrix = Matrix()
    private var zoom = 1f
    private var left = 0f
    private var top = 0f
    private var scaledInGesture = false
    private var beganAtLeft = false
    private var beganAtRight = false
    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
            scaledInGesture = true
            return true
        }

        override fun onScale(detector: ScaleGestureDetector): Boolean {
            zoomAt(zoom * detector.scaleFactor, detector.focusX, detector.focusY)
            return true
        }
    })
    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(event: MotionEvent) = true

        override fun onDoubleTap(event: MotionEvent): Boolean {
            zoomAt(if (zoom > 1f) 1f else 2f, event.x, event.y)
            return true
        }

        override fun onScroll(first: MotionEvent?, last: MotionEvent, dx: Float, dy: Float): Boolean {
            if (zoom <= 1f || scaleDetector.isInProgress) return false
            left -= dx
            top -= dy
            layoutPage()
            return true
        }

        override fun onFling(first: MotionEvent?, last: MotionEvent, vx: Float, vy: Float): Boolean {
            if (first == null || scaledInGesture || scaleDetector.isInProgress || abs(vx) <= abs(vy) ||
                abs(last.x - first.x) < 48f * resources.displayMetrics.density) return false
            val forward=last.x<first.x
            // A second deliberate outward swipe from an already reached
            // edge changes pages at any zoom. Ordinary in-page pans remain pans.
            if(zoom>1f && !(if(forward)beganAtRight else beganAtLeft))return false
            pageBy(if (forward) 1 else -1)
            return true
        }

        override fun onSingleTapConfirmed(event: MotionEvent): Boolean = performClick()
    })

    init {
        scaleType = ScaleType.MATRIX
        isClickable = true
    }

    fun showPage(bitmap: Bitmap, index: Int) {
        setImageBitmap(bitmap)
        zoom = 1f
        contentDescription = "Page ${index + 1}"
        layoutPage()
    }

    private fun zoomAt(requested: Float, x: Float, y: Float) {
        val next = requested.coerceIn(1f, 4f)
        left = x - (x - left) * next / zoom
        top = y - (y - top) * next / zoom
        zoom = next
        layoutPage()
    }

    private fun layoutPage() {
        val image = drawable ?: return
        if (image.intrinsicWidth <= 0 || image.intrinsicHeight <= 0 || width <= 0 || height <= 0) return
        val fit = minOf(width.toFloat() / image.intrinsicWidth, height.toFloat() / image.intrinsicHeight)
        val drawWidth = image.intrinsicWidth * fit * zoom
        val drawHeight = image.intrinsicHeight * fit * zoom
        left = if (drawWidth <= width) (width - drawWidth) / 2f else left.coerceIn(width - drawWidth, 0f)
        top = if (drawHeight <= height) (height - drawHeight) / 2f else top.coerceIn(height - drawHeight, 0f)
        pageMatrix.setScale(fit * zoom, fit * zoom)
        pageMatrix.postTranslate(left, top)
        imageMatrix = pageMatrix
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        layoutPage()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            scaledInGesture = false
            val d=drawable
            val fitted=if(d!=null&&d.intrinsicWidth>0&&d.intrinsicHeight>0&&width>0&&height>0)
                minOf(width.toFloat()/d.intrinsicWidth,height.toFloat()/d.intrinsicHeight)*d.intrinsicWidth*zoom
                else width.toFloat()
            val tolerance=3f*resources.displayMetrics.density
            beganAtLeft=fitted<=width||left>=-tolerance
            beganAtRight=fitted<=width||left<=width-fitted+tolerance
        }
        scaleDetector.onTouchEvent(event)
        gestures.onTouchEvent(event)
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
