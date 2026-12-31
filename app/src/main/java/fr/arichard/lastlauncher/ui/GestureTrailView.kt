package fr.arichard.lastlauncher.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.core.graphics.ColorUtils
import fr.arichard.lastlauncher.gesture.DrawnGestures
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Records the finger of a hand-drawn gesture and paints its trail: the whole path
 * stays on screen as a faint line, and the stroke being drawn right now — from the
 * last corner to the finger — is lit in the accent color, so the eye can follow the
 * shape as it builds. A caption pill names what the shape will do.
 *
 * Two uses. On the home screen it is a passive overlay fed by MainActivity
 * ([begin] / [add] / [show] / [finish]). In the settings recorder it is
 * [interactive]: it tracks touches itself, reports through [onProgress], and
 * [showIdeal] replaces the raw drawing with the clean shape it was read as.
 *
 * Battery: it only ever redraws from a touch move; the one animation is the
 * release fade.
 */
class GestureTrailView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val density = resources.displayMetrics.density
    private var xs = FloatArray(256)
    private var ys = FloatArray(256)
    private var count = 0
    private var headStart = 0
    private var caption: String? = null
    private var captionMatched = false
    private var allBright = false
    private var ideal: FloatArray? = null

    /** Whether the trail is currently painted (points are recorded either way). */
    var isShowing = false
        private set

    /** Settings recorder mode: the view records its own touches. */
    var interactive = false

    /** Recorder callback: the strokes so far, and whether the finger just lifted. */
    var onProgress: ((strokes: List<DrawnGestures.Stroke>, finished: Boolean) -> Unit)? = null

    private val path = Path()
    private val headPath = Path()
    private val pill = RectF()
    private val trailPaint = strokePaint(4f)
    private val glowPaint = strokePaint(15f)
    private val headPaint = strokePaint(6.5f)
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE0101418.toInt() }
    private val pillEdgePaint = strokePaint(1.5f)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        textSize = android.util.TypedValue.applyDimension(
            android.util.TypedValue.COMPLEX_UNIT_SP, 16f, resources.displayMetrics,
        )
        typeface = Typeface.MONOSPACE
        textAlign = Paint.Align.CENTER
    }

    init {
        isFocusable = false
        setColor(0xFF00E5FF.toInt())
    }

    private fun strokePaint(widthDp: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = widthDp * resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    fun setColor(color: Int) {
        trailPaint.color = ColorUtils.setAlphaComponent(color, 0x70)
        glowPaint.color = ColorUtils.setAlphaComponent(color, 0x38)
        headPaint.color = color
        dotPaint.color = color
        pillEdgePaint.color = color
    }

    /** Starts recording a new path at ([x], [y]); nothing is painted until [show]. */
    fun begin(x: Float, y: Float) {
        animate().cancel()
        alpha = 1f
        count = 0
        headStart = 0
        caption = null
        allBright = false
        ideal = null
        isShowing = false
        add(x, y)
        invalidate()
    }

    fun add(x: Float, y: Float) {
        if (count >= MAX_POINTS) return
        if (count > 0 && hypot(x - xs[count - 1], y - ys[count - 1]) < MIN_GAP_PX) return
        if (count == xs.size) {
            xs = xs.copyOf(count * 2)
            ys = ys.copyOf(count * 2)
        }
        xs[count] = x
        ys[count] = y
        count++
        if (isShowing) invalidate()
    }

    /** The strokes read from what has been recorded so far. */
    fun recognize(): List<DrawnGestures.Stroke> =
        DrawnGestures.recognize(xs, ys, count, STEP_DP * density, MIN_STROKE_DP * density)

    /** Which side (-1 left, 1 right) holds the most drawn path length. */
    fun drawerSide(): Int = DrawnGestures.drawerSide(xs, ys, count, width / 2f)

    /**
     * Paints the trail, lit from recorded point [headStart] to the finger, with an
     * optional [caption] (accent-edged when [matched] — releasing now runs it).
     */
    fun show(headStart: Int, caption: String?, matched: Boolean) {
        this.headStart = headStart.coerceIn(0, max(0, count - 1))
        this.caption = caption
        captionMatched = matched
        isShowing = true
        invalidate()
    }

    /** Stops painting but keeps recording (the path stopped looking like a gesture). */
    fun hide() {
        if (!isShowing) return
        isShowing = false
        invalidate()
    }

    /** The finger lifted: a recognized shape flashes fully lit, then the trail fades. */
    fun finish(success: Boolean, animate: Boolean) {
        if (!isShowing) {
            clear()
            return
        }
        allBright = success
        if (!success) caption = null
        invalidate()
        if (!animate) {
            clear()
            return
        }
        animate().alpha(0f).setStartDelay(if (success) 90L else 0L)
            .setDuration(if (success) 260L else 160L)
            .withEndAction {
                clear()
                alpha = 1f
            }
            .start()
    }

    fun clear() {
        count = 0
        caption = null
        isShowing = false
        allBright = false
        ideal = null
        invalidate()
    }

    /** Recorder: replaces the raw drawing with the clean shape [code] stands for. */
    fun showIdeal(code: String) {
        ideal = DrawnGestures.idealPath(code)
        isShowing = false
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        ideal?.let {
            drawIdeal(canvas, it)
            return
        }
        if (!isShowing || count < 2) return
        val head = if (allBright) 0 else headStart
        if (head > 0) {
            path.rewind()
            path.moveTo(xs[0], ys[0])
            for (i in 1..head) path.lineTo(xs[i], ys[i])
            canvas.drawPath(path, trailPaint)
        }
        headPath.rewind()
        headPath.moveTo(xs[head], ys[head])
        for (i in head + 1 until count) headPath.lineTo(xs[i], ys[i])
        canvas.drawPath(headPath, glowPaint)
        canvas.drawPath(headPath, headPaint)
        canvas.drawCircle(xs[count - 1], ys[count - 1], 7f * density, dotPaint)
        caption?.let { drawCaption(canvas, it) }
    }

    private fun drawCaption(canvas: Canvas, text: String) {
        val textWidth = textPaint.measureText(text)
        val halfWidth = min(textWidth / 2f + 16f * density, width / 2f - 8f * density)
        val halfHeight = 19f * density
        // Away from the finger: near the top, or lower down when the finger is up there.
        val cy = if (ys[count - 1] < height * 0.38f) height * 0.62f else height * 0.2f
        pill.set(width / 2f - halfWidth, cy - halfHeight, width / 2f + halfWidth, cy + halfHeight)
        canvas.drawRoundRect(pill, halfHeight, halfHeight, pillPaint)
        if (captionMatched) canvas.drawRoundRect(pill, halfHeight, halfHeight, pillEdgePaint)
        val baseline = cy - (textPaint.descent() + textPaint.ascent()) / 2f
        canvas.drawText(text, width / 2f, baseline, textPaint)
    }

    /** The clean shape, scaled to sit centered in the view, with a start dot and an arrow head. */
    private fun drawIdeal(canvas: Canvas, pts: FloatArray) {
        var minX = 0f
        var maxX = 0f
        var minY = 0f
        var maxY = 0f
        for (i in pts.indices step 2) {
            minX = min(minX, pts[i]); maxX = max(maxX, pts[i])
            minY = min(minY, pts[i + 1]); maxY = max(maxY, pts[i + 1])
        }
        val margin = 36f * density
        val unit = min(
            (width - 2 * margin) / max(1f, maxX - minX),
            (height - 2 * margin) / max(1f, maxY - minY),
        ).coerceAtMost(110f * density)
        val ox = width / 2f - (minX + maxX) / 2f * unit
        val oy = height / 2f - (minY + maxY) / 2f * unit
        headPath.rewind()
        headPath.moveTo(ox + pts[0] * unit, oy + pts[1] * unit)
        for (i in 2 until pts.size step 2) headPath.lineTo(ox + pts[i] * unit, oy + pts[i + 1] * unit)
        val n = pts.size
        val ex = ox + pts[n - 2] * unit
        val ey = oy + pts[n - 1] * unit
        val angle = atan2(pts[n - 1] - pts[n - 3], pts[n - 2] - pts[n - 4])
        val wing = 14f * density
        for (side in intArrayOf(-1, 1)) {
            val a = angle + Math.PI.toFloat() + side * 0.5f
            headPath.moveTo(ex, ey)
            headPath.lineTo(ex + cos(a) * wing, ey + sin(a) * wing)
        }
        canvas.drawPath(headPath, glowPaint)
        canvas.drawPath(headPath, headPaint)
        canvas.drawCircle(ox + pts[0] * unit, oy + pts[1] * unit, 6f * density, dotPaint)
    }

    @SuppressLint("ClickableViewAccessibility") // a drawing surface: there is no click to perform
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!interactive) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                begin(event.x, event.y)
                show(0, null, false)
                onProgress?.invoke(emptyList(), false)
            }
            MotionEvent.ACTION_MOVE -> {
                for (h in 0 until event.historySize) {
                    add(event.getHistoricalX(h), event.getHistoricalY(h))
                }
                add(event.x, event.y)
                val strokes = recognize()
                show(strokes.lastOrNull()?.startIndex ?: 0, null, false)
                onProgress?.invoke(strokes, false)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                add(event.x, event.y)
                onProgress?.invoke(recognize(), true)
            }
        }
        return true
    }

    companion object {
        /** Hop length of the recognizer, and the shortest travel that counts as a stroke. */
        const val STEP_DP = 12f
        const val MIN_STROKE_DP = 40f
        private const val MIN_GAP_PX = 2f
        private const val MAX_POINTS = 4096
    }
}
