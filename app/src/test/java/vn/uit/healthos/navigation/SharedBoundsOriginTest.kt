package vn.uit.healthos.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import vn.uit.healthos.core.designsystem.motion.SharedBoundsKey

class SharedBoundsOriginTest {

    @Test
    fun `a freshly pushed screen grows out of the screen under it`() {
        assertEquals("me", sharedBoundsOrigin(saved = null, isTop = true, previousRoute = { "me" }))
    }

    @Test
    fun `a screen revealed by a predictive back keeps the origin remembered for its entry`() {
        // Me -> Leaderboard -> Settings, swiping back: Settings is still on top while the Leaderboard is composed.
        var asked = false
        val origin = sharedBoundsOrigin(saved = "me", isTop = false, previousRoute = { asked = true; "leaderboard" })
        assertEquals("me", origin)
        assertEquals(false, asked)
    }

    @Test
    fun `the remembered origin wins even when the screen is on top again`() {
        assertEquals("home", sharedBoundsOrigin(saved = "home", isTop = true, previousRoute = { "me" }))
    }

    @Test
    fun `a revealed screen without a remembered origin never takes the top of the stack as its origin`() {
        assertNull(sharedBoundsOrigin(saved = null, isTop = false, previousRoute = { "leaderboard" }))
    }

    @Test
    fun `home heart-rate tile maps to its own shared bounds key while quick action crossfades`() {
        val tileTarget = ppgSharedBoundsTarget(fromHeartRateTile = true)
        val quickActionTarget = ppgSharedBoundsTarget(fromHeartRateTile = false)

        val tileKey = sharedBoundsKey(origin = "home", target = tileTarget)
        val quickActionKey = sharedBoundsKey(origin = "home", target = quickActionTarget)
        val meKey = sharedBoundsKey(origin = "me", target = SharedScreens.PPG)

        assertEquals(SharedBoundsKey(origin = "home", target = SharedScreens.PPG_HEART_RATE_TILE), tileKey)
        assertNull(quickActionKey)
        assertEquals(SharedBoundsKey(origin = "me", target = SharedScreens.PPG), meKey)
        assertNotEquals(tileKey, meKey)
    }
}
