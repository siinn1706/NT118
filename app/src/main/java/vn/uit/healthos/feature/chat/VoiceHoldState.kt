package vn.uit.healthos.feature.chat

enum class VoiceMicMode {
    Idle,
    Holding,
    AwaitingHoldResult,
    ToggleListening,
    AwaitingToggleResult,
}

data class VoiceMicState(
    val mode: VoiceMicMode = VoiceMicMode.Idle,
    val dragCancelled: Boolean = false,
    val partialText: String = "",
    val pendingFinalText: String? = null,
) {
    val isActive: Boolean
        get() = mode != VoiceMicMode.Idle

    val isHolding: Boolean
        get() = mode == VoiceMicMode.Holding

    val isListening: Boolean
        get() = mode == VoiceMicMode.Holding || mode == VoiceMicMode.ToggleListening
}

sealed interface VoiceMicEvent {
    data object PressStart : VoiceMicEvent
    data class DragMoved(val distancePx: Float, val cancelThresholdPx: Float) : VoiceMicEvent
    data object PressReleased : VoiceMicEvent
    data object PressCancelled : VoiceMicEvent
    data object AccessibilityToggle : VoiceMicEvent
    data class PartialResult(val text: String) : VoiceMicEvent
    data class FinalResult(val text: String) : VoiceMicEvent
    data class Error(val errorRes: Int) : VoiceMicEvent

    /** The recognizer finished on its own, possibly without any final result or error callback. */
    data object ListeningEnded : VoiceMicEvent
}

sealed interface VoiceMicEffect {
    data object HapticStart : VoiceMicEffect
    data object StartListening : VoiceMicEffect
    data object StopListening : VoiceMicEffect
    data object CancelListening : VoiceMicEffect
    data class UpdateDraft(val text: String) : VoiceMicEffect
    data object RestoreDraft : VoiceMicEffect
    data class SendTranscript(val text: String) : VoiceMicEffect
    data class ShowError(val errorRes: Int) : VoiceMicEffect
}

data class VoiceMicTransition(
    val state: VoiceMicState,
    val effects: List<VoiceMicEffect> = emptyList(),
)

/**
 * Pure state machine for the chat voice button:
 * - Touch hold starts listening with haptics, dragging past [cancelThresholdPx] cancels, and releasing sends.
 * - TalkBack / switch-access toggle starts and stops dictation into the composer draft without auto-sending.
 * - A recognizer that ends silently (quick tap, empty result) never leaves the button stuck waiting, and a new press
 *   while waiting for a result abandons that result and starts over.
 */
fun reduceVoiceMic(state: VoiceMicState, event: VoiceMicEvent): VoiceMicTransition = when (event) {
    VoiceMicEvent.PressStart -> when (state.mode) {
        VoiceMicMode.Idle -> VoiceMicTransition(
            state = VoiceMicState(mode = VoiceMicMode.Holding),
            effects = listOf(VoiceMicEffect.HapticStart, VoiceMicEffect.StartListening),
        )
        VoiceMicMode.AwaitingHoldResult,
        VoiceMicMode.AwaitingToggleResult,
        -> VoiceMicTransition(
            state = VoiceMicState(mode = VoiceMicMode.Holding),
            effects = listOf(
                VoiceMicEffect.CancelListening,
                VoiceMicEffect.RestoreDraft,
                VoiceMicEffect.HapticStart,
                VoiceMicEffect.StartListening,
            ),
        )
        VoiceMicMode.Holding,
        VoiceMicMode.ToggleListening,
        -> VoiceMicTransition(state)
    }

    is VoiceMicEvent.DragMoved -> when (state.mode) {
        VoiceMicMode.Holding -> {
            val cancelled = event.distancePx >= event.cancelThresholdPx
            VoiceMicTransition(state.copy(dragCancelled = cancelled))
        }
        VoiceMicMode.Idle,
        VoiceMicMode.AwaitingHoldResult,
        VoiceMicMode.ToggleListening,
        VoiceMicMode.AwaitingToggleResult,
        -> VoiceMicTransition(state)
    }

    VoiceMicEvent.PressReleased -> when (state.mode) {
        VoiceMicMode.Holding -> {
            if (state.dragCancelled) {
                VoiceMicTransition(
                    state = VoiceMicState(),
                    effects = listOf(VoiceMicEffect.CancelListening, VoiceMicEffect.RestoreDraft),
                )
            } else if (state.pendingFinalText != null) {
                val transcript = state.pendingFinalText.trim()
                val effect = if (transcript.isNotEmpty()) {
                    VoiceMicEffect.SendTranscript(transcript)
                } else {
                    VoiceMicEffect.RestoreDraft
                }
                VoiceMicTransition(
                    state = VoiceMicState(),
                    effects = listOf(effect),
                )
            } else {
                VoiceMicTransition(
                    state = VoiceMicState(
                        mode = VoiceMicMode.AwaitingHoldResult,
                        partialText = state.partialText,
                    ),
                    effects = listOf(VoiceMicEffect.StopListening),
                )
            }
        }
        VoiceMicMode.Idle,
        VoiceMicMode.AwaitingHoldResult,
        VoiceMicMode.ToggleListening,
        VoiceMicMode.AwaitingToggleResult,
        -> VoiceMicTransition(state)
    }

    VoiceMicEvent.PressCancelled -> when (state.mode) {
        VoiceMicMode.Holding -> VoiceMicTransition(
            state = VoiceMicState(),
            effects = listOf(VoiceMicEffect.CancelListening, VoiceMicEffect.RestoreDraft),
        )
        VoiceMicMode.Idle,
        VoiceMicMode.AwaitingHoldResult,
        VoiceMicMode.ToggleListening,
        VoiceMicMode.AwaitingToggleResult,
        -> VoiceMicTransition(state)
    }

    VoiceMicEvent.AccessibilityToggle -> when (state.mode) {
        VoiceMicMode.Idle -> VoiceMicTransition(
            state = VoiceMicState(mode = VoiceMicMode.ToggleListening),
            effects = listOf(VoiceMicEffect.HapticStart, VoiceMicEffect.StartListening),
        )
        VoiceMicMode.ToggleListening -> VoiceMicTransition(
            state = state.copy(mode = VoiceMicMode.AwaitingToggleResult),
            effects = listOf(VoiceMicEffect.StopListening),
        )
        VoiceMicMode.AwaitingToggleResult -> VoiceMicTransition(
            state = VoiceMicState(),
            effects = listOf(VoiceMicEffect.CancelListening, VoiceMicEffect.RestoreDraft),
        )
        VoiceMicMode.Holding,
        VoiceMicMode.AwaitingHoldResult,
        -> VoiceMicTransition(
            state = VoiceMicState(),
            effects = listOf(VoiceMicEffect.CancelListening, VoiceMicEffect.RestoreDraft),
        )
    }

    is VoiceMicEvent.PartialResult -> when (state.mode) {
        VoiceMicMode.Holding -> {
            if (state.dragCancelled) {
                VoiceMicTransition(state)
            } else {
                VoiceMicTransition(
                    state = state.copy(partialText = event.text),
                    effects = listOf(VoiceMicEffect.UpdateDraft(event.text)),
                )
            }
        }
        VoiceMicMode.AwaitingHoldResult,
        VoiceMicMode.ToggleListening,
        VoiceMicMode.AwaitingToggleResult,
        -> VoiceMicTransition(
            state = state.copy(partialText = event.text),
            effects = listOf(VoiceMicEffect.UpdateDraft(event.text)),
        )
        VoiceMicMode.Idle -> VoiceMicTransition(state)
    }

    is VoiceMicEvent.FinalResult -> when (state.mode) {
        VoiceMicMode.Holding -> {
            if (state.dragCancelled) {
                VoiceMicTransition(state)
            } else {
                val trimmed = event.text.trim()
                VoiceMicTransition(
                    state = state.copy(partialText = trimmed, pendingFinalText = trimmed),
                    effects = listOf(VoiceMicEffect.UpdateDraft(event.text)),
                )
            }
        }
        VoiceMicMode.AwaitingHoldResult -> {
            val transcript = event.text.trim().ifBlank { state.partialText.trim() }
            val effect = if (transcript.isNotEmpty()) {
                VoiceMicEffect.SendTranscript(transcript)
            } else {
                VoiceMicEffect.RestoreDraft
            }
            VoiceMicTransition(state = VoiceMicState(), effects = listOf(effect))
        }
        VoiceMicMode.ToggleListening,
        VoiceMicMode.AwaitingToggleResult,
        -> {
            val transcript = event.text.trim().ifBlank { state.partialText.trim() }
            val effect = if (transcript.isNotEmpty()) {
                VoiceMicEffect.UpdateDraft(transcript)
            } else {
                VoiceMicEffect.RestoreDraft
            }
            VoiceMicTransition(state = VoiceMicState(), effects = listOf(effect))
        }
        VoiceMicMode.Idle -> VoiceMicTransition(state)
    }

    is VoiceMicEvent.Error -> when (state.mode) {
        VoiceMicMode.Holding -> {
            if (state.dragCancelled) {
                VoiceMicTransition(state = VoiceMicState(), effects = listOf(VoiceMicEffect.RestoreDraft))
            } else {
                VoiceMicTransition(
                    state = VoiceMicState(),
                    effects = listOf(VoiceMicEffect.RestoreDraft, VoiceMicEffect.ShowError(event.errorRes)),
                )
            }
        }
        VoiceMicMode.AwaitingHoldResult -> {
            val fallback = state.partialText.trim()
            if (fallback.isNotEmpty()) {
                VoiceMicTransition(
                    state = VoiceMicState(),
                    effects = listOf(VoiceMicEffect.SendTranscript(fallback)),
                )
            } else {
                VoiceMicTransition(
                    state = VoiceMicState(),
                    effects = listOf(VoiceMicEffect.RestoreDraft, VoiceMicEffect.ShowError(event.errorRes)),
                )
            }
        }
        VoiceMicMode.ToggleListening,
        VoiceMicMode.AwaitingToggleResult,
        -> {
            val fallback = state.partialText.trim()
            if (fallback.isNotEmpty()) {
                VoiceMicTransition(
                    state = VoiceMicState(),
                    effects = listOf(VoiceMicEffect.UpdateDraft(fallback)),
                )
            } else {
                VoiceMicTransition(
                    state = VoiceMicState(),
                    effects = listOf(VoiceMicEffect.RestoreDraft, VoiceMicEffect.ShowError(event.errorRes)),
                )
            }
        }
        VoiceMicMode.Idle -> VoiceMicTransition(state)
    }

    VoiceMicEvent.ListeningEnded -> when (state.mode) {
        // The finger is still down: remember what was heard so the release sends it (or restores the draft).
        VoiceMicMode.Holding -> VoiceMicTransition(
            state.copy(pendingFinalText = state.pendingFinalText ?: state.partialText.trim()),
        )
        VoiceMicMode.AwaitingHoldResult -> {
            val fallback = state.partialText.trim()
            val effect = if (fallback.isNotEmpty()) {
                VoiceMicEffect.SendTranscript(fallback)
            } else {
                VoiceMicEffect.RestoreDraft
            }
            VoiceMicTransition(state = VoiceMicState(), effects = listOf(effect))
        }
        VoiceMicMode.ToggleListening,
        VoiceMicMode.AwaitingToggleResult,
        -> {
            val fallback = state.partialText.trim()
            val effect = if (fallback.isNotEmpty()) {
                VoiceMicEffect.UpdateDraft(fallback)
            } else {
                VoiceMicEffect.RestoreDraft
            }
            VoiceMicTransition(state = VoiceMicState(), effects = listOf(effect))
        }
        VoiceMicMode.Idle -> VoiceMicTransition(state)
    }
}
