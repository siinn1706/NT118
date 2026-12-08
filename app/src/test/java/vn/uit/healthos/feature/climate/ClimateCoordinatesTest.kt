package vn.uit.healthos.feature.climate

import org.junit.Assert.assertEquals
import org.junit.Test

class ClimateCoordinatesTest {

    @Test
    fun `rounds positive coordinates to two decimals`() {
        val (lat, lon) = coarsenCoordinates(10.870123, 106.803123)
        assertEquals(10.87, lat, 0.0)
        assertEquals(106.8, lon, 0.0)
    }

    @Test
    fun `rounds negative coordinates to two decimals`() {
        val (lat, lon) = coarsenCoordinates(-33.86882, -70.669265)
        assertEquals(-33.87, lat, 0.0)
        assertEquals(-70.67, lon, 0.0)
    }

    @Test
    fun `rounds half-up at midpoint boundaries`() {
        val (lat, lon) = coarsenCoordinates(10.125, -10.125)
        assertEquals(10.13, lat, 0.0)
        assertEquals(-10.13, lon, 0.0)
    }

    @Test
    fun `normalizes negative zero after rounding`() {
        val (lat, lon) = coarsenCoordinates(-0.001, -0.004)
        assertEquals(0, java.lang.Double.compare(0.0, lat))
        assertEquals(0, java.lang.Double.compare(0.0, lon))
    }

    @Test
    fun `preserves already coarse coordinates`() {
        val (lat, lon) = coarsenCoordinates(21.03, 105.85)
        assertEquals(21.03, lat, 0.0)
        assertEquals(105.85, lon, 0.0)
    }
}
