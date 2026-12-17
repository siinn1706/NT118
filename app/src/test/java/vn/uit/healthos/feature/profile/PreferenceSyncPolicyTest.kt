package vn.uit.healthos.feature.profile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.uit.healthos.core.designsystem.theme.AccentPreset
import vn.uit.healthos.core.designsystem.theme.BackgroundStyle
import vn.uit.healthos.core.designsystem.theme.ThemeMode

class PreferenceSyncPolicyTest {

    private val server = UserPreferenceDto(
        themeMode = "dark",
        accentColor = AccentPreset.VIOLET.hex,
        appearance = AppearanceDto(background = "solid"),
        leaderboardVisibility = "global",
    )

    @Test
    fun `adopts every server value when nothing is pending`() {
        val adopted = PreferenceSyncPolicy.adopt(server, PendingPreferences())

        assertEquals(ThemeMode.DARK, adopted.themeMode)
        assertEquals(AccentPreset.VIOLET, adopted.accentPreset)
        assertEquals(BackgroundStyle.SOLID, adopted.backgroundStyle)
        assertEquals(LeaderboardVisibility.GLOBAL, adopted.leaderboardVisibility)
    }

    @Test
    fun `a pending local change is never overwritten by the server copy`() {
        val pending = PendingPreferences(accentColor = AccentPreset.ROSE.hex, themeMode = "light")

        val adopted = PreferenceSyncPolicy.adopt(server, pending)

        assertNull(adopted.accentPreset)
        assertNull(adopted.themeMode)
        assertEquals(BackgroundStyle.SOLID, adopted.backgroundStyle)
        assertEquals(LeaderboardVisibility.GLOBAL, adopted.leaderboardVisibility)
    }

    @Test
    fun `an unset or unknown server value keeps the local one`() {
        val adopted = PreferenceSyncPolicy.adopt(
            UserPreferenceDto(themeMode = "sepia", accentColor = null, appearance = null, leaderboardVisibility = "?"),
            PendingPreferences(),
        )

        assertNull(adopted.themeMode)
        assertNull(adopted.accentPreset)
        assertNull(adopted.backgroundStyle)
        assertNull(adopted.leaderboardVisibility)
    }

    @Test
    fun `leaderboard visibility is off until the server or the user says otherwise`() {
        assertEquals(LeaderboardVisibility.OFF, LeaderboardVisibility.Default)
        assertEquals(LeaderboardVisibility.OFF, ProfileUiState().leaderboardVisibility)

        val withoutField = PreferenceSyncPolicy.adopt(UserPreferenceDto(), PendingPreferences())
        assertNull(withoutField.leaderboardVisibility)

        val stored = PreferenceSyncPolicy.adopt(UserPreferenceDto(leaderboardVisibility = "friends"), PendingPreferences())
        assertEquals(LeaderboardVisibility.FRIENDS, stored.leaderboardVisibility)
    }

    @Test
    fun `patch body carries only the pending fields`() {
        assertNull(PreferenceSyncPolicy.patchBody(PendingPreferences()))

        val body = PreferenceSyncPolicy.patchBody(PendingPreferences(background = "soft", leaderboardVisibility = "off"))!!

        assertNull(body.themeMode)
        assertNull(body.accentColor)
        assertEquals("soft", body.appearance?.background)
        assertEquals("off", body.leaderboardVisibility)
    }

    @Test
    fun `a field changed again while the request was in flight stays pending`() {
        val sent = PendingPreferences(accentColor = "#111111", themeMode = "dark")
        val current = PendingPreferences(accentColor = "#222222", themeMode = "dark", background = "soft")

        val remaining = PreferenceSyncPolicy.remainingAfterSent(current, sent)

        assertEquals(PendingPreferences(accentColor = "#222222", background = "soft"), remaining)
        assertTrue(PreferenceSyncPolicy.remainingAfterSent(sent, sent).isEmpty)
    }

    @Test
    fun `api encodings round trip`() {
        ThemeMode.entries.forEach { mode ->
            assertEquals(mode, PreferenceSyncPolicy.themeFromApi(PreferenceSyncPolicy.themeToApi(mode)))
        }
        BackgroundStyle.entries.forEach { style ->
            assertEquals(style, PreferenceSyncPolicy.backgroundFromApi(PreferenceSyncPolicy.backgroundToApi(style)))
        }
        assertEquals("aurora", PreferenceSyncPolicy.backgroundToApi(BackgroundStyle.AURORA))
        LeaderboardVisibility.entries.forEach { visibility ->
            assertEquals(visibility, LeaderboardVisibility.fromApi(visibility.apiValue))
        }
    }

    @Test
    fun `adopts a well formed server sleep schedule and ignores a malformed one`() {
        val good = server.copy(sleepSchedule = SleepScheduleDto(bedtime = "23:30", wakeTime = "06:45"))
        assertEquals(SleepScheduleValue("23:30", "06:45"), PreferenceSyncPolicy.adopt(good, PendingPreferences()).sleepSchedule)

        val bad = server.copy(sleepSchedule = SleepScheduleDto(bedtime = "25:00", wakeTime = "06:45"))
        assertNull(PreferenceSyncPolicy.adopt(bad, PendingPreferences()).sleepSchedule)
        assertNull(PreferenceSyncPolicy.adopt(server, PendingPreferences()).sleepSchedule)
    }

    @Test
    fun `a pending sleep schedule is kept and sent as one body`() {
        val pending = PendingPreferences(sleepSchedule = SleepScheduleValue("23:00", "06:30"))
        val good = server.copy(sleepSchedule = SleepScheduleDto("22:00", "05:00"))

        assertNull(PreferenceSyncPolicy.adopt(good, pending).sleepSchedule)
        assertEquals(
            SleepScheduleDto("23:00", "06:30"),
            PreferenceSyncPolicy.patchBody(pending)?.sleepSchedule,
        )
        assertTrue(PreferenceSyncPolicy.remainingAfterSent(pending, pending).isEmpty)
    }
}
