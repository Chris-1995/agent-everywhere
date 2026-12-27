package de.hohlbein.agenteverywhere.shared.ui

import de.hohlbein.agenteverywhere.shared.Message
import de.hohlbein.agenteverywhere.shared.MarkdownBlock
import de.hohlbein.agenteverywhere.shared.MarkdownControlEvent
import de.hohlbein.agenteverywhere.shared.MarkdownControlState
import de.hohlbein.agenteverywhere.shared.MarkdownInteractiveItem
import de.hohlbein.agenteverywhere.shared.markdownControlPrompt
import de.hohlbein.agenteverywhere.shared.parseMarkdown
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull

class AeChatControlTest {
    @Test
    fun messageKeysTrackIdentityAndContentAndStayStableWhenOlderPagesPrepend() {
        val message = Message(role = "assistant", text = "Pick one", time = 10)
        val newer = Message(role = "user", text = "Next", time = 11)
        assertEquals(
            messageControlStateKey(message),
            messageControlStateKey(message.copy()),
        )
        assertNotEquals(
            messageControlStateKey(message),
            messageControlStateKey(message.copy(text = "Changed")),
        )
        assertNotEquals(
            messageControlStateKey(message),
            messageControlStateKey(message.copy(time = 11)),
        )
        assertNotEquals(
            messageControlStateKey(message),
            messageControlStateKey(message.copy(role = "user")),
        )

        val before = messageItemKeys(listOf(message, newer))
        val afterPrepend = messageItemKeys(
            listOf(Message(role = "user", text = "Older", time = 1), message, newer),
        )
        assertEquals(before, afterPrepend.takeLast(2))
        assertEquals(before, messageItemKeys(listOf(message, newer, Message("user", "Even newer", 12))).take(2))

        val duplicate = message.copy()
        val duplicates = messageItemKeys(listOf(message, duplicate))
        assertNotEquals(duplicates[0], duplicates[1])
    }

    @Test
    fun controlEventsBuildButtonPrompt() {
        val markdown = """
            <div>
              <label><input type="radio" name="pick" value="a"> Alpha</label>
              <label><input type="radio" name="pick" value="b"> Beta</label>
              <input type="text" name="name" placeholder="Name">
              <button type="button">Send</button>
            </div>
        """.trimIndent()
        val items = parseMarkdown(markdown)
            .filterIsInstance<MarkdownBlock.Interactive>().single().items
        val radio = items.filterIsInstance<MarkdownInteractiveItem.Radio>().last()
        val textBox = items.filterIsInstance<MarkdownInteractiveItem.TextBox>().single()
        val button = items.filterIsInstance<MarkdownInteractiveItem.Button>().single()

        var state = MarkdownControlState()
        state = state.apply(MarkdownControlEvent.RadioSelected(radio.group, radio.value))
        state = state.apply(MarkdownControlEvent.TextChanged(textBox.key, "Ada"))
        state = state.apply(MarkdownControlEvent.ButtonPressed(button.key, button.label))

        assertEquals(button.key, state.pressedButton)
        assertEquals("Beta\nName: Ada\nSend", markdownControlPrompt(markdown, state, button.label))
    }

    @Test
    fun imageCacheKeepsRecentEntriesBeyondCapacity() {
        val cache = AeMarkdownImageCache()
        for (index in 0..32) {
            cache.put("https://example.test/$index.png", ImageLoadState.Loading)
        }
        val present = (0..32).count { cache.get("https://example.test/$it.png") != null }
        assertEquals(32, present)
        assertNotNull(cache.get("https://example.test/32.png"))
    }
}
