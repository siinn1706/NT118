package vn.uit.healthos.feature.coach

import androidx.core.app.NotificationCompat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoachNotificationPolicyTest {

    @Test fun signedInWithoutAppLockShowsEverything() {
        val spec = CoachNotificationPolicy.resolve(signedIn = true, appLockEnabled = false)
        assertTrue(spec.send)
        assertTrue(spec.revealDetails)
        assertFalse(spec.requireActionAuth)
        assertTrue(spec.inlineWrites)
        assertEquals(NotificationCompat.VISIBILITY_PRIVATE, spec.visibility)
    }

    @Test fun appLockHidesDetailsAndRequiresAuthForButtons() {
        val spec = CoachNotificationPolicy.resolve(signedIn = true, appLockEnabled = true)
        assertTrue(spec.send)
        assertFalse(spec.revealDetails)
        assertTrue(spec.requireActionAuth)
        assertFalse("the receiver refuses inline writes under the app lock", spec.inlineWrites)
        assertEquals("generic", CoachNotificationPolicy.text(spec, "generic") { "secret" })
    }

    @Test fun signedOutSendsNothing() {
        assertFalse(CoachNotificationPolicy.resolve(signedIn = false, appLockEnabled = false).send)
        assertFalse(CoachNotificationPolicy.resolve(signedIn = false, appLockEnabled = true).send)
    }

    @Test fun detailedTextIsOnlyBuiltWhenAllowed() {
        val locked = CoachNotificationPolicy.resolve(signedIn = true, appLockEnabled = true)
        var built = false
        CoachNotificationPolicy.text(locked, "generic") { built = true; "secret" }
        assertFalse(built)
        val open = CoachNotificationPolicy.resolve(signedIn = true, appLockEnabled = false)
        assertEquals("secret", CoachNotificationPolicy.text(open, "generic") { "secret" })
    }

    @Test fun everyNotifiableMomentHasAChannelAndOthersHaveNone() {
        NudgePolicy.NOTIFIABLE.forEach { assertTrue(it.name, CoachNotificationPolicy.channelFor(it) != null) }
        CoachMoment.entries.filter { it !in NudgePolicy.NOTIFIABLE }.forEach {
            assertNull(it.name, CoachNotificationPolicy.channelFor(it))
        }
        assertEquals(4, CoachChannel.entries.size)
    }
}
