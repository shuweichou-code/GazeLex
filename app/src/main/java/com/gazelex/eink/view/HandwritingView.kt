package com.gazelex.eink.view

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View

/**
 * Pure black-on-white E-Ink handwriting scratchpad optimized for HyRead Gaze Wacom EMR stylus and touch.
 * Features:
 * - Zero anti-alias blur option for crisp monochrome ink
 * - Stylus-only palm rejection toggle (TOOL_TYPE_STYLUS) + automatic stylus eraser support (TOOL_TYPE_ERASER)
 * - 3 guide grid modes: English ruled lines, Kanji/Hanzi square grid, or blank
 * - Undo & Clear
 */
class HandwritingView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class GuideMode {
        ENGLISH_LINES,
        KANJI_GRID,
        BLANK
    }

    private data class Stroke(
        val path: Path,
        val widthPx: Float,
        val isEraser: Boolean
    )

    private val strokes = mutableListOf<Stroke>()
    private var activePath: Path? = null
    private var activeIsEraser = false
    private var lastX = 0f
    private var lastY = 0f

    var stylusOnlyMode: Boolean = false
    var guideMode: GuideMode = GuideMode.ENGLISH_LINES
        set(value) {
            field = value
            invalidate()
        }

    var strokeWidthDp: Float = 3.2f
        set(value) {
            field = value.coerceIn(1.5f, 10f)
        }

    private val density = resources.displayMetrics.density

    private val inkPaint = Paint().apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        isAntiAlias = true
    }

    private val eraserPaint = Paint().apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        isAntiAlias = false
    }

    private val guidePaint = Paint().apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        pathEffect = DashPathEffect(floatArrayOf(6f * density, 6f * density), 0f)
        isAntiAlias = false
    }

    private val solidGuidePaint = Paint().apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * density
        isAntiAlias = false
    }

    private val borderPaint = Paint().apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        isAntiAlias = false
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.WHITE)
        drawGuides(canvas)

        for (s in strokes) {
            val paint = if (s.isEraser) eraserPaint else inkPaint
            paint.strokeWidth = s.widthPx
            canvas.drawPath(s.path, paint)
        }

        // Crisp 2dp black frame
        val half = borderPaint.strokeWidth / 2f
        canvas.drawRect(half, half, width - half, height - half, borderPaint)
    }

    private fun drawGuides(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        when (guideMode) {
            GuideMode.ENGLISH_LINES -> {
                val pad = 16f * density
                val yTop = h * 0.25f
                val yMid = h * 0.50f
                val yBase = h * 0.75f
                canvas.drawLine(pad, yTop, w - pad, yTop, guidePaint)
                canvas.drawLine(pad, yMid, w - pad, yMid, guidePaint)
                canvas.drawLine(pad, yBase, w - pad, yBase, solidGuidePaint)
            }

            GuideMode.KANJI_GRID -> {
                val boxSize = (minOf(w, h) * 0.80f).coerceAtMost(240f * density)
                val count = ((w - 24f * density) / (boxSize + 12f * density)).toInt().coerceIn(1, 3)
                val totalW = count * boxSize + (count - 1) * 12f * density
                var left = (w - totalW) / 2f
                val top = (h - boxSize) / 2f
                for (i in 0 until count) {
                    val right = left + boxSize
                    val bottom = top + boxSize
                    val cx = (left + right) / 2f
                    val cy = (top + bottom) / 2f
                    canvas.drawRect(left, top, right, bottom, solidGuidePaint)
                    canvas.drawLine(cx, top, cx, bottom, guidePaint)
                    canvas.drawLine(left, cy, right, cy, guidePaint)
                    left += boxSize + 12f * density
                }
            }

            GuideMode.BLANK -> Unit
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val toolType = event.getToolType(0)
        val isStylus = toolType == MotionEvent.TOOL_TYPE_STYLUS
        val isEraserTool = toolType == MotionEvent.TOOL_TYPE_ERASER

        if (stylusOnlyMode && !isStylus && !isEraserTool) {
            return false
        }

        // Prevent parent ScrollView from stealing pen strokes
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            parent?.requestDisallowInterceptTouchEvent(true)
        } else if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            parent?.requestDisallowInterceptTouchEvent(false)
        }

        val x = event.x
        val y = event.y

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val p = Path()
                p.moveTo(x, y)
                // Draw a tiny dot so single taps (like 'i' dots or Japanese dakuten) show up cleanly
                p.lineTo(x + 0.5f, y + 0.5f)
                activePath = p
                activeIsEraser = isEraserTool
                val pxWidth = if (isEraserTool) 18f * density else strokeWidthDp * density
                strokes.add(Stroke(p, pxWidth, isEraserTool))
                lastX = x
                lastY = y
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val p = activePath ?: return true
                // Include historical points for smooth Wacom EMR curves
                for (i in 0 until event.historySize) {
                    val hx = event.getHistoricalX(i)
                    val hy = event.getHistoricalY(i)
                    p.quadTo(lastX, lastY, (lastX + hx) / 2f, (lastY + hy) / 2f)
                    lastX = hx
                    lastY = hy
                }
                p.quadTo(lastX, lastY, (lastX + x) / 2f, (lastY + y) / 2f)
                lastX = x
                lastY = y
                invalidate()
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                activePath?.lineTo(x, y)
                activePath = null
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    fun undo() {
        if (strokes.isNotEmpty()) {
            strokes.removeAt(strokes.lastIndex)
            invalidate()
        }
    }

    fun clear() {
        if (strokes.isNotEmpty()) {
            strokes.clear()
            activePath = null
            invalidate()
        }
    }

    fun hasInk(): Boolean = strokes.isNotEmpty()
}
