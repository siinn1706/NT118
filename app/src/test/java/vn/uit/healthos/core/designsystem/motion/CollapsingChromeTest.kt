package vn.uit.healthos.core.designsystem.motion

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CollapsingChromeTest {

    private fun hysteresis() = ScrollCollapseHysteresis(collapseAfterPx = 100f, expandAfterPx = 60f)

    @Test
    fun `small scrolls towards the end do not collapse`() {
        val h = hysteresis()
        repeat(9) { assertFalse(h.onScroll(consumedY = -10f, unconsumedY = 0f)) }
        assertTrue(h.onScroll(consumedY = -10f, unconsumedY = 0f))
    }

    @Test
    fun `jitter back and forth never flips the state`() {
        val h = hysteresis()
        repeat(50) {
            assertFalse(h.onScroll(-40f, 0f))
            assertFalse(h.onScroll(30f, 0f))
        }
        h.onScroll(-120f, 0f)
        repeat(50) {
            assertTrue(h.onScroll(40f, 0f))
            assertTrue(h.onScroll(-30f, 0f))
        }
    }

    @Test
    fun `scrolling back towards the start expands after its own threshold`() {
        val h = hysteresis()
        h.onScroll(-150f, 0f)
        assertTrue(h.collapsed)
        assertTrue(h.onScroll(30f, 0f))
        assertFalse(h.onScroll(30f, 0f))
    }

    @Test
    fun `a reversal restarts the count`() {
        val h = hysteresis()
        h.onScroll(-90f, 0f)
        h.onScroll(5f, 0f)
        assertFalse(h.onScroll(-90f, 0f))
        assertTrue(h.onScroll(-10f, 0f))
    }

    @Test
    fun `pulling down at the top expands at once`() {
        val h = hysteresis()
        h.onScroll(-200f, 0f)
        assertTrue(h.collapsed)
        assertFalse(h.onScroll(consumedY = 0f, unconsumedY = 2f))
    }

    @Test
    fun `leftover at the bottom edge and zero steps change nothing`() {
        val h = hysteresis()
        h.onScroll(-200f, 0f)
        assertTrue(h.onScroll(consumedY = 0f, unconsumedY = -50f))
        assertTrue(h.onScroll(0f, 0f))
    }

    @Test
    fun `reset expands and forgets travel`() {
        val h = hysteresis()
        h.onScroll(-90f, 0f)
        h.reset()
        assertFalse(h.collapsed)
        assertFalse(h.onScroll(-90f, 0f))
    }

    @Test
    fun `chrome state only reports threshold crossings`() {
        val state = ChromeCollapseState(collapseAfterPx = 100f, expandAfterPx = 60f)
        val connection = state.nestedScrollConnection
        val source = NestedScrollSource.UserInput
        connection.onPostScroll(Offset(0f, -120f), Offset.Zero, source)
        assertTrue(state.collapsed)
        state.expand()
        assertFalse(state.collapsed)
        state.enabled = false
        connection.onPostScroll(Offset(0f, -500f), Offset.Zero, source)
        assertFalse(state.collapsed)
    }

    @Test
    fun `expanded bodies are the full bar and the selected slot`() {
        val bodies = collapsingBarBodies(400f, 64f, 4f, count = 5, selected = 2, isLtr = true, collapsedWidth = 72f, barT = 0f, dropT = 0f)
        assertEquals(Rect(0f, 0f, 400f, 64f), bodies.bar)
        assertRect(Rect(4f + 2 * 78.4f, 4f, 4f + 3 * 78.4f, 60f), bodies.drop)
    }

    @Test
    fun `collapsed bodies meet in the capsule at the start edge`() {
        val ltr = collapsingBarBodies(400f, 64f, 4f, 5, 4, isLtr = true, collapsedWidth = 72f, barT = 1f, dropT = 1f)
        assertRect(Rect(0f, 0f, 72f, 64f), ltr.bar)
        assertRect(ltr.bar, ltr.drop)
        val rtl = collapsingBarBodies(400f, 64f, 4f, 5, 4, isLtr = false, collapsedWidth = 72f, barT = 1f, dropT = 1f)
        assertRect(Rect(328f, 0f, 400f, 64f), rtl.bar)
        assertRect(rtl.bar, rtl.drop)
    }

    @Test
    fun `rtl puts the first slot at the right`() {
        val bodies = collapsingBarBodies(400f, 64f, 4f, 5, 0, isLtr = false, collapsedWidth = 72f, barT = 0f, dropT = 0f)
        assertRect(Rect(396f - 78.4f, 4f, 396f, 60f), bodies.drop)
    }

    @Test
    fun `a drop lagging behind the shrinking bar pokes out of it`() {
        // The bar spring runs ahead of the drop spring while collapsing: the last tab's drop leaves the body.
        val bodies = collapsingBarBodies(400f, 64f, 4f, 5, 4, isLtr = true, collapsedWidth = 72f, barT = 0.8f, dropT = 0.7f)
        assertTrue(bodies.drop.right > bodies.bar.right)
        assertTrue(rectGap(bodies.bar, bodies.drop) == 0f)
    }

    @Test
    fun `overshoot never produces an inverted rect`() {
        val bodies = collapsingBarBodies(400f, 64f, 4f, 5, 4, isLtr = true, collapsedWidth = 72f, barT = 6f, dropT = 1.05f)
        assertTrue(bodies.bar.width >= 0f)
        assertTrue(bodies.drop.width >= 0f)
    }

    @Test
    fun `blend is zero at rest and largest halfway`() {
        assertEquals(0f, collapsingBarBlend(0f, 0f, 28f), 0f)
        assertEquals(0f, collapsingBarBlend(1f, 1f, 28f), 0f)
        assertEquals(0f, collapsingBarBlend(1.05f, 1.02f, 28f), 0f)
        assertEquals(28f, collapsingBarBlend(0.5f, 0.5f, 28f), 0.0001f)
        assertTrue(collapsingBarBlend(0.2f, 0.1f, 28f) < collapsingBarBlend(0.4f, 0.3f, 28f))
    }

    private fun assertRect(expected: Rect, actual: Rect) {
        assertEquals(expected.left, actual.left, 0.01f)
        assertEquals(expected.top, actual.top, 0.01f)
        assertEquals(expected.right, actual.right, 0.01f)
        assertEquals(expected.bottom, actual.bottom, 0.01f)
    }
}
