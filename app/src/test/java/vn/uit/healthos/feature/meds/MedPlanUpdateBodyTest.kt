package vn.uit.healthos.feature.meds

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class MedPlanUpdateBodyTest {

    /** Drops nulls like the app's network JSON does. */
    private val json = Json { explicitNulls = false }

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
    }

    @Test
    fun clearedEndDateReachesTheServerAsAnExplicitNull() {
        val sent = json.encodeToJsonElement(MedicationPlanUpdateBody.serializer(), editing.toUpdateBody()).jsonObject

        assertEquals(JsonNull, sent["end_date"])
        assertFalse("unchanged dose times must stay out of the request", "dose_times" in sent)
    }

    @Test
    fun endDateIsSentAsADate() {
        val body = editing.copy(endDate = " 2027-01-31 ").toUpdateBody()
        val sent = json.encodeToJsonElement(MedicationPlanUpdateBody.serializer(), body).jsonObject

        assertEquals(JsonPrimitive("2027-01-31"), sent["end_date"])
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
