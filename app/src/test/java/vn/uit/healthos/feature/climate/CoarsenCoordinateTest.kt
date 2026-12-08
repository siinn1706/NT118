package vn.uit.healthos.feature.climate

import org.junit.Assert.assertEquals
import org.junit.Test

class CoarsenCoordinateTest {

    @Test
    fun `coordinates sent to the weather service keep two decimals`() {
        assertEquals(10.87, coarsenCoordinate(10.870345), 0.0)
        assertEquals(106.8, coarsenCoordinate(106.803912), 0.0)
        assertEquals(10.88, coarsenCoordinate(10.875001), 0.0)
    }

    @Test
    fun `negative coordinates round to the nearest hundredth`() {
        assertEquals(-33.87, coarsenCoordinate(-33.868820), 0.0)
        assertEquals(-151.21, coarsenCoordinate(-151.209296), 0.0)
    }
}
