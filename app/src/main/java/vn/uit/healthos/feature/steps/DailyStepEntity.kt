package vn.uit.healthos.feature.steps

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow
import java.time.LocalDate
import kotlin.math.abs

@Entity(tableName = "daily_steps")
data class DailyStepEntity(
    /** Local ISO date `YYYY-MM-DD`. */
    @PrimaryKey val date: String,
    val steps: Int,
    /** Last raw cumulative value reported by `Sensor.TYPE_STEP_COUNTER`. */
    val lastSensorValue: Long,
    val updatedAtMs: Long,
)

@Dao
interface DailyStepDao {
    @Query("SELECT * FROM daily_steps WHERE date = :date LIMIT 1")
    fun observeDay(date: String): Flow<DailyStepEntity?>

    @Query("SELECT * FROM daily_steps WHERE date = :date LIMIT 1")
    suspend fun getDay(date: String): DailyStepEntity?

    @Query("SELECT * FROM daily_steps ORDER BY date DESC LIMIT :limit")
    fun observeRecent(limit: Int = 7): Flow<List<DailyStepEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: DailyStepEntity)

    /** Forgets every day and the sensor anchor, so the next reading starts a fresh count at zero. */
    @Query("DELETE FROM daily_steps")
    suspend fun deleteAll()
}

/**
 * Pure step delta calculator for Android's cumulative `TYPE_STEP_COUNTER`.
 * Handles:
 * - First reading of a day / after app install (anchors baseline without jumping).
 * - Re-anchoring after sign-out (even if the same user signs back in later).
 * - Normal monotonic increment within the same day and device boot.
 * - Device reboot mid-day (boot epoch change or counter reset adds `newRaw`).
 * - Midnight rollover: carries delta only if `latestOverall.date == today - 1 day`, same boot epoch,
 *   and within a short gap (`<= 15` minutes).
 */
object StepDeltaCalculator {
    const val BOOT_EPOCH_TOLERANCE_MS = 60_000L
    const val MIDNIGHT_CARRY_MAX_GAP_MS = 15 * 60_000L

    fun applySensorReading(
        todayDate: String,
        newRawCounter: Long,
        existingToday: DailyStepEntity?,
        latestOverall: DailyStepEntity?,
        nowMs: Long,
        previousBootEpochMs: Long? = null,
        currentBootEpochMs: Long? = null,
        reanchorBaseline: Boolean = false,
    ): DailyStepEntity {
        val raw = newRawCounter.coerceAtLeast(0L)
        if (reanchorBaseline) {
            return if (existingToday != null) {
                existingToday.copy(lastSensorValue = raw, updatedAtMs = nowMs)
            } else {
                DailyStepEntity(date = todayDate, steps = 0, lastSensorValue = raw, updatedAtMs = nowMs)
            }
        }
        val sameBoot = isSameBoot(previousBootEpochMs, currentBootEpochMs)
        if (existingToday != null) {
            val bootChanged = previousBootEpochMs != null && currentBootEpochMs != null && !sameBoot
            val delta = when {
                bootChanged -> raw
                raw >= existingToday.lastSensorValue -> raw - existingToday.lastSensorValue
                // Counter reset after reboot: raw counts steps taken since boot.
                else -> raw
            }
            val safeDelta = delta.coerceIn(0L, 100_000L).toInt()
            return existingToday.copy(
                steps = (existingToday.steps + safeDelta).coerceAtMost(200_000),
                lastSensorValue = raw,
                updatedAtMs = nowMs,
            )
        }
        // New day rollover: carry delta only across consecutive midnight on the same boot within 15 minutes.
        val canCarryAcrossMidnight = latestOverall != null &&
            isYesterday(latestOverall.date, todayDate) &&
            sameBoot &&
            (nowMs - latestOverall.updatedAtMs) in 0L..MIDNIGHT_CARRY_MAX_GAP_MS &&
            raw >= latestOverall.lastSensorValue
        val initialSteps = if (canCarryAcrossMidnight) {
            (raw - latestOverall.lastSensorValue).coerceIn(0L, 50_000L).toInt()
        } else {
            0
        }
        return DailyStepEntity(
            date = todayDate,
            steps = initialSteps,
            lastSensorValue = raw,
            updatedAtMs = nowMs,
        )
    }

    internal fun isSameBoot(previousBootEpochMs: Long?, currentBootEpochMs: Long?): Boolean {
        // Callers that do not supply boot epochs fall back to date + gap checks; production always passes currentBootEpochMs.
        if (previousBootEpochMs == null && currentBootEpochMs == null) return true
        if (previousBootEpochMs == null || currentBootEpochMs == null) return false
        return abs(currentBootEpochMs - previousBootEpochMs) <= BOOT_EPOCH_TOLERANCE_MS
    }

    internal fun isYesterday(candidateDate: String, todayDate: String): Boolean {
        val candidate = runCatching { LocalDate.parse(candidateDate) }.getOrNull() ?: return false
        val today = runCatching { LocalDate.parse(todayDate) }.getOrNull() ?: return false
        return candidate == today.minusDays(1)
    }
}
