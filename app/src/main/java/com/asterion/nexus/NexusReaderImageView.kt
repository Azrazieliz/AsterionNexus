package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.ImageView

/** Keeps the fitted page stable while zooming and pans within the visible page. */
internal class NexusReaderImageView(context: Context, private val pageBy: (Int) -> Unit) : ImageView(context) {
    private val pageMatrix = Matrix()
    private var zoom = 1f
    private var left = 0f
    private var top = 0f
    private var drawWidth = 0f
    private var drawHeight = 0f
    private var detail: NexusPageDetailSession? = null
    private val destination = RectF()
    private val filter = Paint(Paint.FILTER_BITMAP_FLAG)
    private var reading = false
    private var scaledInGesture = false
    private var readingZoom = 2f
    private var turnPointer = -1
    private var turnX = 0f
    private var turnY = 0f
    private var tapDownTime = -1L
    private val swipeThreshold = 64f * resources.displayMetrics.density
    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
            scaledInGesture = true
            turnPointer = -1
            return true
        }

        override fun onScale(detector: ScaleGestureDetector): Boolean {
            zoomAt(zoom * detector.scaleFactor, detector.focusX, detector.focusY)
            return true
        }
    })
    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(event: MotionEvent): Boolean {
            tapDownTime = event.downTime
            return true
        }

        override fun onDoubleTap(event: MotionEvent): Boolean {
            turnPointer = -1
            zoomAt(if (zoom > 1f) 1f else readingZoom, event.x, event.y)
            return true
        }

        override fun onScroll(first: MotionEvent?, last: MotionEvent, dx: Float, dy: Float): Boolean {
            if (zoom <= 1f || scaleDetector.isInProgress) return false
            left -= dx
            top -= dy
            layoutPage()
            return true
        }

        override fun onSingleTapConfirmed(event: MotionEvent): Boolean {
            if (event.downTime != tapDownTime || scaledInGesture) return false
            if(zoom<=1.01f&&!scaleDetector.isInProgress){
                val delta=NexusReaderPagePolicy.tapDelta(event.x,width.toFloat())
                if(delta!=0){pageBy(delta);return true}
            }
            return performClick()
        }
    })

    init {
        scaleType = ScaleType.MATRIX
        isClickable = true
    }

    fun isZoomed():Boolean=zoom>1.01f||scaleDetector.isInProgress

    fun showPage(bitmap: Bitmap, index: Int, source: NexusContinuousReader.ComicDetail? = null, retry: View? = null) {
        clearPageDetail()
        setImageBitmap(bitmap)
        zoom = 1f
        contentDescription = "Page ${index + 1}"
        if (source != null && retry != null) {
            detail = NexusPageDetailSession(index, bitmap.width, bitmap.height, source, retry) { invalidate() }
        }
        layoutPage()
    }

    fun clearPageDetail() {
        turnPointer = -1
        tapDownTime = -1L
        detail?.stop()
        detail = null
    }

    fun setReadingActive(active: Boolean) {
        reading = active
        if (active) layoutPage() else {
            turnPointer = -1
            tapDownTime = -1L
            detail?.stop()
        }
    }

    fun retryPageDetail() {
        detail?.stop()
        layoutPage()
    }

    private fun zoomAt(requested: Float, x: Float, y: Float) {
        if (!requested.isFinite() || !x.isFinite() || !y.isFinite()) return
        val next = requested.coerceIn(1f, 2f * readingZoom)
        left = x - (x - left) * next / zoom
        top = y - (y - top) * next / zoom
        zoom = next
        layoutPage()
    }

    private fun layoutPage() {
        val image = drawable ?: return
        if (image.intrinsicWidth <= 0 || image.intrinsicHeight <= 0 || width <= 0 || height <= 0) {
            detail?.stop()
            return
        }
        val fit = minOf(width.toFloat() / image.intrinsicWidth, height.toFloat() / image.intrinsicHeight)
        readingZoom = NexusReaderPagePolicy.readingZoom(image.intrinsicWidth * fit,
            image.intrinsicHeight * fit, width, height)
        drawWidth = image.intrinsicWidth * fit * zoom
        drawHeight = image.intrinsicHeight * fit * zoom
        left = if (drawWidth <= width) (width - drawWidth) / 2f else left.coerceIn(width - drawWidth, 0f)
        top = if (drawHeight <= height) (height - drawHeight) / 2f else top.coerceIn(height - drawHeight, 0f)
        pageMatrix.setScale(fit * zoom, fit * zoom)
        pageMatrix.postTranslate(left, top)
        imageMatrix = pageMatrix
        if (reading && isAttachedToWindow) detail?.let {
            it.move(NexusPageWindow.visible(left, top, drawWidth, drawHeight, width, height,
                it.overviewWidth, it.overviewHeight))
        }
    }

    override fun onDraw(canvas: Canvas) {
        val pixels = detail?.tile
        if (pixels == null) {
            super.onDraw(canvas)
            return
        }
        // A retained tile tracks the very same transform during a pan.
        // Never setImageBitmap with the crop or re-fit a changing viewport.
        val src = pixels.source
        destination.set(left + drawWidth * src.left / pixels.sourceWidth,
            top + drawHeight * src.top / pixels.sourceHeight,
            left + drawWidth * src.right / pixels.sourceWidth,
            top + drawHeight * src.bottom / pixels.sourceHeight)
        val saved = canvas.save()
        try {
            canvas.clipOutRect(destination) // transparent art must not composite twice
            super.onDraw(canvas)
        } finally { canvas.restoreToCount(saved) }
        canvas.drawBitmap(pixels.bitmap, null, destination, filter)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        layoutPage()
    }

    override fun onDetachedFromWindow() {
        detail?.stop()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        layoutPage()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                scaledInGesture = false
                turnPointer = if (zoom == 1f && !scaleDetector.isInProgress) event.getPointerId(0) else -1
                turnX = event.x
                turnY = event.y
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                turnPointer = -1
                tapDownTime = -1L
            }
        }
        scaleDetector.onTouchEvent(event)
        gestures.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            val eligible = turnPointer == event.getPointerId(0)
            turnPointer = -1
            if (eligible) {
                val delta = NexusReaderPagePolicy.pageSwipe(event.x - turnX, event.y - turnY,
                    swipeThreshold, scaledInGesture || scaleDetector.isInProgress || zoom != 1f)
                if (delta != 0) {
                    tapDownTime = -1L
                    pageBy(delta)
                }
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
