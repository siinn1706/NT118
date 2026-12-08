package vn.uit.healthos.feature.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceHoldStateTest {

    @Test
    fun `hold press starts listening with haptic feedback`() {
        val transition = reduceVoiceMic(VoiceMicState(), VoiceMicEvent.PressStart)

        assertEquals(VoiceMicMode.Holding, transition.state.mode)
        assertTrue(transition.state.isListening)
        assertFalse(transition.state.dragCancelled)
        assertEquals(listOf(VoiceMicEffect.HapticStart, VoiceMicEffect.StartListening), transition.effects)
    }

    @Test
    fun `release stops listening and sends final transcript`() {
        val holding = reduceVoiceMic(VoiceMicState(), VoiceMicEvent.PressStart).state
        val withPartial = reduceVoiceMic(holding, VoiceMicEvent.PartialResult("huyết áp")).state
        assertEquals(VoiceMicMode.Holding, withPartial.mode)

        val released = reduceVoiceMic(withPartial, VoiceMicEvent.PressReleased)
        assertEquals(VoiceMicMode.AwaitingHoldResult, released.state.mode)
        assertEquals(listOf(VoiceMicEffect.StopListening), released.effects)

        val finished = reduceVoiceMic(released.state, VoiceMicEvent.FinalResult("huyết áp sáng nay"))
        assertEquals(VoiceMicMode.Idle, finished.state.mode)
        assertEquals(listOf(VoiceMicEffect.SendTranscript("huyết áp sáng nay")), finished.effects)
    }

    @Test
    fun `early final result while holding waits for release to send and still allows drag cancel`() {
        val holding = reduceVoiceMic(VoiceMicState(), VoiceMicEvent.PressStart).state
        val finalizedEarly = reduceVoiceMic(holding, VoiceMicEvent.FinalResult("đau đầu"))

        assertEquals(VoiceMicMode.Holding, finalizedEarly.state.mode)
        assertEquals(listOf(VoiceMicEffect.UpdateDraft("đau đầu")), finalizedEarly.effects)

        val released = reduceVoiceMic(finalizedEarly.state, VoiceMicEvent.PressReleased)
        assertEquals(VoiceMicMode.Idle, released.state.mode)
        assertEquals(listOf(VoiceMicEffect.SendTranscript("đau đầu")), released.effects)

        val draggedAway = reduceVoiceMic(
            finalizedEarly.state,
            VoiceMicEvent.DragMoved(distancePx = 120f, cancelThresholdPx = 100f),
        ).state
        val cancelledRelease = reduceVoiceMic(draggedAway, VoiceMicEvent.PressReleased)
        assertEquals(VoiceMicMode.Idle, cancelledRelease.state.mode)
        assertEquals(listOf(VoiceMicEffect.CancelListening, VoiceMicEffect.RestoreDraft), cancelledRelease.effects)
    }

    @Test
    fun `dragging past cancel threshold cancels on release without sending`() {
        val holding = reduceVoiceMic(VoiceMicState(), VoiceMicEvent.PressStart).state
        val dragged = reduceVoiceMic(
            holding,
            VoiceMicEvent.DragMoved(distancePx = 112f, cancelThresholdPx = 100f),
        )

        assertTrue(dragged.state.dragCancelled)
        assertTrue(dragged.effects.isEmpty())

        val released = reduceVoiceMic(dragged.state, VoiceMicEvent.PressReleased)
        assertEquals(VoiceMicMode.Idle, released.state.mode)
        assertEquals(listOf(VoiceMicEffect.CancelListening, VoiceMicEffect.RestoreDraft), released.effects)
    }

    @Test
    fun `sliding back inside cancel threshold re-arms sending on release`() {
        val holding = reduceVoiceMic(VoiceMicState(), VoiceMicEvent.PressStart).state
        val draggedOut = reduceVoiceMic(
            holding,
            VoiceMicEvent.DragMoved(distancePx = 120f, cancelThresholdPx = 100f),
        ).state
        assertTrue(draggedOut.dragCancelled)

        val draggedBack = reduceVoiceMic(
            draggedOut,
            VoiceMicEvent.DragMoved(distancePx = 20f, cancelThresholdPx = 100f),
        ).state
        assertFalse(draggedBack.dragCancelled)

        val released = reduceVoiceMic(draggedBack, VoiceMicEvent.PressReleased)
        assertEquals(VoiceMicMode.AwaitingHoldResult, released.state.mode)
        assertEquals(listOf(VoiceMicEffect.StopListening), released.effects)
    }

    @Test
    fun `pointer cancel cancels listening and restores draft`() {
        val holding = reduceVoiceMic(VoiceMicState(), VoiceMicEvent.PressStart).state
        val cancelled = reduceVoiceMic(holding, VoiceMicEvent.PressCancelled)

        assertEquals(VoiceMicMode.Idle, cancelled.state.mode)
        assertEquals(listOf(VoiceMicEffect.CancelListening, VoiceMicEffect.RestoreDraft), cancelled.effects)
    }

    @Test
    fun `recognition error after release sends captured partial or reports error`() {
        val holding = reduceVoiceMic(VoiceMicState(), VoiceMicEvent.PressStart).state
        val withPartial = reduceVoiceMic(holding, VoiceMicEvent.PartialResult("nhịp tim")).state
        val awaiting = reduceVoiceMic(withPartial, VoiceMicEvent.PressReleased).state

        val fallback = reduceVoiceMic(awaiting, VoiceMicEvent.Error(errorRes = 42))
        assertEquals(VoiceMicMode.Idle, fallback.state.mode)
        assertEquals(listOf(VoiceMicEffect.SendTranscript("nhịp tim")), fallback.effects)

        val emptyAwaiting = VoiceMicState(mode = VoiceMicMode.AwaitingHoldResult)
        val errored = reduceVoiceMic(emptyAwaiting, VoiceMicEvent.Error(errorRes = 42))
        assertEquals(VoiceMicMode.Idle, errored.state.mode)
        assertEquals(listOf(VoiceMicEffect.RestoreDraft, VoiceMicEffect.ShowError(42)), errored.effects)
    }

    @Test
    fun `accessibility toggle starts and stops into composer draft instead of auto-sending`() {
        val started = reduceVoiceMic(VoiceMicState(), VoiceMicEvent.AccessibilityToggle)
        assertEquals(VoiceMicMode.ToggleListening, started.state.mode)
        assertEquals(listOf(VoiceMicEffect.HapticStart, VoiceMicEffect.StartListening), started.effects)

        val stopped = reduceVoiceMic(started.state, VoiceMicEvent.AccessibilityToggle)
        assertEquals(VoiceMicMode.AwaitingToggleResult, stopped.state.mode)
        assertEquals(listOf(VoiceMicEffect.StopListening), stopped.effects)

        val finished = reduceVoiceMic(stopped.state, VoiceMicEvent.FinalResult("tôi bị chóng mặt"))
        assertEquals(VoiceMicMode.Idle, finished.state.mode)
        assertEquals(listOf(VoiceMicEffect.UpdateDraft("tôi bị chóng mặt")), finished.effects)

        // Pressing toggle again while awaiting cancels cleanly.
        val cancelled = reduceVoiceMic(stopped.state, VoiceMicEvent.AccessibilityToggle)
        assertEquals(VoiceMicMode.Idle, cancelled.state.mode)
        assertEquals(listOf(VoiceMicEffect.CancelListening, VoiceMicEffect.RestoreDraft), cancelled.effects)
    }
}
