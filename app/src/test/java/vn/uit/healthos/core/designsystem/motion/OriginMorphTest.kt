package vn.uit.healthos.core.designsystem.motion

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Geometry of platters, menus and dialogs that grow out of their trigger. */
class OriginMorphTest {

    private val screen = Rect(0f, 0f, 400f, 800f)
    private val menu = Size(200f, 120f)

    @Test
    fun `platter sits on the trigger at the start and in place at the end`() {
        val origin = Rect(300f, 40f, 348f, 88f)
        val target = Rect(100f, 300f, 300f, 500f)
        assertOffset(origin.center - target.center, originMorphOffset(origin, target, 0f))
        assertOffset(Offset.Zero, originMorphOffset(origin, target, 1f))
    }

    @Test
    fun `platter leaves the trigger vertically first along the J curve`() {
        val origin = Rect(300f, 40f, 348f, 88f)
        val target = Rect(100f, 300f, 300f, 500f)
        val early = originMorphOffset(origin, target, 0.1f) + target.center
        val dx = kotlin.math.abs(early.x - origin.center.x)
        val dy = kotlin.math.abs(early.y - origin.center.y)
        assertTrue("moves more vertically than sideways early on ($dx, $dy)", dy > dx)
    }

    @Test
    fun `platter overshoots past its place when the spring overshoots`() {
        val origin = Rect(300f, 40f, 348f, 88f)
        val target = Rect(100f, 300f, 300f, 500f)
        val past = originMorphOffset(origin, target, 1.025f)
        // The trigger is to the end of the target, so overshooting carries the platter further towards the start.
        assertTrue("goes beyond the target, away from the trigger", past.x < 0f)
    }

    @Test
    fun `platter scale runs from the closed scale to one and never shrinks below it`() {
        assertEquals(GlassMorphController.ClosedPlatterScale, morphPlatterScale(0f), 1e-6f)
        assertEquals(GlassMorphController.ClosedPlatterScale, morphPlatterScale(-0.1f), 1e-6f)
        assertEquals(1f, morphPlatterScale(1f), 1e-6f)
        assertTrue(morphPlatterScale(1.02f) > 1f)
    }

    @Test
    fun `morph platter rect starts centered inside trigger and settles on target`() {
        val origin = Rect(300f, 40f, 348f, 88f)
        val target = Rect(100f, 300f, 300f, 500f)

        val start = morphPlatterRect(origin, target, 0f)
        assertOffset(origin.center, start.center)
        assertEquals(target.width * GlassMorphController.ClosedPlatterScale, start.width, 1e-3f)
        assertEquals(target.height * GlassMorphController.ClosedPlatterScale, start.height, 1e-3f)

        val end = morphPlatterRect(origin, target, 1f)
        assertOffset(target.center, end.center)
        assertEquals(target.width, end.width, 1e-3f)
        assertEquals(target.height, end.height, 1e-3f)
    }

    @Test
    fun `labels only show once the glass is dense`() {
        assertEquals(0f, morphContentAlpha(0f), 0f)
        assertEquals(0f, morphContentAlpha(0.5f), 0f)
        assertEquals(0.5f, morphContentAlpha(0.75f), 1e-6f)
        assertEquals(1f, morphContentAlpha(1f), 0f)
        assertEquals(1f, morphContentAlpha(1.03f), 0f)
    }

    @Test
    fun `menu of a button at the top end opens below it, aligned to its end edge`() {
        val anchor = Rect(340f, 40f, 388f, 88f)
        val topLeft = placeBesideAnchor(anchor, menu, screen, gap = 8f)
        assertOffset(Offset(188f, 96f), topLeft)
    }

    @Test
    fun `menu of a button at the start opens aligned to its start edge`() {
        val anchor = Rect(16f, 40f, 64f, 88f)
        val topLeft = placeBesideAnchor(anchor, menu, screen, gap = 8f)
        assertOffset(Offset(16f, 96f), topLeft)
    }

    @Test
    fun `menu opens above a button near the bottom`() {
        val anchor = Rect(340f, 740f, 388f, 788f)
        val topLeft = placeBesideAnchor(anchor, menu, screen, gap = 8f)
        assertOffset(Offset(188f, 612f), topLeft)
    }

    @Test
    fun `menu stays inside the screen when it would spill over the start edge`() {
        val wide = Size(380f, 120f)
        val anchor = Rect(300f, 40f, 348f, 88f)
        val topLeft = placeBesideAnchor(anchor, wide, screen, gap = 8f)
        assertEquals(0f, topLeft.x, 1e-3f)
    }

    @Test
    fun `tall menu that fits on neither side takes the roomier side and stays on screen`() {
        val tall = Size(200f, 500f)
        val anchor = Rect(340f, 300f, 388f, 348f)
        val topLeft = placeBesideAnchor(anchor, tall, screen, gap = 8f)
        // More room below (452) than above (300): opens below, pushed up so it ends at the bottom edge.
        assertEquals(300f, topLeft.y, 1e-3f)
        assertTrue(topLeft.y + tall.height <= screen.bottom)
    }

    @Test
    fun `menu taller than the screen is pinned to the top`() {
        val huge = Size(200f, 900f)
        val anchor = Rect(340f, 300f, 388f, 348f)
        val topLeft = placeBesideAnchor(anchor, huge, screen, gap = 8f)
        assertEquals(screen.top, topLeft.y, 0f)
    }

    private fun assertOffset(expected: Offset, actual: Offset) {
        assertEquals("x", expected.x, actual.x, 1e-3f)
        assertEquals("y", expected.y, actual.y, 1e-3f)
    }
}
