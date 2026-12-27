package de.hohlbein.agenteverywhere.shared.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class MarkdownSvgColorTest {
    @Test
    fun namedColorsParseCommonCssNames() {
        val steelblue = parseSvgColor("steelblue")
        assertNotNull(steelblue)
        assertEquals(0x46 / 255f, steelblue.red, 0.001f)
        assertEquals(0x82 / 255f, steelblue.green, 0.001f)
        assertEquals(0xb4 / 255f, steelblue.blue, 0.001f)

        val tomato = parseSvgColor("Tomato")
        assertNotNull(tomato)
        assertEquals(0xff / 255f, tomato.red, 0.001f)
        assertEquals(0x63 / 255f, tomato.green, 0.001f)
        assertEquals(0x47 / 255f, tomato.blue, 0.001f)

        val rebecca = parseSvgColor("rebeccapurple")
        assertNotNull(rebecca)
        assertEquals(0x66 / 255f, rebecca.red, 0.001f)
        assertEquals(0x33 / 255f, rebecca.green, 0.001f)
        assertEquals(0x99 / 255f, rebecca.blue, 0.001f)

        assertNull(parseSvgColor("not-a-color"))
    }

    @Test
    fun defaultFillIsCurrentColor() {
        val svg = de.hohlbein.agenteverywhere.shared.parseSvg(
            "<svg viewBox=\"0 0 10 10\"><rect width=\"10\" height=\"10\"/></svg>",
        )
        assertNotNull(svg)
        val rect = svg.nodes.filterIsInstance<de.hohlbein.agenteverywhere.shared.SvgNode.Rect>().single()
        assertEquals("currentColor", rect.style.fill)
    }
}
