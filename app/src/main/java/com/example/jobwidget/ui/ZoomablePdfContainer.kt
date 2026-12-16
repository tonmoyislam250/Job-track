package com.example.jobwidget.ui

import android.animation.ValueAnimator
import android.content.Context
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Wraps a scrollable PDF RecyclerView to support pinch-to-zoom, double-tap zoom,
 * and 2D panning across stacked pages while preserving normal vertical scrolling at 1x.
 */
class ZoomablePdfContainer @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private var activeScale = 1f
    private var panX = 0f
    private var panY = 0f

    private val minScale = 1f
    private val maxScale = 4.5f
    private val doubleTapScale = 2.5f
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private var downX = 0f
    private var downY = 0f
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var isDragging = false
    private var zoomAnimator: ValueAnimator? = null

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val factor = detector.scaleFactor
                if (!factor.isFinite() || factor <= 0f) return false

                val newScale = (activeScale * factor).coerceIn(minScale, maxScale)
                val ratio = newScale / activeScale
                if (abs(ratio - 1f) > 0.0005f) {
                    val fx = detector.focusX
                    val fy = detector.focusY
                    panX = fx - (fx - panX) * ratio
                    panY = fy - (fy - panY) * ratio
                    activeScale = newScale
                    clampPan()
                    applyTransform()
                }
                return true
            }
        }
    )

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                val targetScale = if (activeScale > 1.08f) 1f else doubleTapScale
                animateZoomTo(targetScale, e.x, e.y)
                return true
            }
        }
    )

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(ev)
        gestureDetector.onTouchEvent(ev)

        if (ev.pointerCount >= 2 || scaleDetector.isInProgress) {
            isDragging = true
            updateFocalPoint(ev)
            return true
        }

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                lastTouchX = ev.x
                lastTouchY = ev.y
                isDragging = false
            }

            MotionEvent.ACTION_MOVE -> {
                if (activeScale > 1.02f) {
                    val dx = abs(ev.x - downX)
                    val dy = abs(ev.y - downY)
                    if (dx > touchSlop || dy > touchSlop) {
                        isDragging = true
                        lastTouchX = ev.x
                        lastTouchY = ev.y
                        return true
                    }
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isDragging = false
            }
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val wasScaling = scaleDetector.isInProgress
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                zoomAnimator?.cancel()
                lastTouchX = event.x
                lastTouchY = event.y
                isDragging = true
                parent?.requestDisallowInterceptTouchEvent(activeScale > 1.02f || event.pointerCount >= 2)
            }

            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> {
                updateFocalPoint(event)
                parent?.requestDisallowInterceptTouchEvent(true)
            }

            MotionEvent.ACTION_MOVE -> {
                val (cx, cy) = averagePointerCoords(event)
                if (!wasScaling && !scaleDetector.isInProgress && (activeScale > 1.02f || event.pointerCount >= 2)) {
                    val dx = cx - lastTouchX
                    val dy = cy - lastTouchY
                    panBy(dx, dy)
                }
                lastTouchX = cx
                lastTouchY = cy
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isDragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                if (activeScale < 1.02f) {
                    activeScale = 1f
                    panX = 0f
                    panY = 0f
                    applyTransform()
                }
            }
        }
        return true
    }

    private fun panBy(dx: Float, dy: Float) {
        if (activeScale <= 1.02f) return
        val content = getChildAt(0) ?: return

        panX += dx

        val prevPanY = panY
        val desiredPanY = panY + dy
        val minY = height * (1f - activeScale)
        panY = desiredPanY.coerceIn(minY, 0f)
        val consumedY = panY - prevPanY
        val overflowY = dy - consumedY

        clampPan()
        applyTransform()

        if (abs(overflowY) > 0.5f && content is RecyclerView) {
            content.scrollBy(0, (-overflowY / activeScale).roundToInt())
        }
    }

    private fun animateZoomTo(targetScale: Float, focusX: Float, focusY: Float) {
        zoomAnimator?.cancel()
        val startScale = activeScale
        val startPanX = panX
        val startPanY = panY

        val targetRatio = targetScale / startScale
        val rawEndPanX = if (targetScale <= 1.01f) 0f else focusX - (focusX - startPanX) * targetRatio
        val rawEndPanY = if (targetScale <= 1.01f) 0f else focusY - (focusY - startPanY) * targetRatio

        val minX = width * (1f - targetScale)
        val minY = height * (1f - targetScale)
        val endPanX = rawEndPanX.coerceIn(minX, 0f)
        val endPanY = rawEndPanY.coerceIn(minY, 0f)

        zoomAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 200L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val t = anim.animatedValue as Float
                activeScale = startScale + (targetScale - startScale) * t
                panX = startPanX + (endPanX - startPanX) * t
                panY = startPanY + (endPanY - startPanY) * t
                clampPan()
                applyTransform()
            }
            start()
        }
    }

    private fun updateFocalPoint(ev: MotionEvent) {
        val (cx, cy) = averagePointerCoords(ev)
        lastTouchX = cx
        lastTouchY = cy
    }

    private fun averagePointerCoords(ev: MotionEvent): Pair<Float, Float> {
        val actionIndex = if (ev.actionMasked == MotionEvent.ACTION_POINTER_UP) ev.actionIndex else -1
        var sumX = 0f
        var sumY = 0f
        var count = 0
        for (i in 0 until ev.pointerCount) {
            if (i == actionIndex) continue
            sumX += ev.getX(i)
            sumY += ev.getY(i)
            count++
        }
        return if (count > 0) (sumX / count) to (sumY / count) else ev.x to ev.y
    }

    private fun clampPan() {
        val minX = width * (1f - activeScale)
        val minY = height * (1f - activeScale)
        panX = panX.coerceIn(minX.coerceAtMost(0f), 0f)
        panY = panY.coerceIn(minY.coerceAtMost(0f), 0f)
    }

    private fun applyTransform() {
        val child = getChildAt(0) ?: return
        child.pivotX = 0f
        child.pivotY = 0f
        child.scaleX = activeScale
        child.scaleY = activeScale
        child.translationX = panX
        child.translationY = panY
    }
}
