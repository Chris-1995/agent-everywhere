package de.hohlbein.agenteverywhere.shared.ui

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import kotlin.test.Test
import kotlin.test.assertEquals

class ComposerFieldValueTest {
    @Test
    fun keepsPastedTextAndCursorWhenTheHoistedInputMatches() {
        val text = "first line\nsecond line"
        val pasted = TextFieldValue(text = text, selection = TextRange(text.length))

        val synced = composerFieldValue(pasted, text)

        assertEquals(text, synced.text)
        assertEquals(TextRange(text.length), synced.selection)
    }

    @Test
    fun keepsASelectionThatChangedWithoutChangingTheText() {
        val selected = TextFieldValue("hello world", selection = TextRange(0, 5))

        val synced = composerFieldValue(selected, "hello world")

        assertEquals(TextRange(0, 5), synced.selection)
    }

    @Test
    fun movesTheCursorToTheEndForExternalInputChanges() {
        val cleared = composerFieldValue(TextFieldValue("draft", TextRange(2)), "")

        assertEquals("", cleared.text)
        assertEquals(TextRange(0), cleared.selection)

        val restored = composerFieldValue(cleared, "failed draft")

        assertEquals("failed draft", restored.text)
        assertEquals(TextRange("failed draft".length), restored.selection)
    }
}
