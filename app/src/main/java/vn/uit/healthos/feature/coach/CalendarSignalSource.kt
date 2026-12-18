package vn.uit.healthos.feature.coach

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/** One calendar row as read from the provider. Only [CalendarEventPicker] ever sees [title]. */
internal data class RawCalendarEvent(
    val beginMs: Long,
    val endMs: Long,
    val allDay: Boolean,
    val declined: Boolean,
    val title: String?,
)

/** Chooses the next event worth a nudge and reduces it to a [CalendarEventSignal], which has no text. */
internal object CalendarEventPicker {
    const val LOOKAHEAD_MS = 3 * 60 * 60_000L

    fun pick(rows: List<RawCalendarEvent>, nowMs: Long): CalendarEventSignal? {
        val next = rows
            .asSequence()
            .filter { !it.allDay && !it.declined && it.beginMs >= nowMs && it.beginMs - nowMs <= LOOKAHEAD_MS }
            .map { row ->
                row to CalendarEventSignal(
                    kind = EventKindClassifier.classify(row.title),
                    startsInMin = ((row.beginMs - nowMs) / 60_000L).toInt(),
                    durationMin = ((row.endMs - row.beginMs) / 60_000L).toInt().coerceAtLeast(0),
                    beginMs = row.beginMs,
                )
            }
            .filter { (_, signal) ->
                signal.kind != EventKind.OTHER && signal.startsInMin >= CoachMomentSelector.PRE_EVENT_MIN_START
            }
            .minByOrNull { (row, _) -> row.beginMs }
            ?: return null
        return next.second
    }
}

/**
 * Reads the next calendar event as a category, a start time and a length. The query asks only for the five columns
 * it needs and the title stays inside this class: it is classified and dropped, never returned, logged or sent.
 */
@Singleton
class CalendarSignalSource @Inject constructor(
    @param:ApplicationContext private val context: Context,
) {
    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    /** The next event within three hours, or null without the permission, without a visible event, or on any error. */
    suspend fun nextEvent(nowMs: Long = System.currentTimeMillis()): CalendarEventSignal? {
        if (!hasPermission()) return null
        return withContext(Dispatchers.IO) {
            runCatching { CalendarEventPicker.pick(queryRows(nowMs), nowMs) }.getOrNull()
        }
    }

    private fun queryRows(nowMs: Long): List<RawCalendarEvent> {
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            android.content.ContentUris.appendId(it, nowMs)
            android.content.ContentUris.appendId(it, nowMs + CalendarEventPicker.LOOKAHEAD_MS)
        }.build()
        val cursor = context.contentResolver.query(
            uri,
            PROJECTION,
            "${CalendarContract.Instances.VISIBLE} = 1",
            null,
            "${CalendarContract.Instances.BEGIN} ASC",
        ) ?: return emptyList()
        return cursor.use {
            buildList {
                while (it.moveToNext()) {
                    add(
                        RawCalendarEvent(
                            beginMs = it.getLong(0),
                            endMs = it.getLong(1),
                            allDay = it.getInt(2) == 1,
                            declined = it.getInt(3) == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED,
                            title = it.getString(4),
                        ),
                    )
                }
            }
        }
    }

    private companion object {
        val PROJECTION = arrayOf(
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.SELF_ATTENDEE_STATUS,
            CalendarContract.Instances.TITLE,
        )
    }
}
