package vn.uit.healthos.feature.safety

import org.junit.Assert.assertEquals
import org.junit.Test

class SosCountdownPolicyTest {

    @Test
    fun backCancelsOnlyDuringTheCountdown() {
        assertEquals(SosBackAction.CancelCountdown, sosBackAction(SosPhase.COUNTDOWN))
    }

    @Test
    fun backWhileDispatchingMinimizesInsteadOfTrappingTheUser() {
        assertEquals(SosBackAction.Minimize, sosBackAction(SosPhase.DISPATCHING))
    }

    @Test
    fun backOnTheResultScreenCloses() {
        assertEquals(SosBackAction.Close, sosBackAction(SosPhase.DONE))
        assertEquals(SosBackAction.Close, sosBackAction(SosPhase.CANCELLED))
    }
}
