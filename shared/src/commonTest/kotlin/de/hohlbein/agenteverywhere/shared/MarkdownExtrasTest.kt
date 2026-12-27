package de.hohlbein.agenteverywhere.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class MarkdownExtrasTest {
    @Test
    fun imagesParseAndKeepAltText() {
        val blocks = parseMarkdown(
            "Before ![Diagram](https://example.test/diagram.png) after",
        )
        val inlines = blocks.filterIsInstance<MarkdownBlock.Paragraph>().single().inlines
        val image = inlines.filterIsInstance<MarkdownInline.Image>().single()
        assertEquals("https://example.test/diagram.png", image.url)
        assertEquals("Diagram", image.alt)
        assertEquals("Before Diagram after", markdownInlineText(inlines))
        assertEquals(
            "Diagram",
            markdownInlineText(markdownPreviewInlines("![Diagram](https://example.test/diagram.png)")),
        )
    }

    @Test
    fun inlineSvgParsesShapesStylesAndTransforms() {
        val blocks = parseMarkdown(
            """
            <svg viewBox="0 0 320 120" width="320" height="120" aria-label="Bars">
              <g transform="translate(10 0) scale(2)">
                <rect x="20" y="60" width="50" height="45" fill="#125e8a" rx="6"></rect>
                <circle cx="10" cy="20" r="4" fill="currentColor"></circle>
              </g>
              <text x="45" y="112" text-anchor="middle" font-size="11" fill="currentColor">A</text>
              <path d="M0 0 L10 10 Z" fill="none" stroke="#ff0000" stroke-width="2"></path>
            </svg>
            """.trimIndent(),
        )

        val svg = blocks.filterIsInstance<MarkdownBlock.Svg>().single().graphic
        assertNotNull(svg.viewBox)
        assertEquals(320f, svg.viewBox!!.width)
        assertEquals("Bars", svg.title)
        assertTrue(svg.aspectRatio > 2.6f && svg.aspectRatio < 2.7f)

        val group = svg.nodes.filterIsInstance<SvgNode.Group>().single()
        assertEquals(10f, group.transform.translateX)
        assertEquals(2f, group.transform.scaleX)
        val rect = group.children.filterIsInstance<SvgNode.Rect>().single()
        assertEquals("#125e8a", rect.style.fill)
        assertEquals(6f, rect.rx)
        val circle = group.children.filterIsInstance<SvgNode.Circle>().single()
        assertEquals("currentColor", circle.style.fill)

        val text = svg.nodes.filterIsInstance<SvgNode.Text>().single()
        assertEquals("A", text.text)
        assertEquals(SvgTextAnchor.MIDDLE, text.style.textAnchor)
        assertEquals(11f, text.style.fontSize)

        val path = svg.nodes.filterIsInstance<SvgNode.Path>().single()
        assertEquals("M0 0 L10 10 Z", path.data)
        assertEquals("#ff0000", path.style.stroke)
        assertEquals(2f, path.style.strokeWidth)
        assertTrue(path.style.fill == null)
    }

    @Test
    fun singleLineSvgInParagraphParsesAsSvgBlock() {
        val blocks = parseMarkdown(
            "<svg viewBox=\"0 0 10 10\"><circle cx=\"5\" cy=\"5\" r=\"4\"/></svg>",
        )
        val svg = blocks.filterIsInstance<MarkdownBlock.Svg>().single().graphic
        val circle = svg.nodes.filterIsInstance<SvgNode.Circle>().single()
        assertEquals(5f, circle.cx)
        assertEquals(4f, circle.r)

        val wrapped = parseMarkdown(
            "<div class=\"svg-box\"><svg viewBox=\"0 0 4 4\"><rect width=\"4\" height=\"4\" fill=\"#125e8a\"/></svg></div>",
        )
        val rect = wrapped.filterIsInstance<MarkdownBlock.Svg>().single().graphic.nodes
            .filterIsInstance<SvgNode.Rect>().single()
        assertEquals("#125e8a", rect.style.fill)
    }

    @Test
    fun interactiveHtmlParsesControls() {
        val blocks = parseMarkdown(
            """
            <div class="form-demo">
              <div class="muted">Choose one:</div>
              <label><input type="radio" name="demo" checked> Option A</label>
              <label><input type="radio" name="demo" value="b"> Option B</label>
              <input type="text" name="note" placeholder="Short input">
              <textarea name="details" placeholder="More"></textarea>
              <button class="primary" type="button">Absenden</button>
              <button type="button">Zurück</button>
            </div>
            """.trimIndent(),
        )

        val items = blocks.filterIsInstance<MarkdownBlock.Interactive>().single().items
        assertTrue(items.any { it is MarkdownInteractiveItem.Text && it.text == "Choose one:" })

        val radios = items.filterIsInstance<MarkdownInteractiveItem.Radio>()
        assertEquals(2, radios.size)
        assertEquals("demo", radios[0].group)
        assertEquals("Option A", radios[0].label)
        assertEquals("Option A", radios[0].value)
        assertTrue(radios[0].checked)
        assertFalse(radios[1].checked)
        assertEquals("b", radios[1].value)
        assertEquals("Option B", radios[1].label)

        val textBoxes = items.filterIsInstance<MarkdownInteractiveItem.TextBox>()
        assertEquals(2, textBoxes.size)
        assertEquals("note", textBoxes[0].key)
        assertEquals("Short input", textBoxes[0].placeholder)
        assertFalse(textBoxes[0].multiline)
        assertEquals("details", textBoxes[1].key)
        assertTrue(textBoxes[1].multiline)

        val buttons = items.filterIsInstance<MarkdownInteractiveItem.Button>()
        assertEquals(2, buttons.size)
        assertEquals("Absenden", buttons[0].label)
        assertTrue(buttons[0].primary)
        assertEquals("Zurück", buttons[1].label)
        assertFalse(buttons[1].primary)
    }

    @Test
    fun controlStateTracksInteraction() {
        var state = MarkdownControlState()
        assertTrue(state.isRadioSelected("demo", "Option A", defaultChecked = true))
        assertFalse(state.isRadioSelected("demo", "Option B", defaultChecked = false))
        assertEquals("initial", state.textValue("note", "initial"))

        state = state.apply(MarkdownControlEvent.RadioSelected("demo", "Option B"))
        assertFalse(state.isRadioSelected("demo", "Option A", defaultChecked = true))
        assertTrue(state.isRadioSelected("demo", "Option B", defaultChecked = true))

        state = state.apply(MarkdownControlEvent.TextChanged("note", "hello"))
        assertEquals("hello", state.textValue("note", "initial"))

        state = state.apply(MarkdownControlEvent.ButtonPressed("submit", "Absenden"))
        assertEquals("submit", state.pressedButton)
    }

    @Test
    fun codeSpanAndProseHtmlMentionsStayMarkdownText() {
        val code = parseMarkdown("Use `<button>Submit</button>` to add a button.")
        assertTrue(code.none { it is MarkdownBlock.Interactive })
        assertEquals(
            "Use <button>Submit</button> to add a button.",
            markdownInlineText(code.filterIsInstance<MarkdownBlock.Paragraph>().single().inlines),
        )

        val svgCode = parseMarkdown(
            "Inline `<svg viewBox=\"0 0 10 10\"><rect/></svg>` draws a box.",
        )
        assertTrue(svgCode.none { it is MarkdownBlock.Svg })
        assertEquals(
            "Inline <svg viewBox=\"0 0 10 10\"><rect/></svg> draws a box.",
            markdownInlineText(svgCode.filterIsInstance<MarkdownBlock.Paragraph>().single().inlines),
        )

        val prose = parseMarkdown("Use <button>Submit</button> to add a button.")
        assertTrue(prose.none { it is MarkdownBlock.Interactive })
        assertEquals(
            "Use <button>Submit</button> to add a button.",
            markdownInlineText(prose.filterIsInstance<MarkdownBlock.Paragraph>().single().inlines),
        )
    }

    @Test
    fun proseAndMultipleSvgsInOneParagraphArePreserved() {
        val blocks = parseMarkdown(
            "Here is the chart: <svg viewBox=\"0 0 10 10\"><circle cx=\"5\" cy=\"5\" r=\"4\"/></svg> thanks",
        )
        assertEquals(1, blocks.filterIsInstance<MarkdownBlock.Svg>().size)
        assertEquals(
            listOf("Here is the chart:", "thanks"),
            blocks.filterIsInstance<MarkdownBlock.Paragraph>()
                .map { markdownInlineText(it.inlines) },
        )

        val two = parseMarkdown(
            "<svg viewBox=\"0 0 2 2\"><rect width=\"1\" height=\"1\"/></svg> and " +
                "<svg viewBox=\"0 0 4 4\"><rect width=\"4\" height=\"4\"/></svg>",
        )
        assertEquals(2, two.filterIsInstance<MarkdownBlock.Svg>().size)
        assertEquals(
            listOf("and"),
            two.filterIsInstance<MarkdownBlock.Paragraph>().map { markdownInlineText(it.inlines) },
        )
    }

    @Test
    fun interactiveBlocksInOneMessageGetDistinctKeys() {
        val blocks = parseMarkdown(
            "<input type=\"text\" placeholder=\"First\"> <button type=\"button\">Send</button>\n\n" +
                "<input type=\"text\" placeholder=\"Second\"> <button type=\"button\">Send</button>",
        )
        val interactives = blocks.filterIsInstance<MarkdownBlock.Interactive>()
        assertEquals(2, interactives.size)
        val firstText = interactives[0].items
            .filterIsInstance<MarkdownInteractiveItem.TextBox>().single()
        val secondText = interactives[1].items
            .filterIsInstance<MarkdownInteractiveItem.TextBox>().single()
        assertNotEquals(firstText.key, secondText.key)
        val firstButton = interactives[0].items
            .filterIsInstance<MarkdownInteractiveItem.Button>().single()
        val secondButton = interactives[1].items
            .filterIsInstance<MarkdownInteractiveItem.Button>().single()
        assertNotEquals(firstButton.key, secondButton.key)

        var state = MarkdownControlState()
        state = state.apply(MarkdownControlEvent.TextChanged(firstText.key, "alpha"))
        state = state.apply(MarkdownControlEvent.ButtonPressed(firstButton.key, firstButton.label))
        assertEquals("alpha", state.textValue(firstText.key))
        assertEquals("", state.textValue(secondText.key))
        assertEquals(firstButton.key, state.pressedButton)
        assertFalse(state.pressedButton == secondButton.key)

        val radios = parseMarkdown(
            "<input type=\"radio\"> A\n\n<input type=\"radio\"> B",
        ).filterIsInstance<MarkdownBlock.Interactive>()
            .map { it.items.filterIsInstance<MarkdownInteractiveItem.Radio>().single() }
        assertEquals(2, radios.size)
        assertNotEquals(radios[0].group, radios[1].group)
    }

    @Test
    fun imagesInHeadingsTablesAndLinksAreSegmented() {
        val blocks = parseMarkdown(
            "# Logo ![Logo](https://example.test/logo.svg)\n\n" +
                "| Icon |\n| --- |\n| ![Chart](https://example.test/chart.png) |\n\n" +
                "[![Badge](https://example.test/badge.svg)](https://example.test/target)",
        )
        val heading = blocks.filterIsInstance<MarkdownBlock.Heading>().single()
        assertTrue(heading.inlines.any { it is MarkdownInline.Image })
        assertTrue(
            markdownInlineSegments(heading.inlines).any { it is MarkdownInlineSegment.Image },
        )

        val cell = blocks.filterIsInstance<MarkdownBlock.Table>().single()
            .rows.single().single()
        val cellSegment = markdownInlineSegments(cell).single() as MarkdownInlineSegment.Image
        assertEquals("https://example.test/chart.png", cellSegment.image.url)

        val linked = blocks.filterIsInstance<MarkdownBlock.Paragraph>()
            .flatMap { it.inlines }
            .filterIsInstance<MarkdownInline.Link>()
            .single()
        val imageSegment = markdownInlineSegments(listOf(linked))
            .single() as MarkdownInlineSegment.Image
        assertEquals("Badge", imageSegment.image.alt)
        assertEquals("https://example.test/badge.svg", imageSegment.image.url)
        assertEquals("https://example.test/target", imageSegment.linkUrl)
    }

    @Test
    fun svgDefaultsUseCurrentColorAndTransformsKeepOrderAndCenter() {
        val blocks = parseMarkdown(
            """
            <svg viewBox="0 0 200 200">
              <rect width="10" height="10"/>
              <g transform="scale(2) translate(10 0)"><rect width="1" height="1"/></g>
              <g transform="rotate(-90 100 100)"><rect x="101" y="100" width="1" height="1"/></g>
            </svg>
            """.trimIndent(),
        )
        val svg = blocks.filterIsInstance<MarkdownBlock.Svg>().single().graphic
        val rect = svg.nodes.filterIsInstance<SvgNode.Rect>().single()
        assertEquals("currentColor", rect.style.fill)

        val groups = svg.nodes.filterIsInstance<SvgNode.Group>()
        assertEquals(2, groups.size)
        val scaled = groups[0].transform
        assertEquals(22f, scaled.mapX(1f, 0f), 0.001f)
        assertEquals(0f, scaled.mapY(1f, 0f), 0.001f)

        val rotated = groups[1].transform
        assertEquals(100f, rotated.mapX(100f, 100f), 0.001f)
        assertEquals(100f, rotated.mapY(100f, 100f), 0.001f)
        assertEquals(100f, rotated.mapX(101f, 100f), 0.001f)
        assertEquals(99f, rotated.mapY(101f, 100f), 0.001f)
    }

    @Test
    fun standaloneRadiosTakeFollowingTextOrMatchingLabel() {
        val blocks = parseMarkdown(
            """
            <div>
              <input type="radio" name="q" value="yes"> Yes
              <input type="radio" id="opt-b" name="q" value="no">
              <label for="opt-b">No way</label>
            </div>
            """.trimIndent(),
        )
        val items = blocks.filterIsInstance<MarkdownBlock.Interactive>().single().items
        val radios = items.filterIsInstance<MarkdownInteractiveItem.Radio>()
        assertEquals(2, radios.size)
        assertEquals("q", radios[0].group)
        assertEquals("yes", radios[0].value)
        assertEquals("Yes", radios[0].label)
        assertEquals("no", radios[1].value)
        assertEquals("No way", radios[1].label)
        assertFalse(items.any { it is MarkdownInteractiveItem.Text && it.text.contains("Yes") })
    }

    @Test
    fun buttonPromptIncludesSelectedRadioAndTextValue() {
        val markdown = """
            <div>
              <label><input type="radio" name="pick" value="a"> Alpha</label>
              <label><input type="radio" name="pick" value="b" checked> Beta</label>
              <input type="text" name="name" placeholder="Your name">
              <button type="button">Send</button>
            </div>
        """.trimIndent()
        val button = parseMarkdown(markdown)
            .filterIsInstance<MarkdownBlock.Interactive>().single().items
            .filterIsInstance<MarkdownInteractiveItem.Button>().single()
        var state = MarkdownControlState()
        state = state.apply(MarkdownControlEvent.TextChanged("name", "Ada"))
        assertEquals("Beta\nYour name: Ada\nSend", markdownControlPrompt(markdown, state, button.label))

        state = state.apply(MarkdownControlEvent.RadioSelected("pick", "a"))
        assertEquals("Alpha\nYour name: Ada\nSend", markdownControlPrompt(markdown, state, button.label))
    }

    @Test
    fun svgFontWeightStaysInsideComposableRange() {
        val svg = parseMarkdown(
            """
            <svg viewBox="0 0 10 20">
              <g font-weight="600">
                <text x="0" y="5" font-weight="0">a</text>
                <text x="0" y="10" font-weight="1200">b</text>
                <text x="0" y="15" font-weight="loud">c</text>
              </g>
            </svg>
            """.trimIndent(),
        ).filterIsInstance<MarkdownBlock.Svg>().single().graphic
        val texts = svg.nodes.filterIsInstance<SvgNode.Group>().single()
            .children.filterIsInstance<SvgNode.Text>()
        assertEquals(1, texts[0].style.fontWeight)
        assertEquals(1000, texts[1].style.fontWeight)
        assertEquals(600, texts[2].style.fontWeight)
    }

    @Test
    fun labelWrappedTextInputKeepsLabelBeforeField() {
        val before = parseMarkdown("<label>Name <input type=\"text\" name=\"n\"></label>")
            .filterIsInstance<MarkdownBlock.Interactive>().single().items
        val text = before[0] as MarkdownInteractiveItem.Text
        val box = before[1] as MarkdownInteractiveItem.TextBox
        assertEquals("Name", text.text)
        assertEquals("n", box.key)

        val after = parseMarkdown("<label><input type=\"text\" name=\"n\"> Name</label>")
            .filterIsInstance<MarkdownBlock.Interactive>().single().items
        assertTrue(after[0] is MarkdownInteractiveItem.TextBox)
        assertEquals("Name", (after[1] as MarkdownInteractiveItem.Text).text)
    }

    @Test
    fun labelFirstForAttributesLabelFollowingControls() {
        val radioItems = parseMarkdown(
            "<label for=\"a\">Alpha</label><input id=\"a\" type=\"radio\" name=\"q\" value=\"a\">",
        ).filterIsInstance<MarkdownBlock.Interactive>().single().items
        val radio = radioItems.single() as MarkdownInteractiveItem.Radio
        assertEquals("q", radio.group)
        assertEquals("Alpha", radio.label)
        assertEquals("a", radio.value)

        val textItems = parseMarkdown(
            "<label for=\"n\">Your name</label><input id=\"n\" type=\"text\">",
        ).filterIsInstance<MarkdownBlock.Interactive>().single().items
        val box = textItems.single() as MarkdownInteractiveItem.TextBox
        assertEquals("n", box.key)
        assertEquals("Your name", box.placeholder)
    }

    @Test
    fun partialSvgAndHtmlDoNotCrash() {
        val svg = parseMarkdown("<svg viewBox=\"0 0 10 10\"><rect x=\"1\" y=\"2\"")
        assertTrue(svg.isNotEmpty())
        val html = parseMarkdown("<div><button type=\"button\">Go")
        assertTrue(html.isNotEmpty())
    }
}
