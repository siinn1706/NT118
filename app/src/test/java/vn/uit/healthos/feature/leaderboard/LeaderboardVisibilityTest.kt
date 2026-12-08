package vn.uit.healthos.feature.leaderboard

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test
import vn.uit.healthos.core.network.ApiError
import vn.uit.healthos.core.network.ApiResult

class LeaderboardVisibilityTest {

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    @Test
    fun `an unsent change from Settings wins over the stale server value`() = runTest {
        var flushes = 0
        val result = resolveVisibility(
            pending = { "off" },
            flushPending = { flushes++ },
            fetch = { ApiResult.Success("friends") },
        )

        assertEquals(ApiResult.Success("off"), result)
        assertEquals(1, flushes)
    }

    @Test
    fun `once the change is sent the server value is read`() = runTest {
        var pending: String? = "off"
        val result = resolveVisibility(
            pending = { pending },
            flushPending = { pending = null },
            fetch = { ApiResult.Success("off") },
        )

        assertEquals(ApiResult.Success("off"), result)
    }

    @Test
    fun `without a pending change nothing is flushed and errors pass through`() = runTest {
        val offline = ApiResult.Failure(ApiError(ApiError.NETWORK, "offline"))
        var flushes = 0
        val result = resolveVisibility(pending = { null }, flushPending = { flushes++ }, fetch = { offline })

        assertEquals(offline, result)
        assertEquals(0, flushes)
    }

    @Test
    fun `a preferences reply without the field reads as hidden from boards`() {
        val absent = json.decodeFromString(LeaderboardPreferenceDto.serializer(), "{}")
        val nulled = json.decodeFromString(LeaderboardPreferenceDto.serializer(), """{"leaderboard_visibility":null}""")

        assertEquals(LeaderboardUiState.VISIBILITY_OFF, absent.leaderboardVisibility)
        assertEquals(LeaderboardUiState.VISIBILITY_OFF, nulled.leaderboardVisibility)
    }

    @Test
    fun `a stored server value is kept as is`() {
        val dto = json.decodeFromString(LeaderboardPreferenceDto.serializer(), """{"leaderboard_visibility":"friends"}""")

        assertEquals("friends", dto.leaderboardVisibility)
    }
}
