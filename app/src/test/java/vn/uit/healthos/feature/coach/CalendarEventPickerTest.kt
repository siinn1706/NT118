package vn.uit.healthos.feature.coach

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class CalendarEventPickerTest {
    private val now = 1_000_000_000_000L
    private fun min(m: Int) = m * 60_000L

    private fun event(
        startsInMin: Int,
        lengthMin: Int = 60,
        title: String? = "Thi cuối kỳ",
        allDay: Boolean = false,
        declined: Boolean = false,
    ) = RawCalendarEvent(now + min(startsInMin), now + min(startsInMin + lengthMin), allDay, declined, title)

    @Test fun picksTheEarliestUpcomingEvent() {
        val signal = CalendarEventPicker.pick(listOf(event(120, title = "Họp"), event(45, title = "Gym")), now)!!
        assertEquals(EventKind.WORKOUT, signal.kind)
        assertEquals(45, signal.startsInMin)
        assertEquals(60, signal.durationMin)
        assertEquals(now + min(45), signal.beginMs)
    }

    @Test fun ignoresAllDayDeclinedPastTooSoonAndFarEvents() {
        val rows = listOf(
            event(30, allDay = true),
            event(30, declined = true),
            event(-10),
            event(29, title = "Thi cuối kỳ"),
            event(181),
        )
        assertNull(CalendarEventPicker.pick(rows, now))
    }

    @Test fun anEventThreeHoursAwayStillCounts() {
        assertEquals(180, CalendarEventPicker.pick(listOf(event(180)), now)!!.startsInMin)
    }

    @Test fun theSignalNeverCarriesTheTitle() {
        val secret = "SECRET-TITLE-123"
        val signal = CalendarEventPicker.pick(listOf(event(45, title = "Thi $secret")), now)!!
        assertFalse(signal.toString().contains(secret))
        assertEquals(EventKind.EXAM, signal.kind)
    }

    @Test fun otherAndTooSoonEventsAreFilteredAndNeverShadowEligibleEvents() {
        assertNull(CalendarEventPicker.pick(listOf(event(45, title = "Sinh nhật")), now))
        assertNull(CalendarEventPicker.pick(listOf(event(45, title = null)), now))

        val rows = listOf(
            event(15, title = "Họp nhanh"), // < PRE_EVENT_MIN_START (30)
            event(40, title = "Sinh nhật"), // EventKind.OTHER
            event(65, title = "Thi cuối kỳ"), // Eligible!
        )
        val picked = CalendarEventPicker.pick(rows, now)!!
        assertEquals(EventKind.EXAM, picked.kind)
        assertEquals(65, picked.startsInMin)
        assertEquals(now + min(65), picked.beginMs)
    }
}
