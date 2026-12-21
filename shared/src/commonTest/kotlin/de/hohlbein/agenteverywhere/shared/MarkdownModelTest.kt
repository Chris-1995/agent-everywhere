package de.hohlbein.agenteverywhere.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class MarkdownModelTest {
    @Test
    fun headingsAndInlineStylesAreParsed() {
        val blocks = parseMarkdown(
            "# Title\n\n" +
                "Some **bold** and *italic* and `code` and " +
                "[link](https://example.test/x) and ~~strike~~.",
        )

        assertEquals(listOf(1), blocks.filterIsInstance<MarkdownBlock.Heading>().map { it.level })
        assertEquals(
            "Title",
            markdownInlineText(blocks.filterIsInstance<MarkdownBlock.Heading>().single().inlines),
        )
        val inlines = blocks.filterIsInstance<MarkdownBlock.Paragraph>().single().inlines
        assertTrue(inlines.any { it is MarkdownInline.Text && it.text == "bold" && it.bold })
        assertTrue(inlines.any { it is MarkdownInline.Text && it.text == "italic" && it.italic })
        assertTrue(inlines.any { it is MarkdownInline.Text && it.text == "code" && it.code })
        assertTrue(inlines.any { it is MarkdownInline.Text && it.text == "strike" && it.strike })
        val link = inlines.filterIsInstance<MarkdownInline.Link>().single()
        assertEquals("https://example.test/x", link.url)
        assertEquals("link", markdownInlineText(link.children))
    }

    @Test
    fun listsKeepNestingAndStartNumber() {
        val blocks = parseMarkdown(
            "- one\n- two\n  - nested\n\n" +
                "3. third\n4. fourth",
        )

        val lists = blocks.filterIsInstance<MarkdownBlock.ListBlock>()
        assertEquals(2, lists.size)
        assertFalse(lists[0].ordered)
        assertEquals(2, lists[0].items.size)
        val nested = lists[0].items[1].filterIsInstance<MarkdownBlock.ListBlock>().single()
        assertEquals("nested", markdownInlineText(nested.items.single().filterIsInstance<MarkdownBlock.Paragraph>().single().inlines))
        assertTrue(lists[1].ordered)
        assertEquals(3, lists[1].start)
        assertEquals(2, lists[1].items.size)
    }

    @Test
    fun taskListItemsKeepCheckedState() {
        val list = parseMarkdown("- [x] done\n- [ ] open")
            .filterIsInstance<MarkdownBlock.ListBlock>()
            .single()

        val items = list.items.map { item ->
            markdownInlineText(item.filterIsInstance<MarkdownBlock.Paragraph>().single().inlines)
        }
        assertEquals(listOf("[x] done", "[ ] open"), items)
        assertNotEquals(items[0], items[1])

        val preview = markdownInlineText(markdownPreviewInlines("- [x] done\n- [ ] open"))
        assertTrue(preview.contains("[x] done"))
        assertTrue(preview.contains("[ ] open"))
    }

    @Test
    fun blockQuoteAndFencedCodeBlockAreParsed() {
        val blocks = parseMarkdown(
            "> quoted\n> line two\n\n" +
                "```kotlin\nval x = 1\nval y = 2\n```",
        )

        val quote = blocks.filterIsInstance<MarkdownBlock.Quote>().single()
        assertEquals(
            "quoted\nline two",
            markdownInlineText(quote.blocks.filterIsInstance<MarkdownBlock.Paragraph>().single().inlines),
        )
        val code = blocks.filterIsInstance<MarkdownBlock.CodeBlock>().single()
        assertEquals("kotlin", code.language)
        assertEquals("val x = 1\nval y = 2", code.code)
    }

    @Test
    fun tableKeepsCellsAndAlignments() {
        val blocks = parseMarkdown(
            "| Name | Value |\n" +
                "| --- | :---: |\n" +
                "| one | two |\n" +
                "| a long cell | **b** |",
        )

        val table = blocks.filterIsInstance<MarkdownBlock.Table>().single()
        assertEquals(listOf("Name", "Value"), table.header.map(::markdownInlineText))
        assertEquals(2, table.rows.size)
        assertEquals(listOf("one", "two"), table.rows[0].map(::markdownInlineText))
        assertEquals(listOf("a long cell", "b"), table.rows[1].map(::markdownInlineText))
        assertTrue(table.rows[1][1].single() is MarkdownInline.Text && (table.rows[1][1].single() as MarkdownInline.Text).bold)
        assertEquals(listOf(MarkdownAlign.DEFAULT, MarkdownAlign.CENTER), table.alignments)
    }

    @Test
    fun emptyLabelsAndReferenceLinksKeepTheirTargets() {
        val blocks = parseMarkdown(
            "[](https://example.test/page) and <https://example.test/auto> and [Read the notes][doc]\n\n" +
                "[doc]: https://example.test/doc",
        )

        val links = blocks.filterIsInstance<MarkdownBlock.Paragraph>().single().inlines
            .filterIsInstance<MarkdownInline.Link>()
        assertEquals(
            listOf(
                "https://example.test/page",
                "https://example.test/auto",
                "https://example.test/doc",
            ),
            links.map { it.url },
        )
        assertEquals("https://example.test/page", markdownInlineText(links[0].children))
        assertEquals("Read the notes", markdownInlineText(links[2].children))
    }

    @Test
    fun partialMarkdownStillParsesWhileStreaming() {
        val blocks = parseMarkdown(
            "## Plan\n\n- **one**\n\n```kotlin\nval x = 1\nmore",
        )

        assertEquals(2, blocks.filterIsInstance<MarkdownBlock.Heading>().single().level)
        val list = blocks.filterIsInstance<MarkdownBlock.ListBlock>().single()
        val item = list.items.single().filterIsInstance<MarkdownBlock.Paragraph>().single().inlines.single()
        assertTrue(item is MarkdownInline.Text && item.text == "one" && item.bold)
        val code = blocks.filterIsInstance<MarkdownBlock.CodeBlock>().single()
        assertEquals("kotlin", code.language)
        assertEquals("val x = 1\nmore", code.code)

        val partialEmphasis = parseMarkdown("Partial **bold and [unfinished")
        assertTrue(partialEmphasis.isNotEmpty())
        assertTrue(markdownInlineText(partialEmphasis.filterIsInstance<MarkdownBlock.Paragraph>().single().inlines).contains("Partial"))
    }

    @Test
    fun punctuationQuotesAndAngleBracketsAreKept() {
        val blocks = parseMarkdown(
            "Note: check this! (see output) and a < b > c, \"quoted\" and 'single'.",
        )
        assertEquals(
            "Note: check this! (see output) and a < b > c, \"quoted\" and 'single'.",
            markdownInlineText(blocks.filterIsInstance<MarkdownBlock.Paragraph>().single().inlines),
        )
    }

    @Test
    fun escapesAndEntitiesAreDecoded() {
        val blocks = parseMarkdown("escaped \\*not italic\\* and &amp; &lt;tag&gt; &#65;")
        assertEquals(
            "escaped *not italic* and & <tag> A",
            markdownInlineText(blocks.filterIsInstance<MarkdownBlock.Paragraph>().single().inlines),
        )
    }

    @Test
    fun unclosedMarkersRenderLiterally() {
        val blocks = parseMarkdown("Partial **bold and [unfinished `code")
        assertEquals(
            "Partial **bold and [unfinished `code",
            markdownInlineText(blocks.filterIsInstance<MarkdownBlock.Paragraph>().single().inlines),
        )
    }

    @Test
    fun unresolvedReferenceLinksKeepTheirBrackets() {
        val blocks = parseMarkdown("Use [optional] flag and TODO: [x] done")
        assertEquals(
            "Use [optional] flag and TODO: [x] done",
            markdownInlineText(blocks.filterIsInstance<MarkdownBlock.Paragraph>().single().inlines),
        )

        val full = parseMarkdown("Read [the notes][missing] now")
        assertEquals(
            "Read [the notes][missing] now",
            markdownInlineText(full.filterIsInstance<MarkdownBlock.Paragraph>().single().inlines),
        )
    }

    @Test
    fun hardLineBreakAddsOneNewline() {
        val blocks = parseMarkdown("line one  \nline two")
        assertEquals(
            "line one\nline two",
            markdownInlineText(blocks.filterIsInstance<MarkdownBlock.Paragraph>().single().inlines),
        )
    }

    @Test
    fun previewInlinesFlattenToOneLineAndKeepFormatting() {
        val inlines = markdownPreviewInlines(
            "Merged [PR #65](https://example.test/pull/65)\n" +
                "into **`main`** with `app/src/main/MainActivity.kt`",
        )

        assertEquals("Merged PR #65 into main with app/src/main/MainActivity.kt", markdownInlineText(inlines))
        assertTrue(inlines.any { it is MarkdownInline.Link && it.url == "https://example.test/pull/65" })
        assertTrue(inlines.any { it is MarkdownInline.Text && it.bold && it.code && it.text == "main" })
        assertNotNull(inlines.firstOrNull())
    }

    @Test
    fun angleBracketAndEscapedLinkDestinationsAreNormalized() {
        val blocks = parseMarkdown(
            "[Docs](<https://example.test/a>) " +
                "[Titled](<https://example.test/b> \"Title\") " +
                "[Escaped](https://example.test/a\\(b\\)) " +
                "[Query](https://a.test/?a=1&amp;b=2)",
        )

        val links = blocks.filterIsInstance<MarkdownBlock.Paragraph>().single().inlines
            .filterIsInstance<MarkdownInline.Link>()
        assertEquals(
            listOf(
                "https://example.test/a",
                "https://example.test/b",
                "https://example.test/a(b)",
                "https://a.test/?a=1&b=2",
            ),
            links.map { it.url },
        )
        assertEquals(
            listOf("Docs", "Titled", "Escaped", "Query"),
            links.map { markdownInlineText(it.children) },
        )
    }

    @Test
    fun alertBlockquoteKeepsItsBody() {
        val note = parseMarkdown("> [!NOTE]\n> alert body")
        val noteQuote = note.filterIsInstance<MarkdownBlock.Quote>().single()
        assertEquals(
            "alert body",
            markdownInlineText(noteQuote.blocks.filterIsInstance<MarkdownBlock.Paragraph>().single().inlines),
        )

        val warning = parseMarkdown("> [!WARNING]\n> Bridge is down")
        val warningQuote = warning.filterIsInstance<MarkdownBlock.Quote>().single()
        assertEquals(
            "Bridge is down",
            markdownInlineText(warningQuote.blocks.filterIsInstance<MarkdownBlock.Paragraph>().single().inlines),
        )
    }

    @Test
    fun blockQuoteContinuationWithoutSpaceKeepsFollowingSpaces() {
        val first = parseMarkdown("> a\n>b *c* d")
        val firstQuote = first.filterIsInstance<MarkdownBlock.Quote>().single()
        val firstInlines = firstQuote.blocks.filterIsInstance<MarkdownBlock.Paragraph>().single().inlines
        assertEquals("a\nb c d", markdownInlineText(firstInlines))
        assertTrue(firstInlines.any { it is MarkdownInline.Text && it.text == "c" && it.italic })

        val second = parseMarkdown("> a\n>**b** c")
        val secondQuote = second.filterIsInstance<MarkdownBlock.Quote>().single()
        val secondInlines = secondQuote.blocks.filterIsInstance<MarkdownBlock.Paragraph>().single().inlines
        assertEquals("a\nb c", markdownInlineText(secondInlines))
        assertTrue(secondInlines.any { it is MarkdownInline.Text && it.text == "b" && it.bold })
    }

    @Test
    fun emailAutolinksBecomeMailtoLinks() {
        val blocks = parseMarkdown("Mail <user@example.test> now")
        val inlines = blocks.filterIsInstance<MarkdownBlock.Paragraph>().single().inlines
        val link = inlines.filterIsInstance<MarkdownInline.Link>().single()
        assertEquals("mailto:user@example.test", link.url)
        assertEquals("user@example.test", markdownInlineText(link.children))
        assertEquals("Mail user@example.test now", markdownInlineText(inlines))
    }
}
