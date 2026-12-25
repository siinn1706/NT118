package vn.uit.healthos.core.designsystem.component

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextFieldSyncTest {

    private fun TextFieldSync.type(chars: String) = chars.forEach { char ->
        val text = field.text + char
        onEdit(TextFieldValue(text, TextRange(text.length)))
    }

    @Test
    fun lateEchoesNeverRemoveCharactersTypedMeanwhile() {
        val sync = TextFieldSync("")
        sync.type("sos")
        sync.onValue("s")
        sync.type("-t")
        sync.onValue("so")
        sync.onValue("sos-t")
        sync.type("est")

        assertEquals("sos-test", sync.field.text)
        assertEquals(TextRange(8), sync.field.selection)
    }

    @Test
    fun retypingTheSameTextIsStillRecognisedAsAnEcho() {
        val sync = TextFieldSync("")
        sync.type("a")
        sync.onEdit(TextFieldValue(""))
        sync.type("a")
        sync.type("b")
        sync.onValue("a")

        assertEquals("ab", sync.field.text)
    }

    @Test
    fun ownerChangesReplaceTheText() {
        val sync = TextFieldSync("")
        sync.onValue("loaded")
        assertEquals("loaded", sync.field.text)

        sync.type("!")
        sync.onValue("loaded!")
        sync.onValue("")
        assertEquals("", sync.field.text)
    }

    @Test
    fun filteredTextReplacesTheTypedOne() {
        val sync = TextFieldSync("")
        sync.type("1a2")
        sync.onValue("12")

        assertEquals("12", sync.field.text)
        assertEquals(TextRange(2), sync.field.selection)
    }

    @Test
    fun rejectedEditIsDroppedOnceTypingPauses() {
        val sync = TextFieldSync("123456")
        sync.type("7")
        sync.settle("123456")

        assertEquals("123456", sync.field.text)
    }

    @Test
    fun ownerChangeKeepsACursorInTheMiddle() {
        val sync = TextFieldSync("abcdef")
        sync.onEdit(TextFieldValue("abcdef", TextRange(2)))
        sync.onValue("ABCDEF")

        assertEquals(TextRange(2), sync.field.selection)
    }

    @Test
    fun movingTheCursorIsNotReportedAsAnEdit() {
        val sync = TextFieldSync("abc")
        assertFalse(sync.onEdit(TextFieldValue("abc", TextRange(1))))
        assertTrue(sync.onEdit(TextFieldValue("abcd", TextRange(4))))
    }
}
