package de.hohlbein.agenteverywhere.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LavishPagesTest {
    private val one = "https://opencode-server.tail310833.ts.net:4387/session/one"
    private val two = "https://opencode-server.tail310833.ts.net:4387/session/two"
    private val fallback = "https://opencode-server.tail310833.ts.net:4387/session/fallback"

    @Test
    fun extractsLavishUrlsInOrderAndDeduplicates() {
        val text = "See `$one`, then **$two** and again $one. " +
            "Ignore https://opencode-server.tail310833.ts.net:8444/lavish/one " +
            "and https://opencode-server.tail310833.ts.net:4387/other."
        assertEquals(listOf(two, one), extractLavishUrls(text))
        assertTrue(isLavishUrl(one))
        assertFalse(isLavishUrl("https://opencode-server.tail310833.ts.net:8444/lavish/one"))
        assertTrue(extractLavishUrls("http://opencode-server.tail310833.ts.net:4387/session/key?x=1").isNotEmpty())
        val upper = "HTTPS://opencode-server.tail310833.ts.net:4387/session/upper"
        assertTrue(isLavishUrl(upper))
        assertEquals(listOf(upper), extractLavishUrls("See $upper"))
    }

    @Test
    fun attachesPageButtonsToAgentMessagesWithTitles() {
        val pages = listOf(
            SessionPage(one, "Plan review", 100),
            SessionPage(two, "Decision", 100),
            SessionPage(fallback, "Fallback", 250),
        )
        val messages = listOf(
            Message("user", "Look at $one", 50),
            Message("assistant", "First $one and **$two**", 100),
            Message("assistant", "Later", 300),
        )

        val buttons = messagePageButtons(messages, pages)

        assertTrue(buttons[0].isEmpty())
        assertEquals(
            listOf(
                MessagePageButton(one, "Plan review"),
                MessagePageButton(two, "Decision"),
            ),
            buttons[1],
        )
        assertEquals(listOf(MessagePageButton(fallback, "Fallback")), buttons[2])
    }

    @Test
    fun usesMessagePageFieldAndUpdatesTitlesFromSessionPages() {
        val messages = listOf(Message("assistant", "Done", 10, page = one))

        assertEquals(
            listOf(listOf(MessagePageButton(one, LAVISH_PAGE_FALLBACK_TITLE))),
            messagePageButtons(messages, emptyList()),
        )
        assertEquals(
            listOf(listOf(MessagePageButton(one, "Updated review"))),
            messagePageButtons(messages, listOf(SessionPage(one, "Updated review", 12))),
        )
    }

    @Test
    fun fallbackPageAttachesToNextAgentMessageAfterRegistration() {
        val messages = listOf(
            Message("assistant", "Earlier", 100),
            Message("user", "Question", 150),
            Message("assistant", "Next", 300),
        )
        val pages = listOf(
            SessionPage(fallback, "Registered later", 200),
            SessionPage(two, "Never answered", 400),
        )

        val buttons = messagePageButtons(messages, pages)

        assertTrue(buttons[0].isEmpty())
        assertTrue(buttons[1].isEmpty())
        assertEquals(listOf(MessagePageButton(fallback, "Registered later")), buttons[2])
    }

    @Test
    fun placesButtonsBelowWhenNarrowAndBesideWhenWide() {
        assertEquals(LavishButtonPlacement.Below, lavishButtonPlacement(360f))
        assertEquals(LavishButtonPlacement.Below, lavishButtonPlacement(599f))
        assertEquals(LavishButtonPlacement.Beside, lavishButtonPlacement(600f))
        assertEquals(LavishButtonPlacement.Beside, lavishButtonPlacement(960f))
    }

    @Test
    fun disablesButtonsWhenVpnOrBridgeIsOffline() {
        assertTrue(lavishButtonsEnabled(vpnConnected = true, bridgeOffline = false))
        assertFalse(lavishButtonsEnabled(vpnConnected = false, bridgeOffline = false))
        assertFalse(lavishButtonsEnabled(vpnConnected = true, bridgeOffline = true))
        assertFalse(lavishButtonsEnabled(vpnConnected = false, bridgeOffline = true))
    }
}
