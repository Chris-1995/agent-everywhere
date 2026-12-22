package de.hohlbein.agenteverywhere.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
    fun partialSvgAndHtmlDoNotCrash() {
        val svg = parseMarkdown("<svg viewBox=\"0 0 10 10\"><rect x=\"1\" y=\"2\"")
        assertTrue(svg.isNotEmpty())
        val html = parseMarkdown("<div><button type=\"button\">Go")
        assertTrue(html.isNotEmpty())
    }
}
