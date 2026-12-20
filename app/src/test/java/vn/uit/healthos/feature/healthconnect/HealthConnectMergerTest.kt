package vn.uit.healthos.feature.healthconnect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.uit.healthos.feature.steps.DailyStepEntity

class HealthConnectMergerTest {

    @Test
    fun `mergeDailySteps takes maxOf sensor and health connect without double counting`() {
        assertEquals(6_500, HealthConnectMerger.mergeDailySteps(sensorSteps = 4_200, healthConnectSteps = 6_500))
        assertEquals(7_800, HealthConnectMerger.mergeDailySteps(sensorSteps = 7_800, healthConnectSteps = 6_500))
        assertEquals(0, HealthConnectMerger.mergeDailySteps(sensorSteps = -5, healthConnectSteps = -10))
        assertEquals(200_000, HealthConnectMerger.mergeDailySteps(sensorSteps = 100, healthConnectSteps = 500_000))
    }

    @Test
    fun `mergeTodayIntoRecentDays updates today max without mutating prior days or sensor value`() {
        val yesterday = DailyStepEntity("2026-12-16", steps = 5_000, lastSensorValue = 12_000L, updatedAtMs = 1_000L)
        val today = DailyStepEntity("2026-12-17", steps = 1_200, lastSensorValue = 13_200L, updatedAtMs = 2_000L)

        val merged = HealthConnectMerger.mergeTodayIntoRecentDays(
            recentDays = listOf(today, yesterday),
            todayIso = "2026-12-17",
            hcTodaySteps = 4_800,
            hcUpdatedAtMs = 3_000L,
            limit = 7,
        )

        assertEquals(2, merged.size)
        assertEquals(4_800, merged[0].steps)
        assertEquals(13_200L, merged[0].lastSensorValue)
        assertEquals(3_000L, merged[0].updatedAtMs)
        assertEquals(yesterday, merged[1])
    }

    @Test
    fun `mergeTodayIntoRecentDays synthesizes today when only health connect has steps and respects limit`() {
        val d1 = DailyStepEntity("2026-12-16", steps = 5_000, lastSensorValue = 100L, updatedAtMs = 100L)
        val d2 = DailyStepEntity("2026-12-15", steps = 4_000, lastSensorValue = 90L, updatedAtMs = 90L)

        val merged = HealthConnectMerger.mergeTodayIntoRecentDays(
            recentDays = listOf(d1, d2),
            todayIso = "2026-12-17",
            hcTodaySteps = 3_100,
            hcUpdatedAtMs = 500L,
            limit = 2,
        )

        assertEquals(2, merged.size)
        assertEquals("2026-12-17", merged[0].date)
        assertEquals(3_100, merged[0].steps)
        assertEquals(0L, merged[0].lastSensorValue)
        assertEquals("2026-12-16", merged[1].date)
    }

    @Test
    fun `isOwnPackage suppresses own package echoes case-insensitively`() {
        assertTrue(HealthConnectMerger.isOwnPackage("vn.uit.healthos", "vn.uit.healthos"))
        assertTrue(HealthConnectMerger.isOwnPackage("VN.UIT.HEALTHOS", "vn.uit.healthos"))
        assertFalse(HealthConnectMerger.isOwnPackage("com.google.android.apps.fitness", "vn.uit.healthos"))
        assertFalse(HealthConnectMerger.isOwnPackage(null, "vn.uit.healthos"))
        assertFalse(HealthConnectMerger.isOwnPackage("  ", "vn.uit.healthos"))
    }

    @Test
    fun `heartRateExternalId is deterministic 22 chars unique across samples and fits server 128-char limit`() {
        val longRecordId = "hc-record-" + "a".repeat(200)
        val id1 = HealthConnectMerger.heartRateExternalId(longRecordId, 1_766_000_000_000L)
        val id1Again = HealthConnectMerger.heartRateExternalId(longRecordId, 1_766_000_000_000L)
        val id2 = HealthConnectMerger.heartRateExternalId(longRecordId, 1_766_000_060_000L)

        assertEquals(id1, id1Again)
        assertNotEquals(id1, id2)
        assertTrue(Regex("^hc-hr-[0-9a-f]{16}$").matches(id1))
        assertEquals(22, id1.length)

        // Server prepends "hc:<36-char-uuid>:" (40 chars). Total must stay strictly under 128 chars.
        val serverCanonical = "hc:123e4567-e89b-12d3-a456-426614174000:$id1"
        assertTrue(serverCanonical.length < 128)
    }

    @Test
    fun `clampWindowStart enforces linkedAtMs boundary so Account B never reads Account A history`() {
        val startOfDay = 1_000_000L
        val linkedAt = 5_000_000L
        val now = 9_000_000L

        assertEquals(linkedAt, HealthConnectMerger.clampWindowStart(startOfDay, linkedAt, now))
        assertEquals(6_000_000L, HealthConnectMerger.clampWindowStart(6_000_000L, linkedAt, now))
        assertEquals(now, HealthConnectMerger.clampWindowStart(startOfDay, 12_000_000L, now))
    }

    @Test
    fun `prepareHeartRateRecords drops own echoes out-of-window samples invalid bpm and deduplicates`() {
        val linkedAt = 1_766_000_000_000L
        val now = linkedAt + 3_600_000L
        val samples = listOf(
            // Echo from HealthOS itself -> must be filtered out
            HcHeartRateInput("rec-own", "vn.uit.healthos", linkedAt + 10_000, linkedAt + 10_000, 74),
            // Before linkedAt -> Account A history, must be filtered out
            HcHeartRateInput("rec-old", "com.wear.watch", linkedAt - 1_000, linkedAt - 1_000, 68),
            // Out of medical range -> must be filtered out
            HcHeartRateInput("rec-bad", "com.wear.watch", linkedAt + 20_000, linkedAt + 20_000, 12),
            HcHeartRateInput("rec-high", "com.wear.watch", linkedAt + 25_000, linkedAt + 25_000, 350),
            // Two distinct samples in the SAME HeartRateRecord -> both kept with distinct IDs
            HcHeartRateInput("rec-watch-1", "com.wear.watch", linkedAt + 120_000, linkedAt + 60_000, 72),
            HcHeartRateInput("rec-watch-1", "com.wear.watch", linkedAt + 120_000, linkedAt + 120_000, 81),
            // Duplicate of first sample with newer lastModifiedTime -> deduplicated (newer wins)
            HcHeartRateInput("rec-watch-1", "com.wear.watch", linkedAt + 180_000, linkedAt + 60_000, 73),
        )

        val prepared = HealthConnectMerger.prepareHeartRateRecords(
            samples = samples,
            ownPackageName = "vn.uit.healthos",
            minSampleTimeMs = linkedAt,
            maxSampleTimeMs = now,
        )

        assertEquals(2, prepared.size)
        assertEquals(73.0, prepared[0].bpm, 0.0)
        assertEquals(linkedAt + 180_000, prepared[0].externalVersion)
        assertEquals(81.0, prepared[1].bpm, 0.0)
        assertNotEquals(prepared[0].externalId, prepared[1].externalId)
        assertEquals("com.wear.watch", prepared[0].sourceApp)
    }

    @Test
    fun `chunkBatches packs up to 500 records per request`() {
        val items = (1..1_250).toList()
        val chunks = HealthConnectMerger.chunkBatches(items)
        assertEquals(3, chunks.size)
        assertEquals(500, chunks[0].size)
        assertEquals(500, chunks[1].size)
        assertEquals(250, chunks[2].size)

        val single = HealthConnectMerger.chunkBatches((1..500).toList())
        assertEquals(1, single.size)
        assertEquals(500, single[0].size)
    }

    @Test
    fun `mapGrantedPermissionsToBackendScopes emits only valid HC record types and never Hydration`() {
        val readSteps = "android.permission.health.READ_STEPS"
        val readHr = "android.permission.health.READ_HEART_RATE"
        val writeHr = "android.permission.health.WRITE_HEART_RATE"
        val readSleep = "android.permission.health.READ_SLEEP"
        val writeHydration = "android.permission.health.WRITE_HYDRATION"

        val allGranted = HealthConnectMerger.mapGrantedPermissionsToBackendScopes(
            grantedPermissions = setOf(readSteps, readHr, writeHr, readSleep, writeHydration),
            readStepsPermission = readSteps,
            readHeartRatePermission = readHr,
            writeHeartRatePermission = writeHr,
            readSleepPermission = readSleep,
        )
        assertEquals(listOf("Steps", "HeartRate", "SleepSession"), allGranted)
        assertFalse("Hydration" in allGranted)

        val hydrationOnly = HealthConnectMerger.mapGrantedPermissionsToBackendScopes(
            grantedPermissions = setOf(writeHydration),
            readStepsPermission = readSteps,
            readHeartRatePermission = readHr,
            writeHeartRatePermission = writeHr,
            readSleepPermission = readSleep,
        )
        assertTrue(hydrationOnly.isEmpty())

        assertEquals(
            listOf("Steps", "HeartRate"),
            HealthConnectMerger.sanitizeBackendScopes(listOf("Steps", "Hydration", "HeartRate", "Steps", "Unknown")),
        )
    }

    @Test
    fun `isLinkedForCurrentUser isolates accounts strictly`() {
        assertTrue(HealthConnectMerger.isLinkedForCurrentUser("user-a", "user-a"))
        assertFalse(HealthConnectMerger.isLinkedForCurrentUser("user-a", "user-b"))
        assertFalse(HealthConnectMerger.isLinkedForCurrentUser(null, "user-a"))
        assertFalse(HealthConnectMerger.isLinkedForCurrentUser("user-a", null))
        assertFalse(HealthConnectMerger.isLinkedForCurrentUser("", ""))
    }

    @Test
    fun `shouldRunForegroundSync enforces 5 minute throttle`() {
        val base = 1_000_000L
        assertTrue(HealthConnectMerger.shouldRunForegroundSync(0L, base))
        assertFalse(HealthConnectMerger.shouldRunForegroundSync(base, base + 299_999L))
        assertTrue(HealthConnectMerger.shouldRunForegroundSync(base, base + 300_000L))
        // Clock moved backwards -> allow sync
        assertTrue(HealthConnectMerger.shouldRunForegroundSync(base, base - 10_000L))
    }

    @Test
    fun `shouldSyncDeviceScopes skips phantom registration on 0 scopes but still patches revocations`() {
        // 0/5 permissions denied with no cached device -> must NOT register phantom device
        assertFalse(
            HealthConnectMerger.shouldSyncDeviceScopes(
                backendScopes = emptyList(),
                lastSyncedScopesCsv = null,
                hasCachedDevice = false,
                force = true,
            ),
        )
        // Cached device exists and user revoked all scopes -> MUST PATCH empty scopes
        assertTrue(
            HealthConnectMerger.shouldSyncDeviceScopes(
                backendScopes = emptyList(),
                lastSyncedScopesCsv = "Steps,HeartRate",
                hasCachedDevice = true,
                force = false,
            ),
        )
        // First grant with no cached device -> register & sync scopes
        assertTrue(
            HealthConnectMerger.shouldSyncDeviceScopes(
                backendScopes = listOf("Steps"),
                lastSyncedScopesCsv = null,
                hasCachedDevice = false,
                force = false,
            ),
        )
        // Unchanged scopes on automatic sync -> skip redundant PATCH
        assertFalse(
            HealthConnectMerger.shouldSyncDeviceScopes(
                backendScopes = listOf("Steps", "HeartRate"),
                lastSyncedScopesCsv = "Steps,HeartRate",
                hasCachedDevice = true,
                force = false,
            ),
        )
    }

    @Test
    fun `shouldUpdateAndEnqueueHcSteps suppresses 5-min outbox churn when steps are unchanged`() {
        // Automatic 5-min foreground sync with identical count on same day -> skip write & outbox churn
        assertFalse(
            HealthConnectMerger.shouldUpdateAndEnqueueHcSteps(
                sameDayStored = true,
                previousSteps = 4_200,
                newSteps = 4_200,
                force = false,
            ),
        )
        // Automatic sync with increased count -> persist & enqueue
        assertTrue(
            HealthConnectMerger.shouldUpdateAndEnqueueHcSteps(
                sameDayStored = true,
                previousSteps = 4_200,
                newSteps = 4_550,
                force = false,
            ),
        )
        // Manual "Sync now" with positive steps -> allow enqueue even if count unchanged
        assertTrue(
            HealthConnectMerger.shouldUpdateAndEnqueueHcSteps(
                sameDayStored = true,
                previousSteps = 4_200,
                newSteps = 4_200,
                force = true,
            ),
        )
        // Manual sync with 0 unchanged steps -> skip unnecessary churn
        assertFalse(
            HealthConnectMerger.shouldUpdateAndEnqueueHcSteps(
                sameDayStored = true,
                previousSteps = 0,
                newSteps = 0,
                force = true,
            ),
        )
        // Day rolled over -> persist new day's baseline
        assertTrue(
            HealthConnectMerger.shouldUpdateAndEnqueueHcSteps(
                sameDayStored = false,
                previousSteps = 0,
                newSteps = 0,
                force = false,
            ),
        )
    }

    @Test
    fun `selectHcTodaySteps strictly matches linked user and exact date`() {
        val stored = HealthConnectStoredState(
            linkedUserId = "user-a",
            linkedAtMs = 1_000L,
            hcTodayStepsDate = "2026-12-17",
            hcTodaySteps = 8_200,
            hcTodayStepsUpdatedAtMs = 2_000L,
        )

        assertEquals(
            HcTodaySteps(steps = 8_200, updatedAtMs = 2_000L),
            selectHcTodaySteps(stored, userId = "user-a", dateIso = "2026-12-17"),
        )
        assertEquals(
            HcTodaySteps(),
            selectHcTodaySteps(stored, userId = "user-a", dateIso = "2026-12-18"),
        )
        assertEquals(
            HcTodaySteps(),
            selectHcTodaySteps(stored, userId = "user-b", dateIso = "2026-12-17"),
        )
        assertEquals(
            HcTodaySteps(),
            selectHcTodaySteps(stored, userId = null, dateIso = "2026-12-17"),
        )
    }
}
