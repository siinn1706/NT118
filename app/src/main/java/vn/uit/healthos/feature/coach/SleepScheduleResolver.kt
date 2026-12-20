package vn.uit.healthos.feature.coach

import android.app.AlarmManager
import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import vn.uit.healthos.core.data.session.AppPreferencesRepository
import vn.uit.healthos.feature.profile.PreferenceSyncStore
import vn.uit.healthos.feature.profile.SleepScheduleValue
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import javax.inject.Inject
import javax.inject.Singleton

/** One night's sleep: when it started and ended, already in the user's time zone. */
data class SleepSample(val start: ZonedDateTime, val end: ZonedDateTime)

/** Typical bedtime and wake time worked out from this phone's own sleep records. */
data class PhoneSleepEstimate(val bedtime: LocalTime, val wakeTime: LocalTime)

/** The pure rules behind [SleepScheduleResolver]; nothing here touches Android. */
object SleepScheduleMath {
    const val MIN_SESSIONS = 3
    const val LOOKBACK_DAYS = 14L
    private const val MIN_SESSION_MIN = 180L
    private val ALARM_EARLIEST = LocalTime.of(4, 0)
    private val ALARM_LATEST = LocalTime.of(10, 0)

    /**
     * Median bedtime and wake time of the last nights, or null with fewer than [MIN_SESSIONS] real sleeps. Sessions
     * shorter than three hours are naps and are ignored.
     */
    fun estimate(samples: List<SleepSample>): PhoneSleepEstimate? {
        val nights = samples.filter { Duration.between(it.start, it.end).toMinutes() >= MIN_SESSION_MIN }
        if (nights.size < MIN_SESSIONS) return null
        return PhoneSleepEstimate(
            bedtime = circularMedian(nights.map { it.start.toLocalTime() }),
            wakeTime = circularMedian(nights.map { it.end.toLocalTime() }),
        )
    }

    /**
     * Median of clock times measured from noon, so 23:00, 00:30 and 23:30 average around 23:30 instead of mid-afternoon.
     */
    fun circularMedian(times: List<LocalTime>): LocalTime {
        require(times.isNotEmpty())
        val shifted = times.map { (it.toSecondOfDay() / 60 - NOON_MIN + DAY_MIN) % DAY_MIN }.sorted()
        val mid = shifted.size / 2
        val median = if (shifted.size % 2 == 1) shifted[mid] else (shifted[mid - 1] + shifted[mid]) / 2
        return LocalTime.ofSecondOfDay((((median + NOON_MIN) % DAY_MIN) * 60).toLong())
    }

    /**
     * The trigger time of the next system alarm clock, or null when this app set it itself (a medication reminder is
     * not the user's wake-up alarm).
     */
    fun filterWakeAlarmTriggerMs(triggerTimeMs: Long?, creatorPackage: String?, ownPackage: String): Long? =
        triggerTimeMs?.takeIf { creatorPackage != ownPackage }

    /** The next alarm as a wake time, if it rings between 04:00 and 10:00; otherwise it is not a wake-up alarm. */
    fun alarmWakeTime(alarmTriggerMs: Long?, zone: ZoneId): LocalTime? {
        val time = alarmTriggerMs?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalTime() } ?: return null
        return time.takeIf { !it.isBefore(ALARM_EARLIEST) && !it.isAfter(ALARM_LATEST) }
    }

    /**
     * The first source that has data: this phone (when allowed), then the account, then the 23:00 / 06:30 default.
     * A morning alarm only refines the wake time of the phone source.
     */
    fun choose(
        usePhone: Boolean,
        phone: PhoneSleepEstimate?,
        alarmWake: LocalTime?,
        account: SleepScheduleValue?,
    ): SleepWindow {
        if (usePhone && phone != null) {
            return SleepWindow(phone.bedtime, alarmWake ?: phone.wakeTime, SleepSource.PHONE)
        }
        val bedtime = account?.bedtime?.let(::parseTime)
        val wake = account?.wakeTime?.let(::parseTime)
        if (bedtime != null && wake != null) return SleepWindow(bedtime, wake, SleepSource.ACCOUNT)
        return SleepWindow.Default
    }

    fun parseTime(value: String): LocalTime? = runCatching { LocalTime.parse(value) }.getOrNull()

    private const val NOON_MIN = 12 * 60
    private const val DAY_MIN = 24 * 60
}

/**
 * Works out the bedtime and wake time the coach uses. Reading Health Connect needs the app in the foreground (no
 * background-read permission is requested), so [refreshPhoneEstimate] runs from the foreground at most once a day and
 * stores the derived times; workers and receivers only read that stored result.
 */
@Singleton
class SleepScheduleResolver @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val coachStore: CoachStore,
    private val preferencesRepository: AppPreferencesRepository,
    private val syncStore: PreferenceSyncStore,
) {
    /** The window to use now. Never throws; any missing source falls through to the next one. */
    suspend fun current(zone: ZoneId = ZoneId.systemDefault()): SleepWindow {
        val usePhone = preferencesRepository.current().usePhoneSleepSchedule
        val phone = if (usePhone) storedPhoneEstimate() else null
        val alarm = if (usePhone) SleepScheduleMath.alarmWakeTime(nextAlarmTriggerMs(), zone) else null
        val account = runCatching { syncStore.accountSleepSchedule.first() }.getOrNull()
        return SleepScheduleMath.choose(usePhone, phone, alarm, account)
    }

    /** True when the phone has Health Connect and the user granted reading sleep. */
    suspend fun hasPhoneSleepAccess(): Boolean {
        if (HealthConnectClient.getSdkStatus(context) != HealthConnectClient.SDK_AVAILABLE) return false
        return runCatching {
            HealthConnectClient.getOrCreate(context).permissionController.getGrantedPermissions().contains(READ_SLEEP)
        }.getOrDefault(false)
    }

    /**
     * Re-reads the last two weeks of sleep sessions from Health Connect, at most once per calendar day. Call this only
     * while the app is in the foreground. Returns true when a fresh estimate was stored.
     */
    suspend fun refreshPhoneEstimate(
        today: LocalDate = LocalDate.now(),
        zone: ZoneId = ZoneId.systemDefault(),
        force: Boolean = false,
    ): Boolean {
        if (!preferencesRepository.current().usePhoneSleepSchedule) return false
        val stamp = today.toString()
        val prefs = coachStore.dataStore.data.first()
        if (!force && prefs[KEY_ESTIMATED_DAY] == stamp) return false
        if (!hasPhoneSleepAccess()) return false
        val samples = runCatching { readSleepSamples(today, zone) }.getOrNull() ?: return false
        val estimate = SleepScheduleMath.estimate(samples)
        coachStore.dataStore.edit { stored ->
            if (estimate == null) {
                stored.remove(KEY_ESTIMATED_DAY)
                stored.remove(KEY_PHONE_BEDTIME)
                stored.remove(KEY_PHONE_WAKE)
            } else {
                stored[KEY_ESTIMATED_DAY] = stamp
                stored[KEY_PHONE_BEDTIME] = estimate.bedtime.toSecondOfDay() / 60
                stored[KEY_PHONE_WAKE] = estimate.wakeTime.toSecondOfDay() / 60
            }
        }
        return estimate != null
    }

    private suspend fun readSleepSamples(today: LocalDate, zone: ZoneId): List<SleepSample> {
        val client = HealthConnectClient.getOrCreate(context)
        val end = today.plusDays(1).atStartOfDay(zone).toInstant()
        val start = today.minusDays(SleepScheduleMath.LOOKBACK_DAYS).atStartOfDay(zone).toInstant()
        val response = client.readRecords(
            ReadRecordsRequest(SleepSessionRecord::class, timeRangeFilter = TimeRangeFilter.between(start, end)),
        )
        return response.records.map { record ->
            SleepSample(record.startTime.atZone(zone), record.endTime.atZone(zone))
        }
    }

    private suspend fun storedPhoneEstimate(): PhoneSleepEstimate? {
        val prefs = coachStore.dataStore.data.first()
        val bed = prefs[KEY_PHONE_BEDTIME] ?: return null
        val wake = prefs[KEY_PHONE_WAKE] ?: return null
        return PhoneSleepEstimate(LocalTime.ofSecondOfDay(bed * 60L), LocalTime.ofSecondOfDay(wake * 60L))
    }

    private fun nextAlarmTriggerMs(): Long? =
        runCatching {
            val info = (context.getSystemService(Context.ALARM_SERVICE) as AlarmManager).nextAlarmClock
                ?: return@runCatching null
            SleepScheduleMath.filterWakeAlarmTriggerMs(
                triggerTimeMs = info.triggerTime,
                creatorPackage = info.showIntent?.creatorPackage,
                ownPackage = context.packageName,
            )
        }.getOrNull()

    companion object {
        /** The Health Connect permission string for reading sleep sessions. */
        val READ_SLEEP: String = HealthPermission.getReadPermission(SleepSessionRecord::class)

        private val KEY_PHONE_BEDTIME = intPreferencesKey("phone_bedtime_min")
        private val KEY_PHONE_WAKE = intPreferencesKey("phone_wake_min")
        private val KEY_ESTIMATED_DAY = stringPreferencesKey("phone_sleep_estimated_day")
    }
}
