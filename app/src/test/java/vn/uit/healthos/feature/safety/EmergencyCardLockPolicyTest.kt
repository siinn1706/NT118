package vn.uit.healthos.feature.safety

import org.junit.Assert.assertEquals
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
}
