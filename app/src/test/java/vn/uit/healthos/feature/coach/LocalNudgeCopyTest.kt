package vn.uit.healthos.feature.coach

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.uit.healthos.R
import java.io.File

class LocalNudgeCopyTest {

    /** Reads the string resources straight from disk, since these unit tests have no Android resources. */
    private val strings: Map<String, String> by lazy {
        val xml = File("src/main/res/values/strings_coach.xml").readText()
        val entry = Regex("<string name=\"([^\"]+)\">([^<]*)</string>")
        entry.findAll(xml).associate { it.groupValues[1] to it.groupValues[2] }
    }

    private fun key(moment: CoachMoment, part: String) = "coach_${moment.name.lowercase()}_$part"

    private fun placeholders(text: String): Set<Int> =
        Regex("%(\\d+)\\$" + "d").findAll(text).map { it.groupValues[1].toInt() }.toSet()

    @Test fun everyMomentHasATitleAndBodyWithinTheServerLimits() {
        CoachMoment.entries.forEach { moment ->
            val title = strings[key(moment, "title")]
            val body = strings[key(moment, "body")]
            assertTrue("missing title for $moment", !title.isNullOrBlank())
            assertTrue("missing body for $moment", !body.isNullOrBlank())
            assertTrue("title too long for $moment", title!!.length <= 40)
            assertTrue("body too long for $moment", body!!.length <= 140)
        }
    }

    @Test fun everyPlaceholderIsFilledByTheSpec() {
        CoachMoment.entries.forEach { moment ->
            val spec = LocalNudgeCopy.spec(moment, CoachFacts())
            val expected = (1..spec.bodyArgs.size).toSet()
            assertEquals("placeholders of $moment", expected, placeholders(strings.getValue(key(moment, "body"))))
        }
    }

    @Test fun specPointsAtTheStringsNamedAfterTheMoment() {
        CoachMoment.entries.forEach { moment ->
            val spec = LocalNudgeCopy.spec(moment, CoachFacts())
            assertEquals(R.string::class.java.getField(key(moment, "title")).getInt(null), spec.titleRes)
            assertEquals(R.string::class.java.getField(key(moment, "body")).getInt(null), spec.bodyRes)
        }
    }

    @Test fun heatAndGapUseTheFactsWithSaneFallbacks() {
        val heat = LocalNudgeCopy.spec(CoachMoment.HEAT_HYDRATION, CoachFacts(apparentTempC = 34.6))
        assertEquals(listOf<Any>(35), heat.bodyArgs)
        val gap = LocalNudgeCopy.spec(CoachMoment.HYDRATION_GAP, CoachFacts(minutesSinceWater = 200))
        assertEquals(listOf<Any>(3), gap.bodyArgs)
        assertEquals(listOf<Any>(2), LocalNudgeCopy.spec(CoachMoment.HYDRATION_GAP, CoachFacts()).bodyArgs)
    }
}
