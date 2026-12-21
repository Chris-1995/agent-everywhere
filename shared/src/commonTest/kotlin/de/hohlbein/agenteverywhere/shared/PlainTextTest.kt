package de.hohlbein.agenteverywhere.shared

import kotlin.test.Test
import kotlin.test.assertEquals

class PlainTextTest {
    @Test
    fun linksKeepTheirLabel() {
        assertEquals(
            "Merged PR #65 into main.",
            markdownToPlainText(
                "Merged [PR #65](https://github.com/Chris-1995/agent-everywhere/pull/65) into " +
                    "`main`.",
            ),
        )
        assertEquals(
            "https://example.test/page",
            markdownToPlainText("[](https://example.test/page)"),
        )
        assertEquals("Read the notes", markdownToPlainText("[Read the notes][doc]"))
        assertEquals("https://example.test/page", markdownToPlainText("<https://example.test/page>"))
        assertEquals("Diagram", markdownToPlainText("![Diagram](https://example.test/diagram.png)"))
    }

    @Test
    fun codeAndEmphasisLoseTheirMarkers() {
        assertEquals(
            "Edit app/src/main/MainActivity.kt and keep foo_bar.md unchanged.",
            markdownToPlainText(
                "Edit `app/src/main/MainActivity.kt` and keep foo_bar.md unchanged.",
            ),
        )
        assertEquals(
            "One bold word, one italic word and one struck word.",
            markdownToPlainText("One **bold** word, one _italic_ word and one ~~struck~~ word."),
        )
        assertEquals(
            "Open __init__.py and Run [a](b) unchanged.",
            markdownToPlainText("Open `__init__.py` and Run `[a](b)` unchanged."),
        )
        val code = markdownToPlainText(
            "Run:\n```\nkubectl get pods -n prod\n```\nDone.",
        )
        assertEquals("Run:\nkubectl get pods -n prod\nDone.", code)
    }

    @Test
    fun blockMarkersBecomePlainText() {
        assertEquals(
            "Title\nQuoted line\n• first\n• second\n1. numbered",
            markdownToPlainText("## Title\n> Quoted line\n- first\n* second\n1. numbered\n---"),
        )
    }
}
