package vn.uit.healthos.core.designsystem.component

import org.junit.Assert.assertEquals
import org.junit.Test

class OverlayActionGateTest {

    @Test
    fun runsTheActionWhileTheOverlayIsOpen() {
        var runs = 0
        val gated = runWhileOpen({ true }) { runs++ }
        gated()
        assertEquals(1, runs)
    }

    @Test
    fun dropsTheActionOnceTheOverlayIsClosing() {
        var runs = 0
        val gated = runWhileOpen({ false }) { runs++ }
        gated()
        assertEquals(0, runs)
    }

    @Test
    fun aSecondActivationAfterTheActionClosedTheOverlayIsDropped() {
        // Mirrors a confirm button whose action closes the overlay: the open flag is read when the action fires,
        // so a second tap, TalkBack double tap or key press during the close animation does nothing.
        var open = true
        var sends = 0
        val confirm = runWhileOpen({ open }) {
            open = false
            sends++
        }
        confirm()
        confirm()
        assertEquals(1, sends)
    }

    @Test
    fun theOpenFlagIsReadAtActivationNotAtCreation() {
        var open = false
        var runs = 0
        val gated = runWhileOpen({ open }) { runs++ }
        open = true
        gated()
        assertEquals(1, runs)
    }
}
