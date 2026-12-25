package vn.uit.healthos.feature.meds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import vn.uit.healthos.R

class MedPlanInputCheckTest {

    private val valid = MedPlanFormState(name = "Panadol", startDate = "2026-08-15")

    @Test
    fun aFormWithOnlyTheRequiredFieldsIsAccepted() {
        assertNull(valid.inputError())
        assertNull(valid.copy(startDate = "", refillSupplyText = "").inputError())
        assertNull(valid.copy(endDate = "2026-08-15", refillSupplyText = "100000").inputError())
    }

    @Test
    fun eachProblemHasItsOwnMessage() {
        assertEquals(R.string.meds_error_name_required, valid.copy(name = " ").inputError())
        assertEquals(R.string.meds_error_name_too_long, valid.copy(name = "a".repeat(256)).inputError())
        assertEquals(R.string.meds_error_strength_too_long, valid.copy(strength = "a".repeat(65)).inputError())
        assertEquals(R.string.meds_error_instructions_too_long, valid.copy(instructions = "a".repeat(2001)).inputError())
        assertEquals(R.string.meds_error_dose_time_required, valid.copy(doseTimes = emptyList()).inputError())
        assertEquals(R.string.meds_error_start_date_format, valid.copy(startDate = "15/08/2026").inputError())
        assertEquals(R.string.meds_error_end_date_format, valid.copy(endDate = "2026-02-30").inputError())
        assertEquals(R.string.meds_error_end_before_start, valid.copy(endDate = "2026-08-14").inputError())
    }

    @Test
    fun aSupplyTooLargeToStoreIsRefusedInsteadOfDropped() {
        assertEquals(R.string.meds_error_supply_too_large, valid.copy(refillSupplyText = "100001").inputError())
        assertEquals(R.string.meds_error_supply_too_large, valid.copy(refillSupplyText = "999999999999").inputError())
    }
}
