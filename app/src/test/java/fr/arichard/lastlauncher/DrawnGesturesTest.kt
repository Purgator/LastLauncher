package fr.arichard.lastlauncher

import fr.arichard.lastlauncher.gesture.DrawnGestures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DrawnGesturesTest {

    private val step = 12f
    private val minStroke = 40f

    /** Builds a path through [corners] (x, y pairs), sampled every 4 px like a finger. */
    private fun path(vararg corners: Float): Pair<FloatArray, FloatArray> {
        val xs = ArrayList<Float>()
        val ys = ArrayList<Float>()
        xs.add(corners[0])
        ys.add(corners[1])
        var i = 2
        while (i < corners.size) {
            val fromX = xs.last()
            val fromY = ys.last()
            val toX = corners[i]
            val toY = corners[i + 1]
            val n = (maxOf(kotlin.math.abs(toX - fromX), kotlin.math.abs(toY - fromY)) / 4f)
                .toInt().coerceAtLeast(1)
            for (k in 1..n) {
                xs.add(fromX + (toX - fromX) * k / n)
                ys.add(fromY + (toY - fromY) * k / n)
            }
            i += 2
        }
        return xs.toFloatArray() to ys.toFloatArray()
    }

    private fun code(vararg corners: Float): String {
        val (xs, ys) = path(*corners)
        return DrawnGestures.code(DrawnGestures.recognize(xs, ys, xs.size, step, minStroke))
    }

    @Test
    fun straightLinesAreSingleStrokes() {
        assertEquals("R", code(0f, 0f, 300f, 0f))
        assertEquals("L", code(300f, 0f, 0f, 0f))
        assertEquals("D", code(0f, 0f, 0f, 300f))
        assertEquals("U", code(0f, 300f, 0f, 0f))
    }

    @Test
    fun tooShortIsNothing() {
        assertEquals("", code(0f, 0f, 30f, 0f))
        assertEquals("", code(0f, 0f, 5f, 5f))
    }

    @Test
    fun cornersSplitStrokes() {
        assertEquals("DR", code(0f, 0f, 0f, 200f, 200f, 200f))
        assertEquals("RDL", code(0f, 0f, 200f, 0f, 200f, 200f, 0f, 200f))
        assertEquals("UD", code(0f, 200f, 0f, 0f, 0f, 200f))
    }

    @Test
    fun slopedStrokesKeepTheirMainDirection() {
        // 20° off the axis on both legs: still "down, then right".
        assertEquals("DR", code(0f, 0f, 70f, 200f, 270f, 130f))
    }

    @Test
    fun roundedCornerAddsNoStroke() {
        // The corner is cut through a diagonal: it must stay with the stroke it leaves.
        assertEquals("RD", code(0f, 0f, 180f, 0f, 215f, 35f, 215f, 240f))
    }

    @Test
    fun wobbleAndLiftHookAreDropped() {
        // A 20 px bump in the middle of a stroke, and a 25 px hook at the end.
        assertEquals("R", code(0f, 0f, 150f, 0f, 150f, 20f, 300f, 20f))
        assertEquals("DR", code(0f, 0f, 0f, 200f, 200f, 200f, 200f, 175f))
    }

    @Test
    fun strokeStartIndexPointsAtTheCorner() {
        val (xs, ys) = path(0f, 0f, 0f, 200f, 200f, 200f)
        val strokes = DrawnGestures.recognize(xs, ys, xs.size, step, minStroke)
        assertEquals(2, strokes.size)
        assertEquals(0, strokes[0].startIndex)
        // The second stroke starts where the path turned (y reached 200), give or take a hop.
        val start = strokes[1].startIndex
        assertTrue("start $start", ys[start] > 170f && xs[start] < 30f)
        assertTrue(strokes[0].length > 150f && strokes[1].length > 150f)
    }

    @Test
    fun arrowsAndValidity() {
        assertEquals("↓ →", DrawnGestures.arrows("DR"))
        assertEquals("↑ ← ↓ →", DrawnGestures.arrows("ULDR"))
        assertTrue(DrawnGestures.isValid("DR"))
        assertFalse(DrawnGestures.isValid(""))
        assertFalse(DrawnGestures.isValid("DD"))
        assertFalse(DrawnGestures.isValid("DX"))
        assertFalse(DrawnGestures.isValid("UDUDUDU"))
    }

    @Test
    fun prefixMatching() {
        val codes = listOf("DR", "RDL")
        assertTrue(DrawnGestures.hasPrefix(codes, "D"))
        assertTrue(DrawnGestures.hasPrefix(codes, "RD"))
        assertTrue(DrawnGestures.hasPrefix(codes, "RDL"))
        assertFalse(DrawnGestures.hasPrefix(codes, "RDLU"))
        assertFalse(DrawnGestures.hasPrefix(codes, "L"))
        assertFalse(DrawnGestures.hasPrefix(codes, ""))
    }

    @Test
    fun storageRoundTripsAndKeepsOrder() {
        val gestures = linkedMapOf(
            "DR" to "open_app:com.app/.Main",
            "U" to "flashlight",
            "RDL" to "app_drawer:2",
        )
        val decoded = DrawnGestures.decode(DrawnGestures.encode(gestures))
        assertEquals(gestures, decoded)
        assertEquals(listOf("DR", "U", "RDL"), decoded.keys.toList())
    }

    @Test
    fun decodeSkipsGarbage() {
        assertTrue(DrawnGestures.decode(null).isEmpty())
        assertTrue(DrawnGestures.decode("").isEmpty())
        val decoded = DrawnGestures.decode("nonsense\nXX=lock\n=lock\nLR=lock")
        assertEquals(mapOf("LR" to "lock"), decoded)
    }

    @Test
    fun drawerSideFollowsTheHalfWithMostDrawnLength() {
        val midX = 500f

        // Entirely on one side.
        val (lxs, lys) = path(100f, 100f, 100f, 400f, 300f, 400f)
        assertEquals(-1, DrawnGestures.drawerSide(lxs, lys, lxs.size, midX))
        val (rxs, rys) = path(900f, 100f, 900f, 400f, 700f, 400f)
        assertEquals(1, DrawnGestures.drawerSide(rxs, rys, rxs.size, midX))

        // Crosses the midline: 300 px on the left, 100 px on the right → left even though it ended right.
        val (c1x, c1y) = path(200f, 200f, 600f, 200f)
        assertEquals(-1, DrawnGestures.drawerSide(c1x, c1y, c1x.size, midX))

        // Crosses the midline: 100 px on the left, 300 px on the right → right.
        val (c2x, c2y) = path(400f, 200f, 800f, 200f)
        assertEquals(1, DrawnGestures.drawerSide(c2x, c2y, c2x.size, midX))

        // Sparse fast stroke on the right (500..950 = 450 px) outweighs dense left points (100..150 + 150..500 = 400 px).
        val sparseX = floatArrayOf(100f, 110f, 120f, 130f, 140f, 150f, 500f, 950f)
        val sparseY = floatArrayOf(100f, 100f, 100f, 100f, 100f, 100f, 100f, 100f)
        assertEquals(1, DrawnGestures.drawerSide(sparseX, sparseY, sparseX.size, midX))

        // Empty and single-point fallbacks.
        assertEquals(-1, DrawnGestures.drawerSide(FloatArray(0), FloatArray(0), 0, midX))
        assertEquals(-1, DrawnGestures.drawerSide(floatArrayOf(200f), floatArrayOf(0f), 1, midX))
        assertEquals(1, DrawnGestures.drawerSide(floatArrayOf(800f), floatArrayOf(0f), 1, midX))

        // Exact tie (500 px on each side) follows the last point.
        assertEquals(
            1,
            DrawnGestures.drawerSide(
                floatArrayOf(200f, 200f, 500f, 800f, 800f),
                floatArrayOf(0f, 200f, 200f, 200f, 400f),
                5,
                midX,
            ),
        )
        assertEquals(
            -1,
            DrawnGestures.drawerSide(
                floatArrayOf(800f, 800f, 500f, 200f, 200f),
                floatArrayOf(0f, 200f, 200f, 200f, 400f),
                5,
                midX,
            ),
        )
    }

    @Test
    fun idealPathIsOneUnitPerStroke() {
        assertEquals(listOf(0f, 0f, 0f, 1f, 1f, 1f), DrawnGestures.idealPath("DR").toList())
        // A stroke doubling back is nudged sideways: one extra point.
        val back = DrawnGestures.idealPath("RL")
        assertEquals(8, back.size)
        assertTrue(back[7] > 0f)
        assertEquals(0f, back[6], 1e-6f)
    }
}
