package vn.uit.healthos.core.designsystem.motion

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolbarSplitTest {

    // A two-slot group: 2 px padding around two 44 px slots, 48 px tall.
    private val group = Rect(0f, 0f, 92f, 48f)
    private val first = Rect(2f, 2f, 46f, 46f)
    private val second = Rect(46f, 2f, 90f, 46f)
    private val travel = 10f

    @Test
    fun `merged bodies cover exactly the group`() {
        val bodies = requireNotNull(toolbarSplitBodies(group, first, travel, 0f))
        assertEquals(group, bodies.body)
        assertEquals(Rect(0f, 0f, 48f, 48f), bodies.slot)
    }

    @Test
    fun `split start slot leaves the group outwards with a gap`() {
        val bodies = requireNotNull(toolbarSplitBodies(group, first, travel, 1f))
        assertEquals(first.translate(-travel, 0f), bodies.slot)
        assertEquals(Rect(44f, 0f, 92f, 48f), bodies.body)
        assertTrue(rectGap(bodies.body, bodies.slot) > 0f)
    }

    @Test
    fun `split end slot leaves towards the end`() {
        val bodies = requireNotNull(toolbarSplitBodies(group, second, travel, 1f))
        assertEquals(second.translate(travel, 0f), bodies.slot)
        assertEquals(Rect(0f, 0f, 48f, 48f), bodies.body)
        assertTrue(rectGap(bodies.body, bodies.slot) > 0f)
    }

    @Test
    fun `the split body stays a capsule around the remaining slot`() {
        val bodies = requireNotNull(toolbarSplitBodies(group, first, travel, 1f))
        assertTrue(bodies.body.contains(second.center))
        assertTrue(bodies.body.width >= bodies.body.height)
    }

    @Test
    fun `a lone slot or a middle slot cannot split`() {
        assertNull(toolbarSplitBodies(Rect(0f, 0f, 48f, 48f), Rect(2f, 2f, 46f, 46f), travel, 1f))
        val wide = Rect(0f, 0f, 136f, 48f)
        assertNull(toolbarSplitBodies(wide, Rect(46f, 2f, 90f, 46f), travel, 1f))
        assertNotNull(toolbarSplitBodies(wide, Rect(90f, 2f, 134f, 46f), travel, 1f))
    }

    @Test
    fun `the icon shift follows the split slot and is zero when merged`() {
        assertEquals(0f, requireNotNull(toolbarSplitBodies(group, first, travel, 0f)).slotShift(first), 0.001f)
        assertEquals(-travel, requireNotNull(toolbarSplitBodies(group, first, travel, 1f)).slotShift(first), 0.001f)
        assertEquals(travel, requireNotNull(toolbarSplitBodies(group, second, travel, 1f)).slotShift(second), 0.001f)
    }

    @Test
    fun `the neck exists mid split and is gone at both ends`() {
        val max = 28f
        assertEquals(0f, toolbarSplitBlend(0f, max), 0.001f)
        assertEquals(0f, toolbarSplitBlend(1f, max), 0.001f)
        assertEquals(max, toolbarSplitBlend(0.5f, max), 0.001f)
        val mid = requireNotNull(toolbarSplitBodies(group, first, travel, 0.5f))
        assertTrue(sdfNeckHalfWidth(mid.slot, mid.body, toolbarSplitBlend(0.5f, max)) > 0f)
        val split = requireNotNull(toolbarSplitBodies(group, first, travel, 1f))
        assertEquals(0f, sdfNeckHalfWidth(split.slot, split.body, toolbarSplitBlend(1f, max)), 0f)
    }
}
