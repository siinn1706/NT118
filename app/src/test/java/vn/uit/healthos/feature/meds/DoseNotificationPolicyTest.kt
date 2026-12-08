package vn.uit.healthos.feature.meds

import androidx.core.app.NotificationCompat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DoseNotificationPolicyTest {

    @Test
    fun `signed in without app lock reveals dose details and keeps actions unlocked`() {
        val spec = DoseNotificationPolicy.resolve(signedIn = true, appLockEnabled = false)

        assertEquals(NotificationCompat.VISIBILITY_PRIVATE, spec.visibility)
        assertTrue(spec.revealDetails)
        assertFalse(spec.requireActionAuth)
    }

    @Test
    fun `app lock hides dose details and requires authentication on actions`() {
        val spec = DoseNotificationPolicy.resolve(signedIn = true, appLockEnabled = true)

        assertEquals(NotificationCompat.VISIBILITY_PRIVATE, spec.visibility)
        assertFalse(spec.revealDetails)
        assertTrue(spec.requireActionAuth)
    }

    @Test
    fun `signed out hides dose details and requires authentication regardless of app lock`() {
        for (appLock in listOf(false, true)) {
            val spec = DoseNotificationPolicy.resolve(signedIn = false, appLockEnabled = appLock)
            assertEquals(NotificationCompat.VISIBILITY_PRIVATE, spec.visibility)
            assertFalse(spec.revealDetails)
            assertTrue(spec.requireActionAuth)
        }
    }

    @Test
    fun `bodyText skips evaluating detailed drug text when details are hidden`() {
        val hidden = DoseNotificationPolicy.resolve(signedIn = true, appLockEnabled = true)
        var evaluated = false
        val body = DoseNotificationPolicy.bodyText(hidden, genericBody = "Generic") {
            evaluated = true
            "Sertraline 50 mg"
        }

        assertEquals("Generic", body)
        assertFalse(evaluated)

        val visible = DoseNotificationPolicy.resolve(signedIn = true, appLockEnabled = false)
        assertEquals(
            "Sertraline 50 mg",
            DoseNotificationPolicy.bodyText(visible, genericBody = "Generic") { "Sertraline 50 mg" },
        )
    }
}
