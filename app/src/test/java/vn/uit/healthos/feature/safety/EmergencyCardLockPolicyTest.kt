package vn.uit.healthos.feature.safety

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.uit.healthos.feature.safety.card.EmergencyCardLockAction
import vn.uit.healthos.feature.safety.card.EmergencyCardLockPolicy

class EmergencyCardLockPolicyTest {

    @Test
    fun `locked keyguard requests unlock when lock-screen setting is off`() {
        assertEquals(
            EmergencyCardLockAction.REQUEST_UNLOCK,
            EmergencyCardLockPolicy.decide(showWhenLockedEnabled = false, isKeyguardLocked = true),
        )
        assertEquals(
            EmergencyCardLockAction.REQUEST_UNLOCK,
            EmergencyCardLockPolicy.decide(
                showWhenLockedEnabled = SafetyLocalState().showCardOnLockScreen,
                isKeyguardLocked = true,
            ),
        )
    }

    @Test
    fun `locked keyguard shows card directly when lock-screen setting is on`() {
        assertEquals(
            EmergencyCardLockAction.SHOW,
            EmergencyCardLockPolicy.decide(showWhenLockedEnabled = true, isKeyguardLocked = true),
        )
    }

    @Test
    fun `unlocked keyguard shows card regardless of lock-screen setting`() {
        assertEquals(
            EmergencyCardLockAction.SHOW,
            EmergencyCardLockPolicy.decide(showWhenLockedEnabled = false, isKeyguardLocked = false),
        )
        assertEquals(
            EmergencyCardLockAction.SHOW,
            EmergencyCardLockPolicy.decide(showWhenLockedEnabled = true, isKeyguardLocked = false),
        )
    }

    @Test
    fun `unlocked keyguard with app lock enabled and lock-screen display off requires app lock and FLAG_SECURE`() {
        assertEquals(
            EmergencyCardLockAction.REQUIRE_APP_LOCK,
            EmergencyCardLockPolicy.decide(
                showWhenLockedEnabled = false,
                isKeyguardLocked = false,
                appLockEnabled = true,
            ),
        )
        assertTrue(EmergencyCardLockPolicy.shouldUseFlagSecure(showWhenLockedEnabled = false, appLockEnabled = true))
    }

    @Test
    fun `showWhenLocked opt-in bypasses app lock and FLAG_SECURE`() {
        assertEquals(
            EmergencyCardLockAction.SHOW,
            EmergencyCardLockPolicy.decide(
                showWhenLockedEnabled = true,
                isKeyguardLocked = false,
                appLockEnabled = true,
            ),
        )
        assertEquals(
            EmergencyCardLockAction.SHOW,
            EmergencyCardLockPolicy.decide(
                showWhenLockedEnabled = true,
                isKeyguardLocked = true,
                appLockEnabled = true,
            ),
        )
        assertFalse(EmergencyCardLockPolicy.shouldUseFlagSecure(showWhenLockedEnabled = true, appLockEnabled = true))
    }

    @Test
    fun `warm resume relocks card when app lock engages and lock-screen opt-in is off`() {
        assertTrue(
            EmergencyCardLockPolicy.shouldRelock(
                showWhenLockedEnabled = false,
                appLockEnabled = true,
                isAppLocked = true,
            ),
        )
        assertEquals(
            EmergencyCardLockAction.REQUIRE_APP_LOCK,
            EmergencyCardLockPolicy.decideOnResume(
                showWhenLockedEnabled = false,
                isKeyguardLocked = false,
                appLockEnabled = true,
                isAppLocked = true,
                currentlyUnlocked = true,
            ),
        )
    }

    @Test
    fun `warm resume keeps card unlocked while app lock is not engaged`() {
        assertFalse(
            EmergencyCardLockPolicy.shouldRelock(
                showWhenLockedEnabled = false,
                appLockEnabled = true,
                isAppLocked = false,
            ),
        )
        assertEquals(
            EmergencyCardLockAction.SHOW,
            EmergencyCardLockPolicy.decideOnResume(
                showWhenLockedEnabled = false,
                isKeyguardLocked = false,
                appLockEnabled = true,
                isAppLocked = false,
                currentlyUnlocked = true,
            ),
        )
    }

    @Test
    fun `initial start with app lock enabled still requires authentication before unlocking`() {
        assertEquals(
            EmergencyCardLockAction.REQUIRE_APP_LOCK,
            EmergencyCardLockPolicy.decideOnResume(
                showWhenLockedEnabled = false,
                isKeyguardLocked = false,
                appLockEnabled = true,
                isAppLocked = false,
                currentlyUnlocked = false,
            ),
        )
    }

    @Test
    fun `warm resume respects showWhenLocked opt-in and locked keyguard`() {
        assertFalse(
            EmergencyCardLockPolicy.shouldRelock(
                showWhenLockedEnabled = true,
                appLockEnabled = true,
                isAppLocked = true,
                isKeyguardLocked = true,
            ),
        )
        assertEquals(
            EmergencyCardLockAction.SHOW,
            EmergencyCardLockPolicy.decideOnResume(
                showWhenLockedEnabled = true,
                isKeyguardLocked = true,
                appLockEnabled = true,
                isAppLocked = true,
                currentlyUnlocked = false,
            ),
        )
        assertTrue(
            EmergencyCardLockPolicy.shouldRelock(
                showWhenLockedEnabled = false,
                appLockEnabled = false,
                isAppLocked = false,
                isKeyguardLocked = true,
            ),
        )
        assertEquals(
            EmergencyCardLockAction.REQUEST_UNLOCK,
            EmergencyCardLockPolicy.decideOnResume(
                showWhenLockedEnabled = false,
                isKeyguardLocked = true,
                appLockEnabled = true,
                isAppLocked = false,
                currentlyUnlocked = true,
            ),
        )
    }

    @Test
    fun `offline QR shareUrl is hidden once expiresAt passes`() {
        val now = 1_700_000_000_000L
        assertNull(activeShareUrl("https://healthos.app/e/abc", expiresAtMs = now, nowMs = now))
        assertNull(activeShareUrl("https://healthos.app/e/abc", expiresAtMs = now - 1L, nowMs = now))
        assertEquals(
            "https://healthos.app/e/abc",
            activeShareUrl("https://healthos.app/e/abc", expiresAtMs = now + 60_000L, nowMs = now),
        )
        assertEquals(
            "https://healthos.app/e/abc",
            activeShareUrl("https://healthos.app/e/abc", expiresAtMs = null, nowMs = now),
        )
        assertNull(activeShareUrl("   ", expiresAtMs = now + 60_000L, nowMs = now))
    }
}
