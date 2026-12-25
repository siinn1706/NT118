package vn.uit.healthos.feature.climate

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaceLabelTest {

    @Test
    fun `names the district and the province`() {
        assertEquals("Thủ Đức, TP. Hồ Chí Minh", placeLabel("Thủ Đức", "Thành phố Hồ Chí Minh"))
        assertEquals("Dĩ An, Bình Dương", placeLabel(" Dĩ An ", "Bình Dương"))
    }

    @Test
    fun `does not repeat a city that is its own province`() {
        assertEquals("TP. Hồ Chí Minh", placeLabel("Thành phố Hồ Chí Minh", "Hồ Chí Minh"))
    }

    @Test
    fun `restores diacritics the phone left out`() {
        assertEquals("TP. Hồ Chí Minh", placeLabel(null, "Thanh Pho Ho Chi Minh"))
        assertEquals("TP. Hồ Chí Minh", placeLabel(null, "Ho Chi Minh City"))
        assertEquals("Đắk Lắk", placeLabel(null, "Tinh Dak Lak"))
        assertEquals("Bà Rịa - Vũng Tàu", placeLabel(null, "Ba Ria-Vung Tau"))
    }

    @Test
    fun `asks again when the geocoder fails, and gives up after the last attempt`() = runTest {
        var asked = 0
        assertEquals("Huế", retryForName { if (++asked == 3) "Huế" else null })
        assertEquals(3, asked)

        asked = 0
        assertNull(retryForName(attempts = 4) { asked++; null })
        assertEquals(4, asked)
    }

    @Test
    fun `uses whichever part is known`() {
        assertEquals("Lâm Đồng", placeLabel(null, "Lâm Đồng"))
        assertEquals("Đà Lạt", placeLabel("Đà Lạt", " "))
        assertNull(placeLabel(null, null))
    }
}
