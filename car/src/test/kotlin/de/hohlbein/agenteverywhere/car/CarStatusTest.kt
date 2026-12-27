package de.hohlbein.agenteverywhere.car

import android.content.ContextWrapper
import android.content.res.Resources
import androidx.car.app.model.Action
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import de.hohlbein.agenteverywhere.shared.BridgeStatus
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.DecisionCard
import de.hohlbein.agenteverywhere.shared.Message
import de.hohlbein.agenteverywhere.shared.Session
import de.hohlbein.agenteverywhere.shared.StatusKind
import de.hohlbein.agenteverywhere.shared.VpnStatus
import de.hohlbein.agenteverywhere.shared.statusIconRes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// IconCompat only needs the package name and tolerates missing resources, so the test
// context can stay a plain wrapper.
private class TestContext : ContextWrapper(null) {
    override fun getResources(): Resources? = null
    override fun getPackageName(): String = "de.hohlbein.agenteverywhere"
}

class CarStatusTest {
    private val context = TestContext()
    private val connected = ConnectionStatus()

    private fun ListTemplate.headerActions(): List<Action> = header!!.endHeaderActions

    private fun Action.iconRes(): Int = icon!!.icon!!.resId

    @Test
    fun everyListTemplateShowsABackButton() {
        assertEquals(
            Action.BACK,
            buildSessionListTemplate(listOf(Session("ses_one", "Nightly run"))).header!!.startHeaderAction,
        )
        assertEquals(
            Action.BACK,
            buildSessionListTemplate(emptyList()).header!!.startHeaderAction,
        )
        assertEquals(
            Action.BACK,
            buildDeleteConfirmationTemplate(Session("ses_one", "Nightly run")).header!!.startHeaderAction,
        )
        assertEquals(
            Action.BACK,
            buildDecisionTemplate("Session", card = DecisionCard(title = "Nightly run"))
                .header!!.startHeaderAction,
        )
        assertEquals(
            Action.BACK,
            buildDecisionTemplate("Session", loading = true).header!!.startHeaderAction,
        )
    }

    @Test
    fun connectedShowsTwoIconOnlyHeaderActions() {
        val template = buildSessionListTemplate(
            sessions = listOf(Session("ses_one", "Nightly run")),
            status = connected,
            context = context,
        )
        val actions = template.headerActions()

        assertEquals(2, actions.size)
        assertTrue(actions.all { it.title == null })
        assertEquals(statusIconRes(StatusKind.BRIDGE, connected), actions[0].iconRes())
        assertEquals(statusIconRes(StatusKind.VPN, connected), actions[1].iconRes())
        assertEquals(CarTheme.success, actions[0].icon!!.tint)
        assertEquals(CarTheme.success, actions[1].icon!!.tint)
        assertEquals("Sessions", template.header!!.title.toString())
        assertEquals(
            listOf("New session", "Add Existing"),
            template.singleList!!.items.filterIsInstance<Row>().map { it.title.toString() },
        )
    }

    @Test
    fun checkingShowsAmberBridgeGlyphAndQuietVpn() {
        val status = ConnectionStatus.of(BridgeStatus.CHECKING, vpnConnected = true)
        val template = buildSessionListTemplate(
            sessions = emptyList(),
            loading = true,
            status = status,
            context = context,
        )
        val actions = template.headerActions()

        assertTrue(template.isLoading)
        assertEquals(2, actions.size)
        assertNull(actions[0].title)
        assertEquals(statusIconRes(StatusKind.BRIDGE, status), actions[0].iconRes())
        assertTrue(
            statusIconRes(StatusKind.BRIDGE, status) != statusIconRes(StatusKind.BRIDGE, connected),
        )
        assertEquals(CarTheme.warning, actions[0].icon!!.tint)
        assertEquals(statusIconRes(StatusKind.VPN, connected), actions[1].iconRes())
        assertEquals(CarTheme.success, actions[1].icon!!.tint)
        assertTrue(status.bridgePulses)
    }

    @Test
    fun bridgeOfflineHasNoErrorRowAndShowsBridgeOffline() {
        val status = ConnectionStatus.of(BridgeStatus.OFFLINE, vpnConnected = true)
        val template = buildSessionListTemplate(
            sessions = emptyList(),
            status = status,
            context = context,
        )
        val actions = template.headerActions()

        assertEquals(statusIconRes(StatusKind.BRIDGE, status), actions[0].iconRes())
        assertEquals(CarTheme.danger, actions[0].icon!!.tint)
        assertEquals(statusIconRes(StatusKind.VPN, connected), actions[1].iconRes())
        val titles = template.singleList!!.items.map { (it as Row).title.toString() }
        assertEquals(listOf("Bridge offline"), titles)
        assertFalse(titles.contains("Could not reach the bridge"))
    }

    @Test
    fun vpnOfflineShowsBothOfflineWithTheirLabels() {
        val status = ConnectionStatus.of(BridgeStatus.CONNECTED, vpnConnected = false)
        val template = buildSessionListTemplate(
            sessions = emptyList(),
            status = status,
            context = context,
        )
        val actions = template.headerActions()

        assertEquals(statusIconRes(StatusKind.BRIDGE, status), actions[0].iconRes())
        assertEquals(statusIconRes(StatusKind.VPN, status), actions[1].iconRes())
        assertEquals(CarTheme.danger, actions[0].icon!!.tint)
        assertEquals(CarTheme.danger, actions[1].icon!!.tint)
        val titles = template.singleList!!.items.map { (it as Row).title.toString() }
        assertEquals(listOf("Bridge offline", "VPN offline"), titles)
    }

    @Test
    fun chatAndDecisionHeadersKeepTheirTitleAndStatusActions() {
        val chat = buildChatTemplate(
            sessionId = "ses_one",
            title = "Nightly run",
            messages = listOf(Message("user", "Hello")),
            context = context,
            status = connected,
        )
        assertEquals("Nightly run", chat.header!!.title.toString())
        assertEquals(2, chat.headerActions().size)

        val decision = buildDecisionTemplate(
            title = "Session",
            card = DecisionCard(title = "Nightly run", subtitle = "Yesterday"),
            context = context,
            status = connected,
        )
        assertEquals("Nightly run", decision.header!!.title.toString())
        assertEquals(2, decision.headerActions().size)
    }

    @Test
    fun offlineStatusRowsSitAtTheTopOfChatAndDecisionLists() {
        val status = ConnectionStatus(BridgeStatus.OFFLINE, VpnStatus.OFFLINE)

        val chat = buildChatTemplate(
            sessionId = "ses_one",
            title = "Nightly run",
            messages = listOf(Message("user", "Hello")),
            context = context,
            status = status,
        )
        val chatRows = chat.singleList!!.items.filterIsInstance<Row>()
        assertEquals(listOf("Bridge offline", "VPN offline"), chatRows.take(2).map { it.title.toString() })
        assertTrue(chat.singleList!!.items.first() is Row)

        val decision = buildDecisionTemplate(
            title = "Session",
            card = DecisionCard(title = "Nightly run", subtitle = "Yesterday"),
            context = context,
            status = status,
        )
        val decisionTitles = decision.singleList!!.items.map { (it as Row).title.toString() }
        assertEquals(listOf("Bridge offline", "VPN offline", "Yesterday"), decisionTitles.take(3))
    }
}
