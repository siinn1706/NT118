package vn.uit.healthos.core.designsystem.component

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics

/**
 * Makes a closing platter or dialog inert while its close morph plays, so none of its actions can fire a second time:
 * - the first touch is taken before any child sees it;
 * - key events are swallowed before they reach a focused child (a hardware-keyboard Enter on a button);
 * - the panel and its children leave the semantics tree, so TalkBack can neither read nor activate them;
 * - the panel itself can no longer take focus.
 * While [active] it changes nothing.
 */
internal fun Modifier.inertWhileClosing(active: Boolean): Modifier =
    if (active) {
        this
    } else {
        this
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial).consume()
                }
            }
            .onPreviewKeyEvent { true }
            .focusProperties { canFocus = false }
            .clearAndSetSemantics {}
    }
