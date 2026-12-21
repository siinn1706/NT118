package vn.uit.healthos.feature.meds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MedPlanUpdateBodyTest {

    private val editing = MedPlanFormState(
        name = " Panadol ",
        strength = "500mg",
        doseTimes = listOf("08:00", "20:00"),
        endDate = "",
        notes = "",
        editingPlanId = "plan-1",
        originalDoseTimes = listOf("08:00", "20:00"),
    )

    @Test
    fun unchangedDoseTimesAreLeftOutSoTheRemindersStay() {
        val body = editing.toUpdateBody()

        assertNull(body.doseTimes)
        assertEquals("Panadol", body.name)
        assertNull(body.endDate)
    }

    @Test
    fun changedDoseTimesAreSentSorted() {
        val body = editing.copy(doseTimes = listOf("21:00", "07:30")).toUpdateBody()

        assertEquals(listOf("07:30", "21:00"), body.doseTimes)
    }

    @Test
    fun clearedTextFieldsAreSentEmptySoTheServerClearsThem() {
        val body = editing.copy(strength = "  ", instructions = "").toUpdateBody()

        assertEquals("", body.strength)
        assertEquals("", body.instructions)
    }
}
