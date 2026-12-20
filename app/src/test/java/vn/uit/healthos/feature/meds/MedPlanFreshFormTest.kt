package vn.uit.healthos.feature.meds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import vn.uit.healthos.core.ui.UiText

class MedPlanFreshFormTest {

    @Test
    fun aNewPlanDoesNotKeepAnAbandonedScan() {
        val abandoned = MedsUiState(
            form = MedPlanFormState(
                name = "PARACETAMOL",
                strength = "500 mg",
                doseTimes = listOf("08:00", "14:00"),
            ),
            scanReviewBannerVisible = true,
            showScanSheet = true,
            scanningLabel = true,
            scanError = UiText.Raw("lỗi"),
        )

        val fresh = abandoned.withFreshForm()

        assertEquals(MedPlanFormState(), fresh.form)
        assertFalse(fresh.scanReviewBannerVisible)
        assertFalse(fresh.showScanSheet)
        assertFalse(fresh.scanningLabel)
        assertEquals(null, fresh.scanError)
    }
}
