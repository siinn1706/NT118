package vn.uit.healthos.feature.coach

import org.junit.Assert.assertTrue
import org.junit.Test

class CoachPrivacyShapeTest {

    private fun stringFields(type: Class<*>) =
        type.declaredFields.filter { !it.isSynthetic && it.type == String::class.java }.map { it.name }

    @Test fun calendarEventSignalHasNoStringField() =
        assertTrue(stringFields(CalendarEventSignal::class.java).toString(), stringFields(CalendarEventSignal::class.java).isEmpty())

    @Test fun coachFactsHasNoStringField() =
        assertTrue(stringFields(CoachFacts::class.java).toString(), stringFields(CoachFacts::class.java).isEmpty())
}
