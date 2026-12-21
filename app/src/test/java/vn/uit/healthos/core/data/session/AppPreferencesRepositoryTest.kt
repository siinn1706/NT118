package vn.uit.healthos.core.data.session

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.uit.healthos.core.designsystem.theme.ThemeMode
import vn.uit.healthos.testing.InMemoryPreferencesDataStore

class AppPreferencesRepositoryTest {

    private val repository = AppPreferencesRepository(InMemoryPreferencesDataStore())

    @Test fun accountSwitchRestoresTheSmartCoachDefaults() = runBlocking {
        repository.setUsePhoneSleepSchedule(false)
        repository.setCoachNotificationsEnabled(false)
        repository.setCalendarSignalsEnabled(false)

        repository.resetForAccountSwitch()

        val prefs = repository.current()
        assertTrue(prefs.usePhoneSleepSchedule)
        assertTrue(prefs.coachNotificationsEnabled)
        assertTrue(prefs.calendarSignalsEnabled)
    }

    @Test fun accountSwitchStillResetsAppearanceStepsAndLock() = runBlocking {
        repository.setThemeMode(ThemeMode.DARK)
        repository.setDailyGoals(stepGoal = 12_000, waterGoalMl = 2_500)
        repository.setAppLockEnabled(true)

        repository.resetForAccountSwitch()

        val prefs = repository.current()
        assertEquals(ThemeMode.SYSTEM, prefs.themeMode)
        assertEquals(8_000, prefs.stepGoal)
        assertNull(prefs.customStepGoal)
        assertNull(prefs.customWaterGoalMl)
        assertFalse(prefs.appLockEnabled)
    }

    @Test fun accountSwitchKeepsTheLocalDataOwner() = runBlocking {
        repository.setLocalDataOwner("u1")

        repository.resetForAccountSwitch()

        assertEquals("u1", repository.localDataOwner())
    }
}
