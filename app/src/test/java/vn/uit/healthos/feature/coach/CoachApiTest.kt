package vn.uit.healthos.feature.coach

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import vn.uit.healthos.feature.climate.OutdoorWarning
import java.time.LocalDate
import java.time.ZoneId

class CoachApiTest {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true }
    private lateinit var server: MockWebServer
    private lateinit var api: CoachApi

    @Before fun setUp() {
        server = MockWebServer().also { it.start() }
        api = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(CoachApi::class.java)
    }

    @After fun tearDown() = server.shutdown()

    private fun request(facts: CoachFacts = CoachFacts()) = CoachNudgeRequestDto(
        moment = CoachMoment.HYDRATION_GAP,
        locale = "vi",
        localDatetime = "2026-12-14T10:00:00+07:00",
        validUntil = "2026-12-14T11:00:00+07:00",
        facts = facts,
    )

    @Test fun parsesServerReply() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """{"data":{"moment":"HYDRATION_GAP","title":"Uống nước nào","body":"Một cốc nhé.","action":"log_water",""" +
                    """"source":"ai","expires_at":"2026-12-14T11:00:00+07:00","disclaimer":"Không phải lời khuyên y tế."}}""",
            ),
        )
        val data = api.nudge(request()).data
        assertEquals(CoachMoment.HYDRATION_GAP, data.moment)
        assertEquals("ai", data.source)
        assertEquals(CoachAction.LOG_WATER, CoachAction.fromWire(data.action))
    }

    @Test fun requestBodyUsesSnakeCaseAndOffsetTimes() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"data":{"moment":"STEADY","title":"a","body":"b"}}"""))
        api.nudge(request(CoachFacts(minutesSinceWater = 130, waterMl = 500)))
        val body = server.takeRequest().body.readUtf8()
        assertTrue(body, body.contains("\"local_datetime\":\"2026-12-14T10:00:00+07:00\""))
        assertTrue(body, body.contains("\"valid_until\""))
        assertTrue(body, body.contains("\"minutes_since_water\":130"))
        assertTrue(body, body.contains("\"locale\":\"vi\""))
    }

    @Test fun eventTitleNeverReachesTheRequestBody() = runBlocking {
        val title = "SECRET-TITLE-123 thi cuối kỳ"
        val zone = ZoneId.of("Asia/Ho_Chi_Minh")
        val now = LocalDate.of(2026, 12, 14).atTime(9, 0).atZone(zone)
        val kind = EventKindClassifier.classify(title)
        val ctx = CoachContext(
            now = now, stepsToday = 1_000, stepGoal = 8_000, kcalIn = 300.0, kcalTarget = 2_000,
            waterMl = 500, waterTargetMl = 2_000, lastWaterAtMs = null, serverWaterAhead = false,
            mealsLoggedToday = emptySet(), mealsKnown = true, apparentTempC = null,
            outdoorWarning = OutdoorWarning.NONE,
            nextEvent = CalendarEventSignal(kind, startsInMin = 60, durationMin = 90),
            sleepWindow = SleepWindow.Default,
        )
        val pick = CoachMomentSelector.select(ctx)
        server.enqueue(MockResponse().setBody("""{"data":{"moment":"STEADY","title":"a","body":"b"}}"""))
        api.nudge(request(pick.facts).copy(moment = pick.moment))
        val body = server.takeRequest().body.readUtf8()
        assertFalse(body, body.contains("SECRET-TITLE-123"))
        assertTrue(body, body.contains("event_kind"))
    }
}
