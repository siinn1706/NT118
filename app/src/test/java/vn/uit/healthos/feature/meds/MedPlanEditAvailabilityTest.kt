package vn.uit.healthos.feature.meds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A plan can be edited only once its real dose times are known; otherwise saving would replace its reminders. */
class MedPlanEditAvailabilityTest {

    private val summary = MedicationPlanDto(id = "plan-1", name = "Panadol", startDate = "2026-12-01", doseCount = 2)
    private val detail = MedicationPlanDetailDto(
        id = "plan-1",
        name = "Panadol",
        startDate = "2026-12-01",
        doses = listOf(MedicationDoseSummaryDto(reminderId = "r1", time = "07:30")),
    )
    private val loaded = MedsUiState(selectedPlan = detail)

    @Test
    fun aPlanOpenedFromTheListCannotBeEditedUntilItsDetailArrives() {
        val opening = MedsUiState().openingPlan("plan-1", summary)

        assertEquals("Panadol", opening.selectedPlan?.name)
        assertFalse(opening.canEditSelectedPlan)
        assertFalse("a failed load leaves only the summary", opening.copy(detailLoading = false).canEditSelectedPlan)
        assertFalse("so does a retry", opening.openingPlan("plan-1", summary).canEditSelectedPlan)
    }

    @Test
    fun reloadingALoadedPlanKeepsItEditable() {
        assertTrue(loaded.canEditSelectedPlan)
        assertTrue(loaded.openingPlan("plan-1", summary).canEditSelectedPlan)
        assertFalse(loaded.copy(saving = true).canEditSelectedPlan)
    }

    @Test
    fun switchingToAnotherPlanWaitsForThatPlansDetail() {
        val switching = loaded.openingPlan("plan-2", summary.copy(id = "plan-2"))

        assertEquals("plan-2", switching.selectedPlan?.id)
        assertFalse(switching.canEditSelectedPlan)
    }
}
