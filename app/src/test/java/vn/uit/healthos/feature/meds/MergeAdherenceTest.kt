package vn.uit.healthos.feature.meds

import org.junit.Assert.assertEquals
import org.junit.Test

class MergeAdherenceTest {

    @Test
    fun aPlanWithNoDoseDueYetHasNoPercent() {
        val fetched = listOf("new" to AdherenceDto(scheduled = 0, percent = 0))
        assertEquals(emptyMap<String, Int>(), mergeAdherence(known = mapOf("new" to 0), fetched = fetched))
    }

    @Test
    fun loadedPercentsReplaceKnownOnesAndFailuresKeepThem() {
        val fetched = listOf(
            "a" to AdherenceDto(scheduled = 4, taken = 0, missed = 4, percent = 0),
            "b" to null,
        )
        assertEquals(mapOf("a" to 0, "b" to 70), mergeAdherence(known = mapOf("a" to 90, "b" to 70), fetched = fetched))
    }
}
