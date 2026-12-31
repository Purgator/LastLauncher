package fr.arichard.lastlauncher.gesture

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Hand-drawn gestures: the finger traces a few straight strokes on the home screen
 * ("down then right") and the shape runs a bound action — the mouse gestures of a
 * desktop browser, for a thumb. A shape is reduced to its sequence of strokes in the
 * four directions, written as a code of `U` `D` `L` `R` letters: only the ORDER of
 * the strokes matters, never their size or where they were drawn. That is what makes
 * a sloppy drawing land on the clean shape the user meant.
 *
 * Pure logic, no Android imports — unit-tested. The view that records the finger and
 * paints the trail is [fr.arichard.lastlauncher.ui.GestureTrailView].
 */
object DrawnGestures {

    /** Longest shape that can be bound; anything longer reads as a scribble (= cancel). */
    const val MAX_STROKES = 6

    // How the hand-drawn gestures share the home screen with the classic swipes.
    const val MODE_SWIPES = "swipes" // classic swipes only
    const val MODE_DRAWN = "drawn"   // drawn gestures only (single strokes included)
    const val MODE_BOTH = "both"     // straight swipe = classic, a path that turns = drawn

    /** Near-diagonal travel (minor axis above this share of the major one) keeps the
     *  current stroke's direction instead of flickering between its two neighbours. */
    private const val DIAGONAL = 0.6f

    /**
     * One recognized stroke: its direction letter, the index of the recorded point it
     * starts at (the trail highlights from there to the finger) and its travel in px.
     */
    class Stroke(val dir: Char, val startIndex: Int, length: Float) {
        var length: Float = length
            internal set
    }

    /**
     * Reduces a recorded path to its strokes. The path is walked in hops of at least
     * [step] px; each hop votes for a direction, consecutive hops in one direction add
     * up to a stroke, and strokes shorter than [minStroke] px are noise (a wobble, a
     * rounded corner, the hook of a lifting finger) and are dropped — what they
     * separated is merged back together.
     */
    fun recognize(
        xs: FloatArray, ys: FloatArray, count: Int, step: Float, minStroke: Float,
    ): List<Stroke> {
        if (count < 2) return emptyList()
        val raw = ArrayList<Stroke>()
        var ax = xs[0]
        var ay = ys[0]
        var anchor = 0
        for (i in 1 until count) {
            val dx = xs[i] - ax
            val dy = ys[i] - ay
            if (hypot(dx, dy) < step) continue
            val adx = abs(dx)
            val ady = abs(dy)
            val horizontal = if (dx > 0) 'R' else 'L'
            val vertical = if (dy > 0) 'D' else 'U'
            var dir = if (adx >= ady) horizontal else vertical
            val last = raw.lastOrNull()
            if (last != null && min(adx, ady) > DIAGONAL * max(adx, ady) &&
                (last.dir == horizontal || last.dir == vertical)
            ) {
                dir = last.dir
            }
            val travel = if (dir == 'L' || dir == 'R') adx else ady
            if (last != null && last.dir == dir) last.length += travel
            else raw.add(Stroke(dir, anchor, travel))
            ax = xs[i]
            ay = ys[i]
            anchor = i
        }
        val out = ArrayList<Stroke>()
        for (stroke in raw) {
            if (stroke.length < minStroke) continue
            val previous = out.lastOrNull()
            if (previous != null && previous.dir == stroke.dir) previous.length += stroke.length
            else out.add(stroke)
        }
        return out
    }

    /** The shape's code: one direction letter per stroke, e.g. `DR`. */
    fun code(strokes: List<Stroke>): String = buildString { strokes.forEach { append(it.dir) } }

    /** Whether [code] is a shape that can be bound. */
    fun isValid(code: String): Boolean =
        code.length in 1..MAX_STROKES && code.all { it in "UDLR" } &&
            code.zipWithNext().none { (a, b) -> a == b }

    /** Human rendering of a code: `DR` → `↓ →`. */
    fun arrows(code: String): String = code.map {
        when (it) {
            'U' -> '↑'
            'D' -> '↓'
            'L' -> '←'
            else -> '→'
        }
    }.joinToString(" ")

    /** Whether some shape in [codes] starts with (or is) [code] — "keep drawing". */
    fun hasPrefix(codes: Collection<String>, code: String): Boolean =
        code.isNotEmpty() && codes.any { it.startsWith(code) }

    /**
     * Which side a drawer opened by the shape slides in from (-1 left, 1 right): the
     * half of the screen with the most drawn path length. Each segment is assigned by
     * its midpoint — fast, light, and close enough. Ties follow the last point.
     */
    fun drawerSide(xs: FloatArray, ys: FloatArray, count: Int, midX: Float): Int {
        if (count <= 0) return -1
        var left = 0f
        var right = 0f
        val twiceMid = midX * 2f
        for (i in 1 until count) {
            val len = hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1])
            if (xs[i - 1] + xs[i] < twiceMid) left += len else right += len
        }
        return when {
            left > right -> -1
            right > left -> 1
            else -> if (xs[count - 1] < midX) -1 else 1
        }
    }

    /** Decodes the stored list (one `CODE=binding` per line), in the order saved. */
    fun decode(raw: String?): LinkedHashMap<String, String> {
        val out = LinkedHashMap<String, String>()
        if (raw.isNullOrEmpty()) return out
        for (line in raw.split('\n')) {
            val sep = line.indexOf('=')
            if (sep <= 0) continue
            val code = line.substring(0, sep)
            if (isValid(code)) out[code] = line.substring(sep + 1)
        }
        return out
    }

    fun encode(gestures: Map<String, String>): String =
        gestures.entries.joinToString("\n") { "${it.key}=${it.value}" }

    /**
     * The clean shape a code stands for, as a polyline (x0, y0, x1, y1, …) of unit
     * strokes starting at the origin — what the recorder shows as its proposal. A
     * stroke doubling back on the previous one is nudged sideways so both stay visible.
     */
    fun idealPath(code: String): FloatArray {
        val pts = ArrayList<Float>()
        var x = 0f
        var y = 0f
        pts.add(x)
        pts.add(y)
        var previous = ' '
        for (dir in code) {
            val doublesBack = (previous == 'L' && dir == 'R') || (previous == 'R' && dir == 'L') ||
                (previous == 'U' && dir == 'D') || (previous == 'D' && dir == 'U')
            if (doublesBack) {
                if (dir == 'L' || dir == 'R') y += NUDGE else x += NUDGE
                pts.add(x)
                pts.add(y)
            }
            when (dir) {
                'U' -> y -= 1f
                'D' -> y += 1f
                'L' -> x -= 1f
                else -> x += 1f
            }
            pts.add(x)
            pts.add(y)
            previous = dir
        }
        return pts.toFloatArray()
    }

    private const val NUDGE = 0.18f
}
