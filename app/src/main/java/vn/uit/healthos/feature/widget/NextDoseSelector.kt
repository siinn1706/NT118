package vn.uit.healthos.feature.widget

import vn.uit.healthos.feature.meds.DoseCacheEntity
import vn.uit.healthos.feature.meds.DoseStatus
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** The dose to answer next, plus the other open doses still due later the same local day. */
data class DoseAgenda(
    val next: DoseCacheEntity?,
    val laterToday: List<DoseCacheEntity>,
    /** [next] is only due on a later day, too early to be marked taken. */
    val nextIsOnLaterDay: Boolean = false,
)

object NextDoseSelector {
    /** A dose stays "next" for this long after it was due, so a late reminder can still be marked taken. */
    const val OVERDUE_GRACE_MS = 2 * 3600_000L

    /** How far back the widget reads the cache, so doses snoozed past their schedule are still found. */
    const val LOOKBACK_MS = 24 * 3600_000L

    /** How far ahead the widget looks for the next dose (covers tomorrow morning after the last evening dose). */
    const val LOOKAHEAD_MS = 36 * 3600_000L

    const val MAX_LATER_DOSES = 3

    private val TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm")
    private val TIME_AND_DAY_FORMAT = DateTimeFormatter.ofPattern("HH:mm, dd/MM")

    /** When a dose is due: the snooze end if snoozed, otherwise its schedule. */
    fun dueAtMs(dose: DoseCacheEntity): Long = dose.snoozedUntilMs ?: dose.scheduledAtMs

    /** "07:30" today and "07:30, 26/12" on any other day, which would otherwise pass for a dose of this morning. */
    fun dueText(dose: DoseCacheEntity, nowMs: Long, zone: ZoneId): String {
        val due = Instant.ofEpochMilli(dueAtMs(dose)).atZone(zone)
        return due.format(if (due.toLocalDate() == localDate(nowMs, zone)) TIME_FORMAT else TIME_AND_DAY_FORMAT)
    }

    fun select(doses: List<DoseCacheEntity>, nowMs: Long, zone: ZoneId): DoseAgenda {
        val open = doses
            .filter { DoseStatus.of(it.status).isOpen && dueAtMs(it) >= nowMs - OVERDUE_GRACE_MS }
            .sortedWith(compareBy(::dueAtMs, DoseCacheEntity::occurrenceId))
        val next = open.firstOrNull() ?: return DoseAgenda(next = null, laterToday = emptyList())
        val today = localDate(nowMs, zone)
        val later = open.drop(1)
            .filter { localDate(dueAtMs(it), zone) == today }
            .take(MAX_LATER_DOSES)
        return DoseAgenda(next, later, nextIsOnLaterDay = localDate(dueAtMs(next), zone) > today)
    }

    private fun localDate(ms: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
}
