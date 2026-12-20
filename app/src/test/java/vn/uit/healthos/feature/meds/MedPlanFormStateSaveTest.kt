package vn.uit.healthos.feature.meds

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class MedPlanFormStateSaveTest {

    @Test
    fun scannedFormSurvivesSaveAndRestore() {
        val form = MedPlanFormState(
            name = "PARACETAMOL",
            strength = "500 mg",
            form = "tablet",
            instructions = "Uống 1 viên, sau ăn",
            doseTimes = listOf("08:00", "14:00"),
        )
        val json = Json { ignoreUnknownKeys = true }

        val restored = json.decodeFromString(
            MedPlanFormState.serializer(),
            json.encodeToString(MedPlanFormState.serializer(), form),
        )

        assertEquals(form, restored)
    }
}
