package vn.uit.healthos.feature.onboarding

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BloodTypeTest {

    @Test
    fun onlyTheEightServerGroupsAreSent() {
        assertEquals("AB+", normalizedBloodType(" ab+ "))
        assertEquals("O-", normalizedBloodType("o-"))
        assertNull(normalizedBloodType(""))
        assertNull(normalizedBloodType("AB"))
        assertNull(normalizedBloodType("O"))
        assertNull(normalizedBloodType("<I>O+</I>"))
        assertEquals(8, BLOOD_TYPES.size)
    }

    @Test
    fun `un-picking the stored group clears it and an untouched blank leaves the server alone`() {
        assertEquals("A+", bloodTypeToSend(" a+ ", serverBloodType = null))
        assertEquals("", bloodTypeToSend("", serverBloodType = "O+"))
        assertNull(bloodTypeToSend("", serverBloodType = null))
    }
}
