package vn.uit.healthos.feature.profile.report

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import retrofit2.HttpException
import retrofit2.Response
import vn.uit.healthos.core.data.session.AppPreferences
import vn.uit.healthos.core.data.session.SessionTokens
import vn.uit.healthos.core.data.session.TokenStore
import vn.uit.healthos.core.network.DataEnvelope
import vn.uit.healthos.core.network.NetworkModule
import vn.uit.healthos.feature.home.CachedDashboard
import vn.uit.healthos.feature.home.DashboardGoalDto
import vn.uit.healthos.feature.home.DashboardSummaryDto
import vn.uit.healthos.feature.home.ExtendedVitalPointDto
import vn.uit.healthos.feature.hydration.DailyHydrationTotal
import vn.uit.healthos.feature.meals.MealResponseDto
import vn.uit.healthos.feature.meals.NutritionResultDto
import vn.uit.healthos.feature.meals.PendingMealEntity
import vn.uit.healthos.feature.meds.DoseCacheEntity
import vn.uit.healthos.feature.meds.MedicationPlanDto
import vn.uit.healthos.feature.meds.MedsPlansCache
import vn.uit.healthos.feature.ppg.LatestPpgReading
import vn.uit.healthos.feature.profile.EmergencyContactDto
import vn.uit.healthos.feature.profile.HealthGoalDto
import vn.uit.healthos.feature.profile.MedicalInfoDto
import vn.uit.healthos.feature.profile.UserProfileDto
import vn.uit.healthos.feature.safety.SafetyLocalState
import vn.uit.healthos.feature.steps.DailyStepEntity
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

@OptIn(ExperimentalCoroutinesApi::class)
class LocalClinicalPdfModelTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val zone = ZoneOffset.UTC
    private val today = LocalDate.of(2026, 12, 17)
    private val now = Instant.parse("2026-12-17T10:30:00Z")
    private val json = NetworkModule.provideJson()

    @Test
    fun `synthesizes profile safety vitals hydration meals meds and ppg within 7d window`() {
        val profile = UserProfileDto(
            id = "u-1",
            email = "an@healthos.vn",
            displayName = "An",
            fullName = "Nguyễn Văn An",
            dateOfBirth = "1998-05-12",
            gender = "male",
            bloodType = null, // Falls back to SafetyLocalState
            heightCm = 170.0,
            weightKg = 68.0,
            emergencyContacts = listOf(
                EmergencyContactDto(name = "Trần Lan", phone = "0901234567", relationship = "Mẹ"),
            ),
            medicalInfo = MedicalInfoDto(
                allergies = "Penicillin",
                chronicConditions = null, // Falls back to SafetyLocalState
            ),
        )
        val safetyLocal = SafetyLocalState(
            cardBloodType = "O+",
            cardAllergies = "Dust",
            cardConditions = "Tăng huyết áp nhẹ",
        )
        val steps = listOf(
            DailyStepEntity("2026-12-17", steps = 6000, lastSensorValue = 6000, updatedAtMs = now.toEpochMilli()),
            DailyStepEntity("2026-12-16", steps = 8000, lastSensorValue = 8000, updatedAtMs = now.toEpochMilli()),
            // Outside 7d window (2026-12-11..2026-12-17) -> must be ignored for 7d
            DailyStepEntity("2026-12-05", steps = 20000, lastSensorValue = 20000, updatedAtMs = now.toEpochMilli()),
        )
        val hydration = listOf(
            DailyHydrationTotal("2026-12-17", totalMl = 1000),
            DailyHydrationTotal("2026-12-16", totalMl = 2000),
            DailyHydrationTotal("2026-12-01", totalMl = 4000), // outside 7d
        )
        val meals = listOf(
            MealResponseDto(
                id = "m1",
                name = "Phở bò",
                nutritionResult = NutritionResultDto(calories = 550.0),
                loggedAt = "2026-12-17T07:00:00Z",
            ),
            MealResponseDto(
                id = "m2",
                name = "Cơm trưa",
                nutritionResult = NutritionResultDto(calories = 750.0),
                loggedAt = "2026-12-16T12:00:00Z",
            ),
        )
        val pendingMeals = listOf(
            // Duplicate of synced meal m1 -> deduplicated
            PendingMealEntity(
                localId = "p-dup",
                name = "Phở bò",
                calories = 550.0,
                mealType = "breakfast",
                loggedDate = "2026-12-17",
                loggedAtIso = "2026-12-17T07:00:00Z",
            ),
            // Unsynced offline meal -> counted
            PendingMealEntity(
                localId = "p-new",
                name = "Sữa chua",
                calories = 200.0,
                mealType = "snack",
                loggedDate = "2026-12-17",
                loggedAtIso = "2026-12-17T09:00:00Z",
            ),
        )
        val medsCache = MedsPlansCache(
            plans = listOf(
                MedicationPlanDto(
                    id = "plan-1",
                    name = "Amlodipine",
                    strength = "5 mg",
                    instructions = "Uống sau ăn sáng",
                    startDate = "2026-11-01",
                    status = "active",
                    doseCount = 1,
                ),
                MedicationPlanDto(
                    id = "plan-2",
                    name = "Vitamin D3",
                    strength = "1000 IU",
                    startDate = "2026-11-01",
                    status = "active",
                    doseCount = 1,
                ),
                MedicationPlanDto(
                    id = "plan-paused",
                    name = "Thuốc tạm dừng",
                    startDate = "2026-11-01",
                    status = "paused",
                    doseCount = 1,
                ),
            ),
            adherence = mapOf("plan-1" to 90),
        )
        val doses = listOf(
            DoseCacheEntity("o1", "r2", "plan-2", "Vitamin D3", "1000 IU", Instant.parse("2026-12-16T08:00:00Z").toEpochMilli(), "taken"),
            DoseCacheEntity("o2", "r2", "plan-2", "Vitamin D3", "1000 IU", Instant.parse("2026-12-17T08:00:00Z").toEpochMilli(), "missed"),
        )
        val dashboard = CachedDashboard(
            summary = DashboardSummaryDto(
                goals = listOf(DashboardGoalDto(id = "g-cal", key = "calories", current = 600.0, target = 2100.0)),
            ),
            exercises = emptyList(),
            vitals = listOf(
                ExtendedVitalPointDto(date = "2026-12-16", heartRate = 70.0, steps = 9000.0, sleepMinutes = 450.0),
                ExtendedVitalPointDto(date = "2026-12-15", heartRate = 74.0, steps = 7000.0, sleepMinutes = 420.0),
            ),
            updatedAtMs = now.toEpochMilli(),
        )
        val latestPpg = LatestPpgReading(bpm = 72, measuredAtMs = Instant.parse("2026-12-17T09:15:00Z").toEpochMilli())

        val model = LocalClinicalReportBuilder.build(
            profile = profile,
            healthGoal = HealthGoalDto(id = "hg-1", userId = "u-1", targetWeightKg = 64.0),
            safetyLocal = safetyLocal,
            cachedContacts = emptyList(),
            preferences = AppPreferences(dailyCalorieTarget = 2000),
            dailySteps = steps,
            hydrationTotals = hydration,
            todayServerHydrationBaselineMl = 500, // today becomes 1000 + 500 = 1500 ml
            cachedMeals = meals,
            todayPendingMeals = pendingMeals,
            medsCache = medsCache,
            cachedDoses = doses,
            latestPpg = latestPpg,
            cachedDashboard = dashboard,
            period = ReportPeriod.SEVEN_DAYS,
            today = today,
            zone = zone,
            now = now,
        )

        assertEquals("Nguyễn Văn An", model.patientName)
        assertEquals("Nam", model.genderLabel)
        assertEquals("O+", model.bloodType)
        assertEquals("Penicillin", model.allergies)
        assertEquals("Tăng huyết áp nhẹ", model.chronicConditions)
        assertEquals("Trần Lan (Mẹ) · 0901234567", model.emergencyContactSummary)
        assertEquals(23.5, model.bmi ?: 0.0, 0.01)
        assertEquals("Bình thường", model.bmiCategory)
        assertEquals("11/12/2026 – 17/12/2026", model.rangeLabel)

        // Steps: Dec 17 = 6000, Dec 16 = max(8000, 9000) = 9000, Dec 15 = 7000 -> avg = 7333
        assertEquals(3, model.stepsDaysCount)
        assertEquals(7333, model.avgDailySteps)

        // Hydration: Dec 17 = 1500, Dec 16 = 2000 -> avg = 1750
        assertEquals(2, model.hydrationDaysCount)
        assertEquals(1750, model.avgDailyHydrationMl)

        // Calories: Dec 17 = 550 + 200 = 750, Dec 16 = 750 -> avg = 750
        assertEquals(2, model.caloriesDaysCount)
        assertEquals(750, model.avgDailyCaloriesKcal)
        assertEquals(2000, model.calorieTargetKcal)
        assertEquals(435, model.avgSleepMinutes)

        // Active meds only (paused excluded): plan-1 (90%) + plan-2 (local 1/2 = 50%) -> avg 70%
        assertEquals(2, model.activeMedications.size)
        assertEquals("Amlodipine", model.activeMedications[0].name)
        assertEquals(90, model.activeMedications[0].adherencePercent)
        assertEquals("Vitamin D3", model.activeMedications[1].name)
        assertEquals(50, model.activeMedications[1].adherencePercent)
        assertEquals(70, model.overallAdherencePercent)

        // Heart rates: PPG first + vitals newest first
        assertEquals(72, model.latestPpgBpm)
        assertEquals("17/12 09:15", model.latestPpgTimeLabel)
        assertEquals(listOf(72, 70, 74), model.recentHeartRates.map { it.bpm })
        assertEquals("Camera PPG", model.recentHeartRates.first().source)
        assertTrue(model.disclaimer.contains("Miễn trừ trách nhiệm y khoa"))
    }

    @Test
    fun `thirty day window includes older records and empty state remains safe`() {
        val model30d = LocalClinicalReportBuilder.build(
            profile = null,
            healthGoal = null,
            safetyLocal = SafetyLocalState(),
            cachedContacts = emptyList(),
            preferences = AppPreferences(),
            dailySteps = listOf(
                DailyStepEntity("2026-11-25", steps = 5000, lastSensorValue = 5000, updatedAtMs = now.toEpochMilli()),
            ),
            hydrationTotals = emptyList(),
            todayServerHydrationBaselineMl = 0,
            cachedMeals = emptyList(),
            todayPendingMeals = emptyList(),
            medsCache = null,
            cachedDoses = emptyList(),
            latestPpg = null,
            cachedDashboard = null,
            period = ReportPeriod.THIRTY_DAYS,
            today = today,
            zone = zone,
            now = now,
        )

        assertEquals("Người dùng HealthOS", model30d.patientName)
        assertEquals("18/11/2026 – 17/12/2026", model30d.rangeLabel)
        assertEquals(5000, model30d.avgDailySteps)
        assertNull(model30d.avgDailyHydrationMl)
        assertNull(model30d.avgDailyCaloriesKcal)
        assertNull(model30d.overallAdherencePercent)
        assertTrue(model30d.activeMedications.isEmpty())
        assertTrue(model30d.recentHeartRates.isEmpty())
        assertEquals(LocalClinicalReportBuilder.MEDICAL_DISCLAIMER, model30d.disclaimer)
    }

    @Test
    fun `export pdf request body always serializes required backend fields`() {
        val encoded = json.parseToJsonElement(
            json.encodeToString(ReportExportRequestBody(period = ReportPeriod.SEVEN_DAYS.apiValue)),
        ).jsonObject

        assertEquals("7d", encoded.getValue("period").jsonPrimitive.content)
        assertEquals("vi", encoded.getValue("locale").jsonPrimitive.content)
        // The DTO default stays conservative; the exporter opts in explicitly.
        assertEquals("false", encoded.getValue("include_sensitive").jsonPrimitive.content)
        val sensitive = json.parseToJsonElement(
            json.encodeToString(
                ReportExportRequestBody(period = ReportPeriod.THIRTY_DAYS.apiValue, includeSensitive = true),
            ),
        ).jsonObject
        assertEquals("true", sensitive.getValue("include_sensitive").jsonPrimitive.content)
        assertEquals(
            ReportExportRequestBody.DEFAULT_SECTIONS,
            encoded.getValue("sections").jsonArray.map { it.jsonPrimitive.content },
        )
    }

    @Test
    fun `online export streams valid pdf into unique uuid subdir and cleans up on clear and session end`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val reportsRoot = File(tempFolder.root, "reports")
        val delays = mutableListOf<Long>()
        val revokedFiles = mutableListOf<File>()
        var uuidSeq = 0
        var pollCount = 0
        val requestBodies = mutableListOf<ReportExportRequestBody>()

        val api = object : ReportsApi {
            override suspend fun requestPdfExport(body: ReportExportRequestBody): DataEnvelope<ReportExportRequestDto> {
                requestBodies += body
                return DataEnvelope(ReportExportRequestDto(id = "req-1", status = "pending", period = body.period))
            }

            override suspend fun getPdfExportStatus(requestId: String): DataEnvelope<ReportExportRequestDto> {
                pollCount++
                val status = if (pollCount >= 2) "completed" else "running"
                return DataEnvelope(ReportExportRequestDto(id = requestId, status = status))
            }

            override suspend fun downloadPdfFile(requestId: String): ResponseBody =
                "%PDF-1.7\nfake-weasyprint-content".toResponseBody("application/pdf".toMediaType())
        }

        val exporter = createTestExporter(
            api = api,
            reportsRoot = reportsRoot,
            isOnline = { true },
            ioDispatcher = dispatcher,
            delayFn = { delays += it },
            uuidProvider = { "uuid-${++uuidSeq}" },
            onRevokeFile = { revokedFiles += it },
        )

        val first = exporter.export(ReportPeriod.SEVEN_DAYS)
        pollCount = 0
        val second = exporter.export(ReportPeriod.THIRTY_DAYS)

        assertEquals(PdfExportSource.SERVER, first.source)
        assertEquals(PdfExportSource.SERVER, second.source)
        // The one-tap clinical export opts into sensitive sections so the server PDF
        // matches the offline renderer (emergency profile + medication plan).
        assertEquals(listOf("7d", "30d"), requestBodies.map { it.period })
        assertTrue(requestBodies.all { it.includeSensitive })
        assertTrue(requestBodies.all { "medication" in it.sections })
        assertEquals(listOf(1_000L, 1_500L, 1_000L, 1_500L), delays)
        assertNotEquals(first.file.parentFile?.name, second.file.parentFile?.name)
        assertEquals("healthos-summary-7d-2026-12-17.pdf", first.displayFileName)
        assertEquals("healthos-summary-30d-2026-12-17.pdf", second.displayFileName)
        assertTrue(first.file.exists())
        assertTrue(second.file.exists())

        // Verify explicit object UserDataCleanup revokes URIs and deletes files on onSessionEnded() [RT#14]
        val cleanup = ReportPdfCleanupModule.provideReportPdfCleanup(exporter)
        cleanup.onSessionEnded()
        assertFalse(reportsRoot.exists())
        assertEquals(setOf(first.file, second.file), revokedFiles.toSet())

        // Export again, then verify clear() and clearForAccountSwitch() also revoke and wipe directory
        revokedFiles.clear()
        pollCount = 0
        val third = exporter.export(ReportPeriod.SEVEN_DAYS)
        assertTrue(third.file.exists())
        cleanup.clear()
        assertFalse(reportsRoot.exists())
        assertEquals(setOf(third.file), revokedFiles.toSet())

        revokedFiles.clear()
        pollCount = 0
        val fourth = exporter.export(ReportPeriod.THIRTY_DAYS)
        assertTrue(fourth.file.exists())
        cleanup.clearForAccountSwitch()
        assertFalse(reportsRoot.exists())
        assertEquals(setOf(fourth.file), revokedFiles.toSet())
    }

    @Test
    fun `online export exhausting poll schedule or returning invalid bytes falls back to local renderer`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val reportsRoot = File(tempFolder.root, "reports-fallback")
        val recordedDelays = mutableListOf<Long>()

        val slowApi = object : ReportsApi {
            override suspend fun requestPdfExport(body: ReportExportRequestBody): DataEnvelope<ReportExportRequestDto> =
                DataEnvelope(ReportExportRequestDto(id = "req-slow", status = "pending", period = body.period))

            override suspend fun getPdfExportStatus(requestId: String): DataEnvelope<ReportExportRequestDto> =
                DataEnvelope(ReportExportRequestDto(id = requestId, status = "running"))

            override suspend fun downloadPdfFile(requestId: String): ResponseBody {
                error("should not download when still running")
            }
        }

        val exporter = createTestExporter(
            api = slowApi,
            reportsRoot = reportsRoot,
            isOnline = { true },
            ioDispatcher = dispatcher,
            delayFn = { recordedDelays += it },
        )

        val result = exporter.export(ReportPeriod.SEVEN_DAYS)
        assertEquals(PdfExportSource.LOCAL_FALLBACK, result.source)
        assertEquals(listOf(1_000L, 1_500L, 2_000L), recordedDelays)
        assertTrue(result.file.exists())
        assertTrue(result.file.readText().startsWith("%PDF-1.4"))

        // Invalid non-PDF payload (e.g. proxy HTML error page) must also fall back cleanly
        val badPayloadApi = object : ReportsApi {
            override suspend fun requestPdfExport(body: ReportExportRequestBody): DataEnvelope<ReportExportRequestDto> =
                DataEnvelope(ReportExportRequestDto(id = "req-bad", status = "completed", period = body.period))

            override suspend fun getPdfExportStatus(requestId: String): DataEnvelope<ReportExportRequestDto> =
                error("unused")

            override suspend fun downloadPdfFile(requestId: String): ResponseBody =
                "<html>502 Bad Gateway</html>".toResponseBody("text/html".toMediaType())
        }
        val badExporter = createTestExporter(
            api = badPayloadApi,
            reportsRoot = reportsRoot,
            isOnline = { true },
            ioDispatcher = dispatcher,
            uuidProvider = { "bad-payload-uuid" },
        )
        val badFallback = badExporter.export(ReportPeriod.SEVEN_DAYS)
        assertEquals(PdfExportSource.LOCAL_FALLBACK, badFallback.source)
        assertTrue(badFallback.file.readText().startsWith("%PDF-1.4"))
    }

    @Test
    fun `hard 6s timeout cancels hung backend request and falls back to local renderer`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val reportsRoot = File(tempFolder.root, "reports-timeout")
        val hungApi = object : ReportsApi {
            override suspend fun requestPdfExport(body: ReportExportRequestBody): DataEnvelope<ReportExportRequestDto> {
                delay(10_000L)
                return DataEnvelope(ReportExportRequestDto(id = "never", status = "completed"))
            }

            override suspend fun getPdfExportStatus(requestId: String): DataEnvelope<ReportExportRequestDto> =
                error("unused")

            override suspend fun downloadPdfFile(requestId: String): ResponseBody = error("unused")
        }

        val exporter = createTestExporter(
            api = hungApi,
            reportsRoot = reportsRoot,
            isOnline = { true },
            ioDispatcher = dispatcher,
            onlineTimeoutMs = HealthReportPdfExporter.ONLINE_TOTAL_TIMEOUT_MS,
        )

        val result = exporter.export(ReportPeriod.THIRTY_DAYS)
        assertEquals(PdfExportSource.LOCAL_FALLBACK, result.source)
        assertTrue(result.file.exists())
        assertTrue(testScheduler.currentTime <= HealthReportPdfExporter.ONLINE_TOTAL_TIMEOUT_MS)
    }

    @Test
    fun `offline mode skips network and renders locally immediately`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val reportsRoot = File(tempFolder.root, "reports-offline")
        var apiCalls = 0
        val api = object : ReportsApi {
            override suspend fun requestPdfExport(body: ReportExportRequestBody): DataEnvelope<ReportExportRequestDto> {
                apiCalls++
                throw IOException("offline")
            }

            override suspend fun getPdfExportStatus(requestId: String): DataEnvelope<ReportExportRequestDto> {
                apiCalls++
                throw IOException("offline")
            }

            override suspend fun downloadPdfFile(requestId: String): ResponseBody {
                apiCalls++
                throw IOException("offline")
            }
        }

        val exporter = createTestExporter(
            api = api,
            reportsRoot = reportsRoot,
            isOnline = { false },
            ioDispatcher = dispatcher,
        )

        val result = exporter.export(ReportPeriod.SEVEN_DAYS)
        assertEquals(0, apiCalls)
        assertEquals(PdfExportSource.LOCAL_OFFLINE, result.source)
        assertTrue(result.file.exists())
    }

    @Test
    fun `export aborts immediately when signed out without creating files`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val reportsRoot = File(tempFolder.root, "reports-signed-out")
        val tokenStore = FakeTokenStore(null)
        var apiCalls = 0
        var localRenderCalls = 0
        val api = object : ReportsApi {
            override suspend fun requestPdfExport(body: ReportExportRequestBody): DataEnvelope<ReportExportRequestDto> {
                apiCalls++
                error("should not call API while signed out")
            }

            override suspend fun getPdfExportStatus(requestId: String): DataEnvelope<ReportExportRequestDto> = error("unused")
            override suspend fun downloadPdfFile(requestId: String): ResponseBody = error("unused")
        }

        val exporter = createTestExporter(
            api = api,
            reportsRoot = reportsRoot,
            isOnline = { true },
            ioDispatcher = dispatcher,
            tokenStore = tokenStore,
            onRenderLocal = { localRenderCalls++ },
        )

        val cancelled = try {
            exporter.export(ReportPeriod.SEVEN_DAYS)
            false
        } catch (_: CancellationException) {
            true
        }

        assertTrue(cancelled)
        assertEquals(0, apiCalls)
        assertEquals(0, localRenderCalls)
        assertFalse(reportsRoot.exists())
    }

    @Test
    fun `export receiving 401 session expiry aborts before local fallback and leaves no pdf on disk`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val reportsRoot = File(tempFolder.root, "reports-401")
        val tokenStore = FakeTokenStore(SessionTokens("acc-a", "ref-a", "user-a"))
        var localModelCalls = 0
        var localRenderCalls = 0

        lateinit var exporter: HealthReportPdfExporter
        val api = object : ReportsApi {
            override suspend fun requestPdfExport(body: ReportExportRequestBody): DataEnvelope<ReportExportRequestDto> {
                // Simulate 401 expiry clearing tokens and wiping cached PDFs before the Retrofit call throws.
                tokenStore.clear()
                exporter.cleanupAll()
                val errBody = """{"error":{"code":"UNAUTHORIZED","message":"expired"}}"""
                    .toResponseBody("application/json".toMediaType())
                throw HttpException(Response.error<Any>(401, errBody))
            }

            override suspend fun getPdfExportStatus(requestId: String): DataEnvelope<ReportExportRequestDto> = error("unused")
            override suspend fun downloadPdfFile(requestId: String): ResponseBody = error("unused")
        }

        exporter = createTestExporter(
            api = api,
            reportsRoot = reportsRoot,
            isOnline = { true },
            ioDispatcher = dispatcher,
            tokenStore = tokenStore,
            onBuildLocalModel = { localModelCalls++ },
            onRenderLocal = { localRenderCalls++ },
        )

        val cancelled = try {
            exporter.export(ReportPeriod.SEVEN_DAYS)
            false
        } catch (_: CancellationException) {
            true
        }

        assertTrue(cancelled)
        assertEquals(0, localModelCalls)
        assertEquals(0, localRenderCalls)
        assertFalse(reportsRoot.exists())
    }

    @Test
    fun `export discards freshly written pdf when cleanup or account switch races with render`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val reportsRoot = File(tempFolder.root, "reports-race")
        val tokenStore = FakeTokenStore(SessionTokens("acc-a", "ref-a", "user-a"))
        var afterCleanup = false
        var uriRequestsAfterCleanup = 0

        lateinit var exporter: HealthReportPdfExporter
        val api = object : ReportsApi {
            override suspend fun requestPdfExport(body: ReportExportRequestBody): DataEnvelope<ReportExportRequestDto> =
                error("offline")

            override suspend fun getPdfExportStatus(requestId: String): DataEnvelope<ReportExportRequestDto> = error("unused")
            override suspend fun downloadPdfFile(requestId: String): ResponseBody = error("unused")
        }

        exporter = createTestExporter(
            api = api,
            reportsRoot = reportsRoot,
            isOnline = { false },
            ioDispatcher = dispatcher,
            tokenStore = tokenStore,
            onRenderLocal = {
                // Simulate cleanup and switch to Account B right while local PDF bytes are written.
                exporter.cleanupAll()
                afterCleanup = true
                tokenStore.save(SessionTokens("acc-b", "ref-b", "user-b"))
            },
            onUriForFile = {
                if (afterCleanup) uriRequestsAfterCleanup++
            },
        )

        val cancelled = try {
            exporter.export(ReportPeriod.SEVEN_DAYS)
            false
        } catch (_: CancellationException) {
            true
        }

        assertTrue(cancelled)
        assertEquals(0, uriRequestsAfterCleanup)
        assertFalse(reportsRoot.exists())
    }

    @Test
    fun `export discards freshly written pdf when active user changes mid-render without cleanup`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val reportsRoot = File(tempFolder.root, "reports-switch")
        val tokenStore = FakeTokenStore(SessionTokens("acc-a", "ref-a", "user-a"))
        var uriRequests = 0
        val api = object : ReportsApi {
            override suspend fun requestPdfExport(body: ReportExportRequestBody): DataEnvelope<ReportExportRequestDto> =
                error("offline")

            override suspend fun getPdfExportStatus(requestId: String): DataEnvelope<ReportExportRequestDto> = error("unused")
            override suspend fun downloadPdfFile(requestId: String): ResponseBody = error("unused")
        }

        val exporter = createTestExporter(
            api = api,
            reportsRoot = reportsRoot,
            isOnline = { false },
            ioDispatcher = dispatcher,
            tokenStore = tokenStore,
            onRenderLocal = {
                tokenStore.save(SessionTokens("acc-b", "ref-b", "user-b"))
            },
            onUriForFile = { uriRequests++ },
        )

        val cancelled = try {
            exporter.export(ReportPeriod.SEVEN_DAYS)
            false
        } catch (_: CancellationException) {
            true
        }

        assertTrue(cancelled)
        assertEquals(0, uriRequests)
        assertFalse(reportsRoot.exists())
    }

    @Test
    fun `patient name max width stops before blood type pill with safety gap`() {
        val pad = 12f
        val bloodPillWidth = 110f
        val maxWidth = LocalClinicalPdfRenderer.computePatientNameMaxWidthPx(
            contentWidth = LocalClinicalPdfRenderer.CONTENT_WIDTH,
            pad = pad,
            bloodPillWidth = bloodPillWidth,
        )
        val bloodRectLeftInInner = LocalClinicalPdfRenderer.CONTENT_WIDTH - pad * 2f - bloodPillWidth
        assertTrue(maxWidth <= bloodRectLeftInInner - LocalClinicalPdfRenderer.PATIENT_NAME_BLOOD_GAP_PX)
        assertEquals(
            (LocalClinicalPdfRenderer.CONTENT_WIDTH - pad * 2f - bloodPillWidth - 10f).toInt(),
            maxWidth,
        )
        // Clamps safely to at least 1 px even for extreme pill widths.
        assertEquals(
            1,
            LocalClinicalPdfRenderer.computePatientNameMaxWidthPx(
                contentWidth = 100f,
                pad = 12f,
                bloodPillWidth = 200f,
            ),
        )
    }

    private fun createTestExporter(
        api: ReportsApi,
        reportsRoot: File,
        isOnline: () -> Boolean,
        ioDispatcher: CoroutineDispatcher,
        tokenStore: TokenStore = FakeTokenStore(SessionTokens("acc-a", "ref-a", "user-a")),
        delayFn: suspend (Long) -> Unit = { delay(it) },
        uuidProvider: () -> String = { "test-uuid" },
        onRevokeFile: (File) -> Unit = {},
        onBuildLocalModel: suspend () -> Unit = {},
        onRenderLocal: suspend () -> Unit = {},
        onUriForFile: (File) -> Unit = {},
        onlineTimeoutMs: Long = HealthReportPdfExporter.ONLINE_TOTAL_TIMEOUT_MS,
    ): HealthReportPdfExporter {
        val emptyModel = LocalClinicalReportBuilder.build(
            profile = null,
            healthGoal = null,
            safetyLocal = SafetyLocalState(),
            cachedContacts = emptyList(),
            preferences = AppPreferences(),
            dailySteps = emptyList(),
            hydrationTotals = emptyList(),
            todayServerHydrationBaselineMl = 0,
            cachedMeals = emptyList(),
            todayPendingMeals = emptyList(),
            medsCache = null,
            cachedDoses = emptyList(),
            latestPpg = null,
            cachedDashboard = null,
            period = ReportPeriod.SEVEN_DAYS,
            today = today,
            zone = zone,
            now = now,
        )
        return HealthReportPdfExporter(
            reportsApi = api,
            json = json,
            tokenStore = tokenStore,
            reportsRootDir = reportsRoot,
            isOnlineCheck = isOnline,
            buildLocalModel = { period, _, _ ->
                onBuildLocalModel()
                emptyModel.copy(period = period)
            },
            renderLocalPdf = { _, file ->
                file.parentFile?.mkdirs()
                file.writeText("%PDF-1.4\nlocal-fallback-pdf")
                onRenderLocal()
                file
            },
            uriForFile = { file ->
                onUriForFile(file)
                null
            },
            revokeUriGrant = {},
            revokeFileGrant = onRevokeFile,
            delayFn = delayFn,
            uuidProvider = uuidProvider,
            todayProvider = { today },
            zoneProvider = { zone },
            ioDispatcher = ioDispatcher,
            onlineTimeoutMs = onlineTimeoutMs,
        )
    }

    private class FakeTokenStore(initial: SessionTokens?) : TokenStore {
        private val state = MutableStateFlow(initial)
        override val tokens: Flow<SessionTokens?> = state
        override fun current(): SessionTokens? = state.value
        override suspend fun save(tokens: SessionTokens) {
            state.value = tokens
        }
        override suspend fun clear() {
            state.value = null
        }
        override suspend fun replaceIfCurrent(expectedRefreshToken: String, next: SessionTokens): Boolean = false
        override suspend fun clearIfCurrent(expectedRefreshToken: String?): Boolean = false
    }

    @Test
    fun `a long medicine name is shortened but its strength never is`() {
        val oneUnitPerChar = { text: String -> text.length.toFloat() }

        val title = LocalClinicalPdfRenderer.fitMedicationTitle("Metformin hydrochloride phóng thích kéo dài", "500 mg", 30f, oneUnitPerChar)

        assertEquals("Metformin hydrochlor… · 500 mg", title)
        assertTrue(title, title.endsWith("… · 500 mg"))
        assertEquals("Panadol · 500 mg", LocalClinicalPdfRenderer.fitMedicationTitle("Panadol", "500 mg", 30f, oneUnitPerChar))
        assertEquals("Panadol", LocalClinicalPdfRenderer.fitMedicationTitle("Panadol", null, 30f, oneUnitPerChar))
        assertTrue(LocalClinicalPdfRenderer.fitMedicationTitle("Panadol", "x".repeat(40), 30f, oneUnitPerChar).startsWith("Panadol · x"))
    }
}
