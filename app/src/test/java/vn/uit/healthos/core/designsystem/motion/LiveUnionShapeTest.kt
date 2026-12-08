package vn.uit.healthos.core.designsystem.motion

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class LiveUnionShapeTest {

    @Test
    fun `the snapshot follows the bounds and blend at the time it is taken`() {
        var bar = Rect(0f, 0f, 300f, 60f)
        var drop = Rect(10f, 4f, 62f, 56f)
        var blend = 24f
        val shape = LiveUnionShape({ bar }, { drop }, { blend })

        val before = shape.current()
        assertEquals(UnionShape(Rect(0f, 0f, 300f, 60f), Rect(10f, 4f, 62f, 56f), 24f), before)

        bar = Rect(0f, 0f, 120f, 60f)
        drop = Rect(130f, 4f, 182f, 56f)
        blend = 8f
        val after = shape.current()
        assertEquals(UnionShape(Rect(0f, 0f, 120f, 60f), Rect(130f, 4f, 182f, 56f), 8f), after)
        // The backdrop's outline cache is keyed on equality, so a moved union must not compare equal to the old one.
        assertNotEquals(before, after)
    }

    @Test
    fun `an unchanged morph gives equal snapshots, so the cached outline is reused`() {
        val shape = LiveUnionShape({ Rect(0f, 0f, 72f, 60f) }, { Rect(10f, 4f, 62f, 56f) }, { 0f })
        assertEquals(shape.current(), shape.current())
    }

    @Test
    fun `morph neck radius is zero at rest, peaks early, and shrinks to zero by completion`() {
        val maxRadius = 28f
        assertEquals(0f, morphNeckRadiusPx(-0.1f, maxRadius), 0f)
        assertEquals(0f, morphNeckRadiusPx(0f, maxRadius), 0f)
        assertEquals(maxRadius, morphNeckRadiusPx(0.12f, maxRadius), 1e-4f)

        val r20 = morphNeckRadiusPx(0.20f, maxRadius)
        val r50 = morphNeckRadiusPx(0.50f, maxRadius)
        val r80 = morphNeckRadiusPx(0.80f, maxRadius)
        assertEquals(true, r20 > r50 && r50 > r80 && r80 > 0f)

        assertEquals(0f, morphNeckRadiusPx(0.95f, maxRadius), 0f)
        assertEquals(0f, morphNeckRadiusPx(1f, maxRadius), 0f)
        assertEquals(0f, morphNeckRadiusPx(1.03f, maxRadius), 0f)
        assertEquals(0f, morphNeckRadiusPx(0.3f, 0f), 0f)
    }

    @Test
    fun `morph neck radius stays zero across the entire morph when reduced motion is enabled`() {
        for (p in listOf(0f, 0.12f, 0.25f, 0.5f, 0.8f, 1f)) {
            assertEquals("neck at $p", 0f, morphNeckRadiusPx(p, 28f, reducedMotion = true), 0f)
        }
    }
}
