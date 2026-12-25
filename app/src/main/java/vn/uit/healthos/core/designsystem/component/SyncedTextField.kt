package vn.uit.healthos.core.designsystem.component

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import kotlinx.coroutines.delay

/** How long typing must pause before a text the owner did not accept is replaced by the owner's value. */
private const val SETTLE_MS = 300L

/**
 * Local, synchronous copy of a text field's content for a [value] that comes back late.
 *
 * Screen state lives in a ViewModel flow, so an edit returns to the field a frame or more after it was typed. A plain
 * `BasicTextField(value = ...)` that recomposes in between resets itself to the older text, and the next key press is
 * applied to that older text: the characters typed meanwhile are lost. Here the field edits its own copy and tells
 * late echoes of its own edits apart from values the owner really changed (loaded, cleared or filtered text).
 */
internal class TextFieldSync(initial: String) {
    var field by mutableStateOf(TextFieldValue(initial, TextRange(initial.length)))
        private set

    /** Texts reported to the owner that have not come back yet, oldest first. */
    private val unconfirmed = ArrayDeque<String>()
    private var lastValue = initial

    /** Applies a user edit; true when the text changed and must be reported to the owner. */
    fun onEdit(next: TextFieldValue): Boolean {
        val changed = next.text != field.text
        field = next
        if (changed) unconfirmed.addLast(next.text)
        return changed
    }

    /** Takes the owner's current value; anything but an echo of an earlier edit replaces the local text. */
    fun onValue(value: String) {
        if (value == lastValue) return
        lastValue = value
        val echo = unconfirmed.indexOf(value)
        if (echo >= 0) {
            repeat(echo + 1) { unconfirmed.removeFirst() }
        } else {
            replaceWith(value)
        }
    }

    /** Typing paused and the owner still holds [value]: it filtered or ignored the last edit, so show its text. */
    fun settle(value: String) {
        lastValue = value
        if (value != field.text) replaceWith(value) else unconfirmed.clear()
    }

    private fun replaceWith(text: String) {
        unconfirmed.clear()
        if (text == field.text) return
        val cursorAtEnd = field.selection.end >= field.text.length
        val cursor = if (cursorAtEnd) text.length else field.selection.end.coerceAtMost(text.length)
        field = TextFieldValue(text, TextRange(cursor))
    }
}

/** `BasicTextField` for a [value] hoisted in asynchronous state; see [TextFieldSync]. */
@Composable
internal fun SyncedBasicTextField(
    value: String,
    onValueChange: (String) -> Unit,
    textStyle: TextStyle,
    cursorBrush: Brush,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = false,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    interactionSource: MutableInteractionSource? = null,
    decorationBox: @Composable (text: String, innerTextField: @Composable () -> Unit) -> Unit,
) {
    val sync = remember { TextFieldSync(value) }
    SideEffect { sync.onValue(value) }
    val text = sync.field.text
    LaunchedEffect(text, value) {
        if (text != value) {
            delay(SETTLE_MS)
            sync.settle(value)
        }
    }
    BasicTextField(
        value = sync.field,
        onValueChange = { if (sync.onEdit(it)) onValueChange(it.text) },
        modifier = modifier,
        enabled = enabled,
        readOnly = readOnly,
        textStyle = textStyle,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        singleLine = singleLine,
        minLines = minLines,
        maxLines = maxLines,
        visualTransformation = visualTransformation,
        interactionSource = interactionSource,
        cursorBrush = cursorBrush,
        decorationBox = { inner -> decorationBox(text, inner) },
    )
}
