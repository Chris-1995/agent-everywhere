package de.hohlbein.agenteverywhere

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.ParcelFileDescriptor
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import de.hohlbein.agenteverywhere.car.NotificationReplyService
import de.hohlbein.agenteverywhere.car.REPLY_RESULT_KEY
import de.hohlbein.agenteverywhere.car.VisibleChat
import de.hohlbein.agenteverywhere.car.cancelAnswerNotification
import de.hohlbein.agenteverywhere.car.messageChannelId
import de.hohlbein.agenteverywhere.car.notificationId
import de.hohlbein.agenteverywhere.car.pollAnswerWatch
import de.hohlbein.agenteverywhere.car.postAnswerNotification
import de.hohlbein.agenteverywhere.shared.DesignTokens
import de.hohlbein.agenteverywhere.shared.FileChatListStore
import de.hohlbein.agenteverywhere.shared.HttpBridgeClient
import de.hohlbein.agenteverywhere.shared.Message
import de.hohlbein.agenteverywhere.shared.SessionKind
import de.hohlbein.agenteverywhere.shared.toChatListEntry
import de.hohlbein.agenteverywhere.shared.withSession
import de.hohlbein.agenteverywhere.shared.ui.AeDeleteDialogStyle
import de.hohlbein.agenteverywhere.shared.ui.aeShapes
import java.io.File
import java.util.concurrent.CountDownLatch
import kotlin.math.abs
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhoneE2ETest {
    @get:Rule
    val compose = createEmptyComposeRule()

    @get:Rule
    val notifications: GrantPermissionRule =
        GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)

    private lateinit var server: FakeBridgeServer
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun setUp() {
        clearChatCache()
        clearNotifications()
        server = FakeBridgeServer().start()
    }

    @After
    fun tearDown() {
        server.sayGate?.countDown()
        server.deleteGate?.countDown()
        server.sessionListGate?.countDown()
        server.sessionListGate?.countDown()
        server.historyGate?.countDown()
        server.cardGate?.countDown()
        scenario?.close()
        scenario = null
        server.stop()
        clearChatCache()
        clearNotifications()
    }

    private fun clearNotifications() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        (context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)?.cancelAll()
    }

    private fun clearChatCache() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        runCatching { File(context.filesDir, "chat-cache").deleteRecursively() }
        runCatching { localChatListFile(context).delete() }
    }

    private fun localChatListFile(context: Context): File =
        File(context.filesDir, "local-chats.json")

    private fun seedLocalListFromServer() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val entries = server.localSessions().map {
            it.copy(messages = emptyList()).toChatListEntry()
        }
        FileChatListStore(localChatListFile(context).toPath()).save(entries)
    }

    private fun addLocalSession(sessionId: String) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val session = server.localSessions().first { it.id == sessionId }
            .copy(messages = emptyList())
        val store = FileChatListStore(localChatListFile(context).toPath())
        store.save(store.load().withSession(session))
    }

    private fun fixtureReplyAnswer(): String {
        val fixtureText = InstrumentationRegistry.getInstrumentation().context.assets
            .open("reply.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
        return JSONObject(fixtureText).getString("answer")
    }

    @Test
    fun sessionList_opensChat_andSendsReply() {
        server.addSession(
            FakeSession(
                id = "work-1",
                title = "Prepare weekly review",
                kind = "work",
                messages = mutableListOf(FakeMessage("assistant", "Earlier agent message")),
            ),
        )
        server.addSession(
            FakeSession(
                id = "general-1",
                title = "Daily conversation",
                messages = mutableListOf(FakeMessage("assistant", "Another preview")),
            ),
        )

        launchActivity()
        waitForTag("session_row_work-1")
        waitForText("Earlier agent message")
        val listRequests = server.requests.filter { it.method == "GET" && it.path == "/sessions" }
        assertTrue(listRequests.isNotEmpty())
        assertTrue(listRequests.all { it.query == "limit=10" || it.query == "limit=10&history=5" })
        assertTrue(listRequests.any { it.query == "limit=10&history=5" })
        assertFalse(server.requests.any { it.path.endsWith("/history") })
        onNodeWithText("Sessions").assertIsDisplayed()
        onNodeWithText("Prepare weekly review").assertIsDisplayed()
        onNodeWithText("Earlier agent message").assertIsDisplayed()
        onNodeWithContentDescription("work").assertIsDisplayed()
        screenshot("01-session-list")

        onNodeWithTag("session_row_work-1").performClick()
        waitForTag("chat_input")
        waitForText("Earlier agent message")
        waitUntil {
            server.requests.any {
                it.method == "POST" && it.path == "/sessions/work-1/channel"
            }
        }
        val channel = server.requests.last {
            it.method == "POST" && it.path == "/sessions/work-1/channel"
        }
        assertEquals("phone", JSONObject(channel.body).getString("channel"))
        screenshot("02-chat")

        onNodeWithTag("chat_input").performTextInput("Hello bridge")
        waitUntilTagEnabled("chat_send")
        onNodeWithTag("chat_send").assertIsEnabled().performClick()
        val answer = fixtureReplyAnswer()
        waitForText(answer)
        onNodeWithText("Hello bridge").assertIsDisplayed()
        val say = server.requests.last { it.method == "POST" && it.path == "/sessions/work-1/say" }
        assertEquals("Hello bridge", JSONObject(say.body).getString("text"))
        screenshot("03-chat-answer")
    }

    @Test
    fun initialLoad_showsOneSpinner_andKeepsHeader() {
        server.addSession(FakeSession(id = "load-1", title = "Loaded session"))
        server.sessionListGate = CountDownLatch(1)
        launchActivity()

        waitForTag("sessions_loading")
        assertEquals(1, compose.onAllNodesWithTag("sessions_loading").fetchSemanticsNodes().size)
        assertEquals(1, indeterminateProgressIndicatorCount())
        onNodeWithTag("sessions_loading").assertIsDisplayed()
        onNodeWithText("Sessions").assertIsDisplayed()
        // The emulator has no VPN transport, so the header status pills stay visible.
        onNodeWithText("VPN offline").assertIsDisplayed()
        assertFalse(hasTag("sessions_reloading"))
        screenshot("00-initial-load")

        server.sessionListGate?.countDown()
        waitForTag("session_row_load-1")
        assertTrue(compose.onAllNodesWithTag("sessions_loading").fetchSemanticsNodes().isEmpty())
        assertEquals(0, indeterminateProgressIndicatorCount())
        onNodeWithText("VPN offline").assertIsDisplayed()
        assertFalse(hasTag("sessions_reloading"))
    }

    @Test
    fun pullToRefresh_showsContentIndicatorOnlyDuringGesture() {
        server.addSession(FakeSession(id = "pull-1", title = "Pull session"))
        launchActivity()
        waitForTag("session_row_pull-1")
        assertEquals(
            1,
            server.requests.count {
                it.method == "GET" && it.path == "/sessions" && it.query == "limit=10"
            },
        )
        assertEquals(0, indeterminateProgressIndicatorCount())
        assertFalse(hasTag("sessions_reloading"))

        server.sessionListGate = CountDownLatch(1)
        onNodeWithTag("session_row_pull-1").performTouchInput {
            swipeDown(startY = centerY, endY = centerY + 800f, durationMillis = 500)
        }
        waitUntil {
            server.requests.count {
                it.method == "GET" && it.path == "/sessions" && it.query == "limit=10"
            } >= 2
        }
        waitForTag("sessions_reloading")
        onNodeWithTag("sessions_reloading").assertIsDisplayed()
        assertEquals(1, indeterminateProgressIndicatorCount())
        screenshot("17-pull-refresh")

        server.sessionListGate?.countDown()
        waitUntil { !hasTag("sessions_reloading") && indeterminateProgressIndicatorCount() == 0 }
        waitForTag("session_row_pull-1")
        assertEquals(0, indeterminateProgressIndicatorCount())
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    fun chat_composer_pastesShortAndLongMultilineText_atCursor() {
        server.addSession(FakeSession(id = "paste-1", title = "Paste draft"))
        launchActivity()
        waitForTag("session_row_paste-1")
        onNodeWithTag("session_row_paste-1").performClick()
        waitForTag("chat_input")
        waitForText("No messages yet")
        onNodeWithTag("chat_send").assertIsNotEnabled()

        onNodeWithTag("chat_input").performClick()
        paste("Kurz")
        onNodeWithTag("chat_input").assertTextContains("Kurz")
        waitForSelection("chat_input", TextRange(4))
        onNodeWithTag("chat_send").assertIsEnabled()

        val multiline = (1..8).joinToString("\n") { "Zeile $it mit Text" }
        onNodeWithTag("chat_input").performTextInputSelection(TextRange(0, 4))
        paste(multiline)
        onNodeWithTag("chat_input").assertTextContains("Zeile 1 mit Text", substring = true)
        onNodeWithTag("chat_input").assertTextContains("Zeile 8 mit Text", substring = true)
        onNodeWithTag("chat_input").assertIsDisplayed()
        waitForSelection("chat_input", TextRange(multiline.length))
        onNodeWithTag("chat_send").assertIsEnabled()
        screenshot("15-chat-composer-multiline")

        onNodeWithTag("chat_input").performTextInputSelection(TextRange(6))
        paste("short ")
        onNodeWithTag("chat_input").assertTextContains("Zeile short 1 mit Text", substring = true)
        waitForSelection("chat_input", TextRange(6 + "short ".length))
        onNodeWithTag("chat_send").assertIsEnabled()
        screenshot("16-chat-composer-inserted")
    }

    @Test
    fun markdown_rendersFormatted_inPreviewAndChat() {
        val codeLine =
            "val longLine = \"a code line that is wider than the chat bubble and keeps scrolling\""
        val longCell = "This table cell wraps onto several lines"
        val paragraph = "Merged with bold, italic and inline code in project docs."
        val linkParagraph = "Read the changelog for details."
        val markdown = listOf(
            "## Release notes",
            "",
            "Merged with **bold**, *italic* and `inline code` in [project docs](https://example.test/docs).",
            "",
            "- First list item",
            "- Second list item",
            "",
            "> Quoted line",
            "",
            "```kotlin",
            codeLine,
            "```",
            "",
            "| Column A | Column B | Column C | Column D |",
            "| --- | --- | --- | --- |",
            "| short | $longCell | b | c |",
            "",
            "Read the [changelog](https://example.test/changelog) for details.",
        ).joinToString("\n")
        server.addSession(
            FakeSession(
                id = "markdown-1",
                title = "Markdown preview",
                messages = mutableListOf(FakeMessage("assistant", markdown)),
            ),
        )

        launchActivity()
        waitForTag("session_row_markdown-1")
        waitUntil { hasText("Release notes", substring = true) }
        assertTrue("preview shows formatted list text", hasText("First list item", substring = true))
        assertFalse(hasText("](", substring = true))
        assertFalse(hasText("## ", substring = true))
        assertFalse(hasText("```", substring = true))
        assertFalse(hasText("`", substring = true))
        screenshot("15-markdown-preview")

        onNodeWithTag("session_row_markdown-1").performClick()
        waitForTag("chat_input")
        waitForTag("markdown_code")
        waitForTag("markdown_table")

        onNodeWithText("Release notes").performScrollTo().assertIsDisplayed()
        onNodeWithText(paragraph).performScrollTo().assertIsDisplayed()
        onNodeWithText("First list item").performScrollTo().assertIsDisplayed()
        onNodeWithText("Second list item").performScrollTo().assertIsDisplayed()
        onNodeWithText("Quoted line").performScrollTo().assertIsDisplayed()
        assertTrue(
            "bold run uses the bold weight",
            hasSpanStyle(paragraph, "bold") { it.fontWeight == FontWeight.SemiBold },
        )
        assertTrue(
            "italic run uses italic",
            hasSpanStyle(paragraph, "italic") { it.fontStyle == FontStyle.Italic },
        )
        assertTrue(
            "inline code uses monospace",
            hasSpanStyle(paragraph, "inline code") { it.fontFamily == FontFamily.Monospace },
        )
        val formatted = annotatedTextOf(paragraph)
        assertTrue(
            "link annotation covers its label",
            formatted.getLinkAnnotations(0, formatted.length).any { range ->
                val link = range.item
                link is LinkAnnotation.Clickable &&
                    link.tag == "https://example.test/docs" &&
                    formatted.text.substring(range.start, range.end) == "project docs"
            },
        )

        onNodeWithText("kotlin").performScrollTo().assertIsDisplayed()
        val codeScroll = onNodeWithTag("markdown_code").fetchSemanticsNode()
        val codeRange = codeScroll.config[SemanticsProperties.HorizontalScrollAxisRange]
        assertTrue("long code line scrolls horizontally", codeRange.maxValue() > 0f)
        val codeLayout = textLayoutOf(codeLine)
        assertEquals("long code line stays on one line", 1, codeLayout.lineCount)
        assertTrue(
            "long code line is wider than the code viewport",
            codeLayout.size.width > codeScroll.size.width,
        )
        waitForWindowFocus()
        onNodeWithText("Copy").performScrollTo().assertIsDisplayed().performClick()
        waitForText("Copied")
        val clipboard = ApplicationProvider.getApplicationContext<Context>()
            .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals(codeLine, clipboard.primaryClip?.getItemAt(0)?.text?.toString())

        onNodeWithTag("markdown_table").performScrollTo()
        val tableNode = onNodeWithTag("markdown_table").fetchSemanticsNode()
        val tableRange = tableNode.config[SemanticsProperties.HorizontalScrollAxisRange]
        assertTrue("wide table scrolls horizontally", tableRange.maxValue() > 0f)
        onNodeWithText(longCell).assertIsDisplayed()
        assertTrue(
            "table cell wraps onto several lines",
            textLayoutOf(longCell).lineCount > 1,
        )
        onNodeWithText("Column D").performScrollTo().assertIsDisplayed()

        onNodeWithText(linkParagraph).performScrollTo().assertIsDisplayed()
        clickTextRange(linkParagraph, "changelog")
        waitForTag("link_chooser")
        onNodeWithText("https://example.test/changelog").assertIsDisplayed()
        onNodeWithTag("link_chooser_browser").assertIsDisplayed().assertIsEnabled()
        onNodeWithTag("link_chooser_in_app").assertIsDisplayed().assertIsEnabled()
        screenshot("16-markdown-link-chooser")

        onNodeWithTag("link_chooser_in_app").performClick()
        waitUntil { !hasTag("link_chooser") }
        waitForText("Close")
        onNodeWithText("Close").assertIsDisplayed()
        screenshot("17-markdown-page-overlay")
        onNodeWithText("Close").performClick()
        waitUntil { !hasText("Close") }
    }

    @Test
    fun chat_sendsWhileTurnRuns_andPendingListKeepsEditAndCancel() {
        server.addSession(FakeSession(id = "busy-1", title = "Busy chat"))
        server.sayGate = CountDownLatch(1)
        // Below HttpBridgeClient's 30 s read timeout. The fake keeps each inbox
        // item until it is cancelled, so the pending-list assertions do not
        // depend on when the gate releases.
        server.sayGateTimeoutSeconds = 20
        server.keepInboxAfterSay = true
        launchActivity()
        waitForTag("session_row_busy-1")
        onNodeWithTag("session_row_busy-1").performClick()
        waitForTag("chat_input")
        waitForText("No messages yet")

        onNodeWithTag("chat_input").performTextInput("one")
        waitUntilTagEnabled("chat_send")
        onNodeWithTag("chat_send").performClick()
        waitForText("one")
        waitForTag("message_state_sending")
        waitForText("Denkt nach…")

        // Five messages in flight: the composer stays usable during the turn.
        for (text in listOf("two", "three", "four", "five")) {
            onNodeWithTag("chat_input").performTextInput(text)
            onNodeWithTag("chat_send").assertIsEnabled()
            onNodeWithTag("chat_send").performClick()
        }
        waitUntil {
            server.requests.count { it.method == "POST" && it.path.endsWith("/say") } >= 5
        }
        assertFalse(hasText("a turn is already running in this session"))

        // The undelivered prompts are the pending list, each with edit and cancel.
        waitForTag("pending_row_inbox-five")
        waitForTag("pending_row_inbox-two")

        onNodeWithTag("pending_cancel_inbox-five").performScrollTo().performClick()
        waitUntil { !hasTag("pending_row_inbox-five") }

        onNodeWithTag("pending_edit_inbox-four").performScrollTo().performClick()
        waitUntil { !hasTag("pending_row_inbox-four") }
        waitForInputText("four")

        // Release the gate while the chat is open: the in-flight sends complete
        // and their bubbles move to Delivered. Leaving the chat cancels the screen's
        // send jobs, so the transition has to be observed before navigating away.
        server.sayGate?.countDown()
        waitForText(fixtureReplyAnswer())
        // The keyboard and the three pending rows leave only the new answer in the
        // virtualized chat viewport; scroll back to a user bubble's marker.
        onNodeWithTag("chat_list").performScrollToNode(hasTestTag("message_state_delivered"))
        waitForTag("message_state_delivered")

        // Leaving the chat and coming back keeps the pending list.
        onNodeWithTag("chat_back").performClick()
        waitForTag("session_row_busy-1")
        onNodeWithTag("session_row_busy-1").performClick()
        waitForTag("pending_row_inbox-three")
        waitForTag("pending_row_inbox-one")
    }

    @Test
    fun chat_failedSendShowsFailedStateAndRestoresTheText() {
        server.addSession(FakeSession(id = "fail-1", title = "Failed send"))
        server.sayFailureStatus = 503
        launchActivity()
        waitForTag("session_row_fail-1")
        onNodeWithTag("session_row_fail-1").performClick()
        waitForTag("chat_input")
        waitForText("No messages yet")

        onNodeWithTag("chat_input").performTextInput("Please retry this")
        waitUntilTagEnabled("chat_send")
        onNodeWithTag("chat_send").performClick()
        waitForText("Send failed")
        waitForTag("message_state_failed")
        waitForInputText("Please retry this")
        onNodeWithTag("chat_input").assertTextContains("Please retry this")
    }

    @Test
    fun decision_selectsAnswers_andEndsCard() {
        server.addSession(
            FakeSession(id = "decision-1", title = "Choose the test setup", kind = "decision"),
        ).setCard(
            "decision-1",
            FakeCard(
                title = "Choose the test setup",
                subtitle = "Target and scope",
                questions = listOf(
                    FakeQuestion(
                        id = "q1",
                        label = "Target",
                        recommended = "poco",
                        options = listOf(
                            FakeOption("poco", "Poco F5 Pro", "Physical phone"),
                            FakeOption("emulator", "Android emulator", "GitHub Actions"),
                        ),
                    ),
                    FakeQuestion(
                        id = "q2",
                        label = "Mode",
                        options = listOf(
                            FakeOption("full", "All states"),
                            FakeOption("quick", "Quick check"),
                        ),
                    ),
                ),
            ),
        )

        launchActivity()
        waitForTag("session_row_decision-1")
        onNodeWithTag("session_row_decision-1").performClick()
        waitForText("Choose the test setup")
        onNodeWithText("Target and scope").assertIsDisplayed()
        onNodeWithText("Recommended").assertIsDisplayed()
        onNodeWithTag("decision_send").assertIsNotEnabled()
        screenshot("06-decision")

        onNodeWithTag("decision_option_q1_poco").performClick()
        onNodeWithTag("decision_send").assertIsEnabled()
        screenshot("07-decision-selected")
        onNodeWithTag("decision_send").performClick()
        waitUntil {
            server.requests.any {
                it.method == "POST" && it.path == "/sessions/decision-1/decision"
            }
        }
        waitUntilTagEnabled("decision_send_end")

        onNodeWithTag("decision_option_q2_full").performClick()
        onNodeWithTag("decision_send_end").performClick()
        waitForText("Decision sent")
        screenshot("08-decision-sent")

        val posts = server.requests
            .filter { it.method == "POST" && it.path == "/sessions/decision-1/decision" }
            .map { JSONObject(it.body) }
        assertTrue(posts.size >= 3)
        assertEquals("q1", posts.first().getString("question"))
        assertEquals("poco", posts.first().getString("option"))
        assertFalse(posts.first().getBoolean("end"))
        assertEquals("q2", posts.last().getString("question"))
        assertEquals("full", posts.last().getString("option"))
        assertTrue(posts.last().getBoolean("end"))
    }

    @Test
    fun aboutDialog_showsVersionAndCopiesTheLine() {
        server.addSession(FakeSession(id = "about-1", title = "About session"))
        launchActivity(vpnConnected = true)
        waitForWindowFocus()
        waitForTag("session_row_about-1")
        onNodeWithTag("sessions_list").performScrollToNode(hasTestTag("sessions_about"))
        onNodeWithTag("sessions_about").performClick()
        waitForTag("about_dialog")

        val expectedLine = "${BuildConfig.VERSION_CODE} · built ${BuildConfig.BUILD_DATE}"
        onNodeWithTag("about_version").assertTextContains(expectedLine)
        onNodeWithText("Version name ${BuildConfig.VERSION_NAME}").assertIsDisplayed()
        onNodeWithTag("about_version").performClick()
        waitForText("Copied")
        val clipboard = ApplicationProvider.getApplicationContext<Context>()
            .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals(expectedLine, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
        screenshot("09-about-dialog")
        onNodeWithTag("about_close").performClick()
        waitUntil { !hasTag("about_dialog") }
    }

    @Test
    fun removeFromList_asksFirst_andRemovesOnlyLocalEntry() {
        assertDeleteDialogStyleUsesDesignTokens()
        server.addSession(FakeSession(id = "delete-me", title = "Temporary session"))
        server.addSession(FakeSession(id = "keep-me", title = "Keep session"))
        launchActivity()
        waitForTag("session_row_delete-me")
        waitForTag("session_row_keep-me")

        onNodeWithTag("session_menu_delete-me").performClick()
        waitForTag("session_remove_delete-me")
        onNodeWithText("Remove from list").assertIsDisplayed()
        screenshot("09-session-menu")
        onNodeWithTag("session_remove_delete-me").performClick()
        waitForTag("delete_dialog")
        waitForText("Remove from list?")
        onNodeWithText("Remove from list?").assertIsDisplayed()
        onNodeWithText(
            "\"Temporary session\" will be removed from this device's list. The session stays on the server.",
        ).assertIsDisplayed()
        assertDeleteDialogLayout(
            title = "Remove from list?",
            body = "\"Temporary session\" will be removed from this device's list. The session stays on the server.",
        )
        onNodeWithTag("delete_cancel").assertIsDisplayed().assertIsEnabled()
        onNodeWithTag("delete_confirm").assertIsDisplayed().assertIsEnabled()
        screenshot("09-remove-dialog")
        onNodeWithTag("delete_cancel").performClick()
        waitUntil { !hasText("Remove from list?") }
        assertTrue(server.hasSession("delete-me"))
        assertFalse(server.requests.any { it.method == "DELETE" })

        onNodeWithTag("session_menu_delete-me").performClick()
        waitForTag("session_remove_delete-me")
        onNodeWithTag("session_remove_delete-me").performClick()
        waitForTag("delete_confirm")
        onNodeWithTag("delete_confirm").performClick()
        waitUntil { !hasTag("session_row_delete-me") }
        onNodeWithTag("session_row_keep-me").assertIsDisplayed()
        assertTrue(server.hasSession("delete-me"))
        assertFalse(server.requests.any { it.method == "DELETE" })
        screenshot("10-removed-session")
    }

    @Test
    fun removedSessionStaysGoneAfterReload_andServerKeepsIt() {
        server.addSession(FakeSession(id = "delete-me", title = "Temporary session"))
        server.addSession(FakeSession(id = "keep-me", title = "Keep session"))
        launchActivity()
        waitForTag("session_row_delete-me")
        waitForTag("session_row_keep-me")

        onNodeWithTag("session_menu_delete-me").performClick()
        waitForTag("session_remove_delete-me")
        onNodeWithTag("session_remove_delete-me").performClick()
        waitForTag("delete_confirm")
        onNodeWithTag("delete_confirm").performClick()
        waitUntil { !hasTag("session_row_delete-me") }
        assertTrue(server.hasSession("delete-me"))
        assertFalse(server.requests.any { it.method == "DELETE" })

        val getsBeforeReturn = server.requests.count {
            it.method == "GET" && it.path == "/sessions"
        }
        onNodeWithTag("session_row_keep-me").performClick()
        waitForTag("chat_input")
        onNodeWithTag("chat_back").performClick()
        waitUntil {
            server.requests.count {
                it.method == "GET" && it.path == "/sessions"
            } > getsBeforeReturn
        }
        waitForTag("session_row_keep-me")
        waitUntil { !hasTag("sessions_reloading") }
        assertFalse(hasTag("session_row_delete-me"))
        assertFalse(server.requests.any { it.method == "DELETE" })
    }

    @Test
    fun pullDown_refreshesAndShowsTheContentIndicator() {
        server.addSession(FakeSession(id = "pull-1", title = "Pull session"))
        launchActivity()
        waitForTag("session_row_pull-1")
        assertFalse(hasTag("sessions_reloading"))

        server.sessionListGate = CountDownLatch(1)
        onNodeWithTag("sessions_list").performTouchInput { swipeDown() }
        waitForTag("sessions_reloading")
        screenshot("20-pull-refresh")

        server.addSession(FakeSession(id = "pulled-1", title = "Pulled session"))
        addLocalSession("pulled-1")
        server.sessionListGate?.countDown()
        waitForTag("session_row_pulled-1")
        waitUntil { !hasTag("sessions_reloading") }
        onNodeWithTag("session_row_pull-1").assertIsDisplayed()

        val getsBeforeFastPull = server.requests.count {
            it.method == "GET" && it.path == "/sessions"
        }
        onNodeWithTag("sessions_list").performTouchInput { swipeDown() }
        waitUntil {
            server.requests.count {
                it.method == "GET" && it.path == "/sessions"
            } > getsBeforeFastPull
        }
        waitUntil { !hasTag("sessions_reloading") }
    }

    @Test
    fun deleteDialog_fitsLargerAccessibilityFontScale() {
        assertDeleteDialogStyleUsesDesignTokens()
        server.addSession(FakeSession(id = "large-font", title = "Large font session"))
        val previousFontScale = currentFontScale()
        var failure: Throwable? = null
        try {
            setFontScale(1.5f)
            launchActivity()
            waitForFontScale(1.5f)
            waitForTag("session_row_large-font")
            onNodeWithTag("session_menu_large-font").performClick()
            waitForTag("session_remove_large-font")
            onNodeWithTag("session_remove_large-font").performClick()
            waitForTag("delete_dialog")
            waitForText("Remove from list?")
            onNodeWithText("Remove from list?").assertIsDisplayed()
            onNodeWithText(
                "\"Large font session\" will be removed from this device's list. The session stays on the server.",
            ).assertIsDisplayed()
            assertDeleteDialogLayout(
                title = "Remove from list?",
                body = "\"Large font session\" will be removed from this device's list. The session stays on the server.",
            )
            onNodeWithTag("delete_cancel").assertIsDisplayed().assertIsEnabled()
            onNodeWithTag("delete_confirm").assertIsDisplayed().assertIsEnabled()
            screenshot("09-delete-dialog-large-font")
            onNodeWithTag("delete_cancel").performClick()
            waitUntil { !hasText("Remove from list?") }
        } catch (error: Throwable) {
            failure = error
        }
        try {
            setFontScale(previousFontScale)
            waitForFontScale(previousFontScale)
        } catch (restoreError: Throwable) {
            if (failure != null) {
                failure.addSuppressed(restoreError)
            } else {
                failure = AssertionError(
                    "Could not restore font scale to $previousFontScale",
                    restoreError,
                )
            }
        }
        scenario?.close()
        scenario = null
        failure?.let { throw it }
    }

    @Test
    fun emptyList_createsPhoneSession_andOpensChat() {
        launchActivity(seedLocalList = false, vpnConnected = true)
        waitForTag("new_session")
        onNodeWithTag("new_session").assertIsDisplayed()
        assertFalse(hasTag("chat_input"))
        assertFalse(server.requests.any { it.method == "POST" && it.path == "/sessions" })
        screenshot("11-fresh-install")
        onNodeWithTag("new_session").performClick()
        waitForTag("chat_input")
        waitForText("No messages yet")
        assertTrue(compose.onAllNodesWithText("(untitled)").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText("Voice session").fetchSemanticsNodes().isEmpty())
        screenshot("11-created-session-chat")
        val create = server.requests.single { it.method == "POST" && it.path == "/sessions" }
        val body = JSONObject(create.body)
        assertEquals("", body.getString("title"))
        assertEquals("phone", body.getString("channel"))
        assertEquals("general", body.getString("agent"))
        assertFalse(body.has("device"))

        onNodeWithTag("chat_input").performTextInput("Plan the garden")
        waitUntilTagEnabled("chat_send")
        onNodeWithTag("chat_send").performClick()
        waitForText(fixtureReplyAnswer())
        onNodeWithTag("chat_back").performClick()
        waitForTag("session_row_new-session-1")
        waitForText("Plan the garden")
        onNodeWithText("Plan the garden").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("(untitled)").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText("Voice session").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun addExisting_showsFixtureSessionFromSharedFixtures() {
        val fixtureText = InstrumentationRegistry.getInstrumentation().context.assets
            .open("session-with-pages.json")
            .bufferedReader(Charsets.UTF_8)
            .use { it.readText() }
        val session = JSONObject(fixtureText).getJSONArray("sessions").getJSONObject(0)
        val sessionId = session.getString("id")
        val title = session.getString("title")
        val firstMessage = session.getJSONArray("messages").getJSONObject(0).getString("text")

        launchActivity(vpnConnected = true, seedLocalList = false)
        waitForTag("add_existing")
        onNodeWithTag("add_existing").performClick()
        waitForAddExistingRow("add_existing_row_$sessionId")
        onNodeWithText(title).assertIsDisplayed()
        screenshot("14-add-existing-fixture-session")
        onNodeWithTag("add_existing_row_$sessionId").performClick()
        waitForTag("chat_input")
        waitForText(firstMessage)
        assertTrue(
            server.requests.any { it.method == "GET" && it.path == "/sessions/$sessionId/history" },
        )
    }

    @Test
    fun listFailure_showsError_andRetryLoadsSessions() {
        server.addSession(FakeSession(id = "retry-1", title = "Recovered session"))
        server.failNextSessionList = true
        launchActivity()
        waitForText("Bridge unavailable")
        onNodeWithText("Retry").assertIsDisplayed()
        screenshot("12-list-error")

        onNodeWithText("Retry").performClick()
        waitForTag("session_row_retry-1")
        onNodeWithText("Sessions").assertIsDisplayed()
        screenshot("13-list-recovered")
        assertTrue(server.requests.count { it.path == "/sessions" } >= 2)
    }

    @Test
    fun sessionLoadTiming_comparesLegacySerialWithAggregate() {
        val count = 10
        for (index in 0 until count) {
            server.addSession(
                FakeSession(
                    id = "timing-$index",
                    title = "Timing session $index",
                    messages = mutableListOf(FakeMessage("assistant", "Timing preview $index")),
                ),
            )
        }
        val delayMs = 470L
        server.historyDelayMs = delayMs
        server.cachePreviewDelay = true
        val client = HttpBridgeClient(server.baseUrl)

        val legacyMs = offMain {
            val start = System.nanoTime()
            val sessions = client.sessions(limit = 10)
            sessions.forEach { client.history(it.id, limit = 5) }
            elapsedMs(start)
        }
        val cold = offMain {
            val start = System.nanoTime()
            val sessions = client.sessionsWithMessages(limit = 10, historyLimit = 5)
            elapsedMs(start) to sessions
        }
        val aggregateColdMs = cold.first
        val warmStart = System.nanoTime()
        offMain { client.sessionsWithMessages(limit = 10, historyLimit = 5) }
        val aggregateWarmMs = elapsedMs(warmStart)

        server.resetPreviewCache()
        val beforeUi = server.requests.size
        val uiStart = System.nanoTime()
        launchActivity()
        waitForTag("session_row_timing-0")
        val firstRowMs = elapsedMs(uiStart)
        // Wait for the aggregate previews so every row carries its preview text before
        // the LazyColumn scrolls the last row into composition.
        waitForText("Timing preview 0")
        // The list is a LazyColumn: the last row is only composed after scrolling to it.
        compose.onNodeWithTag("sessions_list")
            .performScrollToNode(androidx.compose.ui.test.hasText("Timing preview ${count - 1}"))
        waitForText("Timing preview ${count - 1}")
        val allPreviewsMs = elapsedMs(uiStart)
        val uiRequests = server.requests.drop(beforeUi)

        val line = "session-load timing (emulator, $count sessions, $delayMs ms per " +
            "history): legacy serial $legacyMs ms; aggregate cold $aggregateColdMs ms; " +
            "aggregate warm $aggregateWarmMs ms; ui cold first row $firstRowMs ms; " +
            "ui cold all previews $allPreviewsMs ms"
        Log.i("SessionLoadTiming", line)
        shellCommand("mkdir -p /data/local/tmp/agenteverywhere-e2e")
        shellCommand(
            "echo '$line' >> /data/local/tmp/agenteverywhere-e2e/session-load-timings.txt",
        )

        assertTrue(cold.second.all { it.messages.isNotEmpty() })
        assertTrue("legacy $legacyMs ms vs aggregate $aggregateColdMs ms", legacyMs > aggregateColdMs * 2)
        assertTrue("cold $aggregateColdMs ms vs warm $aggregateWarmMs ms", aggregateWarmMs < aggregateColdMs)
        assertTrue(uiRequests.any { it.method == "GET" && it.path == "/sessions" && it.query == "limit=10" })
        assertTrue(uiRequests.any { it.method == "GET" && it.path == "/sessions" && it.query == "limit=10&history=5" })
        assertFalse(uiRequests.any { it.path.endsWith("/history") })
    }

    @Test
    fun reload_usesContentIndicator_andKeepsStatusPillDistinct() {
        server.addSession(FakeSession(id = "reload-1", title = "Reload target"))
        launchActivity(vpnConnected = true)
        waitForTag("session_row_reload-1")
        assertFalse(hasTag("sessions_reloading"))
        assertStatusIconsVisible()
        val connectedBounds = statusBounds()

        onNodeWithTag("session_row_reload-1").performClick()
        waitForTag("chat_input")
        server.sessionListGate = CountDownLatch(1)
        onNodeWithTag("chat_back").performClick()

        waitForTag("sessions_reloading")
        waitForText("Bridge checking")
        onNodeWithText("Reloading sessions").assertIsDisplayed()
        onNodeWithText("Bridge checking").assertIsDisplayed()
        assertStatusIconsVisible()
        assertSameStatusBounds(connectedBounds, statusBounds())
        val header = compose.onNodeWithTag("sessions_header").fetchSemanticsNode().boundsInRoot
        val indicator = compose.onNodeWithTag("sessions_reloading").fetchSemanticsNode().boundsInRoot
        val newSession = compose.onNodeWithTag("new_session").fetchSemanticsNode().boundsInRoot
        assertTrue(header.bottom <= indicator.top)
        assertTrue(indicator.bottom <= newSession.top)
        val progress = compose.onAllNodes(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo),
        ).fetchSemanticsNodes()
        assertEquals(1, progress.size)
        val progressBounds = progress.single().boundsInRoot
        assertTrue(header.bottom <= progressBounds.top)
        assertTrue(progressBounds.bottom <= newSession.top)
        assertTrue(progress.none { it.boundsInRoot.overlaps(header) })
        assertTrue(progress.none { it.boundsInRoot.overlaps(newSession) })
        screenshot("17-sessions-reloading")

        server.sessionListGate?.countDown()
        waitUntil { !hasTag("sessions_reloading") }
        waitUntil { !hasText("Bridge checking") }
        onNodeWithTag("new_session").assertIsDisplayed()
        assertStatusIconsVisible()
        assertSameStatusBounds(connectedBounds, statusBounds())
        screenshot("18-sessions-reloaded")
    }

    @Test
    fun bridgeOffline_showsOfflinePillWithoutReloadIndicator() {
        server.addSession(FakeSession(id = "offline-1", title = "Offline session"))
        server.stop()
        launchActivity(vpnConnected = true, seedLocalList = false)
        waitForText("Bridge offline")
        onNodeWithText("Bridge offline").assertIsDisplayed()
        assertStatusIconsVisible()
        assertFalse(hasTag("sessions_reloading"))
        onNodeWithText("Retry").assertIsDisplayed()
        waitForTag("new_session")
        onNodeWithTag("new_session").assertIsNotEnabled()
        onNodeWithTag("add_existing").assertIsNotEnabled()
        screenshot("19-bridge-offline")
    }

    @Test
    fun addExisting_searchesAddsOpensChat_andShowsLavishPageIndicator() {
        server.addSession(
            FakeSession(
                id = "old-1",
                title = "Garden plan",
                kind = "work",
                updated = 100,
                messages = mutableListOf(FakeMessage("assistant", "Old preview")),
            ),
        )
        server.addSession(
            FakeSession(
                id = "new-1",
                title = "Latest session",
                updated = 300,
                pages = listOf("https://opencode-server.tail310833.ts.net:4387/session/abc123"),
                messages = mutableListOf(FakeMessage("assistant", "New preview")),
            ),
        )
        server.addSession(FakeSession(id = "mid-1", title = "Middle chat", updated = 200))

        launchActivity(vpnConnected = true, seedLocalList = false)
        waitForTag("add_existing")
        onNodeWithTag("add_existing").performClick()
        waitForTag("add_existing_dialog")
        waitForTag("add_existing_row_new-1")
        waitForTag("add_existing_row_mid-1")
        val newBounds = compose.onNodeWithTag("add_existing_row_new-1")
            .fetchSemanticsNode().boundsInRoot
        val midBounds = compose.onNodeWithTag("add_existing_row_mid-1")
            .fetchSemanticsNode().boundsInRoot
        assertTrue("newest server session is listed first", newBounds.bottom <= midBounds.top)
        onNodeWithText("New preview").assertIsDisplayed()
        screenshot("24-add-existing")

        onNodeWithTag("add_existing_search").performTextInput("garden")
        waitUntil { !hasTag("add_existing_row_new-1") }
        waitForTag("add_existing_row_old-1")
        screenshot("25-add-existing-search")
        onNodeWithTag("add_existing_row_old-1").performClick()

        waitForTag("chat_input")
        assertFalse(hasTag("add_existing_dialog"))
        waitForText("Old preview")
        onNodeWithTag("chat_back").performClick()
        waitForTag("session_row_old-1")

        onNodeWithTag("add_existing").performClick()
        waitForAddExistingRow("add_existing_row_new-1")
        onNodeWithTag("add_existing_row_new-1").performClick()
        waitForTag("chat_input")
        onNodeWithTag("chat_back").performClick()
        waitForTag("session_row_new-1")
        waitForTag("session_page_new-1")
        screenshot("26-lavish-page-indicator")
    }

    @Test
    fun lavishMessageButtons_openPopupAndDisableOffline() {
        val one = "https://opencode-server.tail310833.ts.net:4387/session/abc123"
        val two = "https://opencode-server.tail310833.ts.net:4387/session/def456"
        server.addSession(
            FakeSession(
                id = "lavish-chat",
                title = "Lavish chat",
                pages = listOf(one, two),
                messages = mutableListOf(
                    FakeMessage("user", "Show the reviews", 100),
                    FakeMessage("assistant", "Pages: $one and $two", 200),
                ),
            ),
        )

        launchActivity(vpnConnected = true)
        waitForTag("session_row_lavish-chat")
        onNodeWithTag("session_row_lavish-chat").performClick()
        waitForTag("chat_input")
        waitForTag("message_page_$one")
        waitForTag("message_page_$two")
        val firstBounds = onNodeWithTag("message_page_$one")
            .fetchSemanticsNode().boundsInRoot
        val secondBounds = onNodeWithTag("message_page_$two")
            .fetchSemanticsNode().boundsInRoot
        assertTrue("multiple page buttons stack", secondBounds.top >= firstBounds.bottom)
        screenshot("27-lavish-buttons")

        onNodeWithTag("message_page_$one").performClick()
        waitForTag("page_overlay")
        waitForTag("page_close")
        screenshot("28-lavish-popup")
        onNodeWithTag("page_close").performClick()
        waitUntil { !hasTag("page_overlay") }
        onNodeWithTag("chat_back").performClick()
        waitForTag("session_row_lavish-chat")

        launchActivity(vpnConnected = false)
        waitForTag("session_row_lavish-chat")
        onNodeWithTag("session_row_lavish-chat").performClick()
        waitForTag("chat_input")
        waitForTag("message_page_$one")
        onNodeWithTag("message_page_$one").assertIsNotEnabled()
        screenshot("29-lavish-buttons-offline")
    }

    @Test
    fun swipeRevealsDelete_andConfirmsOnlyLocalRemoval() {
        server.addSession(FakeSession(id = "swipe-1", title = "Swipe session"))
        launchActivity(vpnConnected = true)
        waitForTag("session_row_swipe-1")
        assertFalse(hasTag("session_swipe_delete_swipe-1"))
        onNodeWithTag("session_row_swipe-1").performTouchInput { swipeLeft() }
        waitForTag("session_swipe_delete_swipe-1")
        onNodeWithTag("session_swipe_delete_swipe-1").performClick()
        waitForTag("delete_dialog")
        onNodeWithText("Remove from list?").assertIsDisplayed()
        onNodeWithTag("delete_confirm").performClick()
        waitUntil { !hasTag("session_row_swipe-1") }
        assertTrue(server.hasSession("swipe-1"))
        assertFalse(server.requests.any { it.method == "DELETE" })
    }

    @Test
    fun statusIcons_stayVisibleWithSuccessTone_onListChatAndDecision() {
        server.addSession(FakeSession(id = "status-chat", title = "Status chat"))
        server.addSession(
            FakeSession(id = "status-decision", title = "Status decision", kind = "decision"),
        ).setCard(
            "status-decision",
            FakeCard(
                title = "Status card",
                questions = listOf(
                    FakeQuestion(
                        id = "q1",
                        label = "Continue?",
                        options = listOf(FakeOption("yes", "Yes"), FakeOption("no", "No")),
                    ),
                ),
            ),
        )

        launchActivity(vpnConnected = true)
        waitForTag("session_row_status-chat")
        assertStatusIconsVisible()
        assertFalse(hasText("Bridge checking"))
        assertFalse(hasText("Bridge offline"))
        assertFalse(hasText("VPN offline"))
        screenshot("20-status-connected-list")

        onNodeWithTag("session_row_status-chat").performClick()
        waitForTag("chat_input")
        waitUntil { !hasText("Bridge checking") }
        assertStatusIconsVisible()
        screenshot("21-status-connected-chat")

        onNodeWithTag("chat_back").performClick()
        waitForTag("session_row_status-decision")
        onNodeWithTag("session_row_status-decision").performClick()
        waitForText("Status card")
        assertStatusIconsVisible()
        screenshot("22-status-connected-decision")
    }

    @Test
    fun statusIcons_stayVisibleInPlace_duringCheckingAndOfflineOnChatAndDecision() {
        server.addSession(FakeSession(id = "state-chat", title = "State chat"))
        server.addSession(
            FakeSession(id = "state-decision", title = "State decision", kind = "decision"),
        ).setCard(
            "state-decision",
            FakeCard(
                title = "State card",
                questions = listOf(
                    FakeQuestion(
                        id = "q1",
                        label = "Continue?",
                        options = listOf(FakeOption("yes", "Yes")),
                    ),
                ),
            ),
        )

        server.historyGate = CountDownLatch(1)
        launchActivity(
            sessionId = "state-chat",
            title = "State chat",
            kind = "general",
            vpnConnected = true,
        )
        waitForText("Bridge checking")
        assertStatusIconsVisible()
        val chatCheckingBounds = statusBounds()
        screenshot("23-status-chat-checking")

        server.historyGate?.countDown()
        waitUntil { !hasText("Bridge checking") }
        assertStatusIconsVisible()
        val chatConnectedBounds = statusBounds()
        assertSameStatusBounds(chatCheckingBounds, chatConnectedBounds)

        server.cardGate = CountDownLatch(1)
        launchActivity(
            sessionId = "state-decision",
            title = "State decision",
            kind = "decision",
            vpnConnected = true,
        )
        waitForText("Bridge checking")
        assertStatusIconsVisible()
        val decisionCheckingBounds = statusBounds()
        screenshot("24-status-decision-checking")

        server.cardGate?.countDown()
        waitUntil { !hasText("Bridge checking") }
        waitForText("State card")
        assertStatusIconsVisible()
        val decisionConnectedBounds = statusBounds()
        assertSameStatusBounds(decisionCheckingBounds, decisionConnectedBounds)

        server.stop()
        launchActivity(
            sessionId = "state-chat",
            title = "State chat",
            kind = "general",
            vpnConnected = true,
        )
        waitForText("Bridge offline")
        assertStatusIconsVisible()
        assertSameStatusBounds(chatConnectedBounds, statusBounds())
        screenshot("25-status-chat-offline")

        launchActivity(
            sessionId = "state-decision",
            title = "State decision",
            kind = "decision",
            vpnConnected = true,
        )
        waitForText("Bridge offline")
        assertStatusIconsVisible()
        assertSameStatusBounds(decisionConnectedBounds, statusBounds())
        screenshot("26-status-decision-offline")
    }

    @Test
    fun chatReopensFromCache_andFetchesOnlyNewTailAfterHashCheck() {
        val messages = mutableListOf(
            FakeMessage("user", "Old question", 1_000L),
            FakeMessage("assistant", "Old answer", 2_000L),
        )
        server.addSession(
            FakeSession(id = "cache-1", title = "Cached chat", messages = messages),
        )
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cacheDir = File(context.filesDir, "chat-cache")

        launchActivity()
        waitForTag("session_row_cache-1")
        onNodeWithTag("session_row_cache-1").performClick()
        waitForTag("chat_input")
        waitForText("Old answer")
        waitUntil { cacheDir.listFiles()?.isNotEmpty() == true }

        scenario?.close()
        scenario = null
        server.requests.clear()

        launchActivity(sessionId = "cache-1", title = "Cached chat", kind = "general")
        waitForTag("chat_input")
        waitForText("Old answer")
        waitUntil {
            server.requests.any { it.path == "/sessions/cache-1/history/hash" }
        }
        waitUntil { !hasText("Bridge checking") }
        assertFalse(
            server.requests.any { it.method == "GET" && it.path == "/sessions/cache-1/history" },
        )
        assertEquals(1, compose.onAllNodesWithText("Old answer").fetchSemanticsNodes().size)

        scenario?.close()
        scenario = null
        messages.add(FakeMessage("assistant", "New answer", 3_000L))
        server.requests.clear()

        launchActivity(sessionId = "cache-1", title = "Cached chat", kind = "general")
        waitForTag("chat_input")
        waitForText("Old answer")
        waitForText("New answer")
        waitUntil {
            server.requests.any {
                it.method == "GET" &&
                    it.path == "/sessions/cache-1/history" &&
                    it.query.contains("after=")
            }
        }
        assertEquals(1, compose.onAllNodesWithText("Old answer").fetchSemanticsNodes().size)
        assertEquals(1, compose.onAllNodesWithText("New answer").fetchSemanticsNodes().size)
    }

    @Test
    fun cachedLongChat_reopensAtNewestMessage_andShowsNewTail() {
        val messages = (1..30).flatMap { index ->
            listOf(
                FakeMessage("user", "Long question $index", 1_000L * (index * 2 - 1)),
                FakeMessage("assistant", "Long answer $index", 1_000L * (index * 2)),
            )
        }.toMutableList()
        server.addSession(
            FakeSession(id = "cache-long", title = "Long cached chat", messages = messages),
        )
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cacheDir = File(context.filesDir, "chat-cache")

        launchActivity()
        waitForTag("session_row_cache-long")
        onNodeWithTag("session_row_cache-long").performClick()
        waitForTag("chat_input")
        waitForText("Long answer 30")
        onNodeWithText("Long answer 30").assertIsDisplayed()
        waitUntil { cacheDir.listFiles()?.isNotEmpty() == true }

        scenario?.close()
        scenario = null
        server.requests.clear()

        launchActivity(sessionId = "cache-long", title = "Long cached chat", kind = "general")
        waitForTag("chat_input")
        waitForText("Long answer 30")
        onNodeWithText("Long answer 30").assertIsDisplayed()
        waitUntil {
            server.requests.any { it.path == "/sessions/cache-long/history/hash" }
        }
        waitUntil { !hasText("Bridge checking") }
        assertFalse(
            server.requests.any { it.method == "GET" && it.path == "/sessions/cache-long/history" },
        )
        assertEquals(1, compose.onAllNodesWithText("Long answer 30").fetchSemanticsNodes().size)

        scenario?.close()
        scenario = null
        messages.add(FakeMessage("assistant", "Brand new answer", 99_000L))
        server.requests.clear()

        launchActivity(sessionId = "cache-long", title = "Long cached chat", kind = "general")
        waitForTag("chat_input")
        waitForText("Brand new answer")
        onNodeWithText("Brand new answer").assertIsDisplayed()
        assertEquals(1, compose.onAllNodesWithText("Brand new answer").fetchSemanticsNodes().size)
        assertEquals(1, compose.onAllNodesWithText("Long answer 30").fetchSemanticsNodes().size)
    }

    @Test
    fun notificationIntent_opensChat_andNewIntentSwitchesToDecision() {
        server.addSession(FakeSession(id = "chat-1", title = "Deep_linked_chat"))
        server.addSession(FakeSession(id = "decision-1", title = "Deep_linked_decision", kind = "decision"))
            .setCard(
                "decision-1",
                FakeCard(
                    title = "Deep linked decision",
                    questions = listOf(
                        FakeQuestion(
                            id = "q1",
                            label = "Proceed?",
                            options = listOf(
                                FakeOption("yes", "Yes"),
                                FakeOption("no", "No"),
                            ),
                        ),
                    ),
                ),
            )
        launchActivity(sessionId = "chat-1", title = "Deep_linked_chat", kind = "general")
        waitForTag("chat_input")
        onNodeWithText("Deep_linked_chat").assertIsDisplayed()

        launchActivity(
            sessionId = "decision-1",
            title = "Deep_linked_decision",
            kind = "decision",
            reuseTask = true,
            withBridgeUrl = false,
        )
        waitForTag("decision_send")
        onNodeWithText("Proceed?").assertIsDisplayed()
        assertEquals(server.baseUrl, NotificationReplyService.bridgeUrl)
        screenshot("14-deep-link-decision")
    }

    @Test
    fun watchService_showsStandingNotification_withStopAction() {
        launchActivity()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = context.getSystemService(NotificationManager::class.java)
        waitUntil {
            manager.activeNotifications.any { it.id == PhoneWatchService.NOTIFICATION_ID }
        }
        val notification = manager.activeNotifications
            .first { it.id == PhoneWatchService.NOTIFICATION_ID }
            .notification
        assertEquals(
            "Agent Everywhere läuft",
            notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString(),
        )
        val stop = notification.actions.orEmpty().firstOrNull { it.title.toString() == "Stop" }
        assertTrue("standing notification offers a Stop action", stop != null)

        stop!!.actionIntent.send()
        waitUntil {
            manager.activeNotifications.none { it.id == PhoneWatchService.NOTIFICATION_ID }
        }
    }

    @Test
    fun backgroundAnswerWatch_postsOneMessagingCard_andDoesNotRepeatIt() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = context.getSystemService(NotificationManager::class.java)
        File(context.filesDir, "answer-watch.json").delete()
        // A card left over from an earlier failed run would satisfy the waits below.
        manager.cancel(notificationId("watch-1"))
        manager.cancel(notificationId("watch-2"))
        VisibleChat.phoneSessionId = null
        server.addSession(
            FakeSession(
                id = "watch-1",
                title = "Background watch",
                messages = mutableListOf(FakeMessage("assistant", "Old answer", 1_000L)),
            ),
        )
        val client = HttpBridgeClient(server.baseUrl)

        // The first poll only remembers the answers that are already there.
        assertTrue(pollAnswerWatch(context, client = client).isEmpty())

        server.answer("watch-1", "Fresh answer", 2_000L)
        assertEquals(listOf("watch-1"), pollAnswerWatch(context, client = client))

        val posted = waitForNotification(manager, notificationId("watch-1")).notification
        val style = NotificationCompat.MessagingStyle
            .extractMessagingStyleFromNotification(posted)!!
        assertEquals("Background watch", style.conversationTitle.toString())
        assertEquals("Fresh answer", style.messages.last().text.toString())
        assertTrue(
            "the card has no reply action",
            posted.actions.any { action ->
                action.remoteInputs?.any { it.resultKey == REPLY_RESULT_KEY } == true
            },
        )
        assertTrue(
            "updates re-alert",
            (posted.flags and Notification.FLAG_ONLY_ALERT_ONCE) != 0,
        )
        assertNotNull("tapping the card does not open the session", posted.contentIntent)

        assertTrue(pollAnswerWatch(context, client = client).isEmpty())

        // An answer that arrives while its chat is open goes to the quiet channel.
        server.addSession(
            FakeSession(
                id = "watch-2",
                title = "Second watch",
                messages = mutableListOf(FakeMessage("assistant", "Seed", 4_000L)),
            ),
        )
        assertTrue(pollAnswerWatch(context, client = client).isEmpty())
        VisibleChat.phoneSessionId = "watch-2"
        server.answer("watch-2", "Quiet answer", 5_000L)
        assertEquals(listOf("watch-2"), pollAnswerWatch(context, client = client))
        val quiet = waitForNotification(manager, notificationId("watch-2")).notification
        assertEquals(messageChannelId(quiet = true), quiet.channelId)
        VisibleChat.phoneSessionId = null

        manager.cancel(notificationId("watch-1"))
        manager.cancel(notificationId("watch-2"))
        File(context.filesDir, "answer-watch.json").delete()
    }

    @Test
    fun answerNotification_onePerSession_keepsTheText_andStopsWhileItsChatIsOpen() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = context.getSystemService(NotificationManager::class.java)
        val sessionId = "notify-1"
        val title = "Locked_screen_chat"
        server.addSession(FakeSession(id = sessionId, title = title))
        cancelAnswerNotification(context, sessionId)

        fun active() = manager.activeNotifications.filter { it.id == notificationId(sessionId) }
        fun styleOf(notification: Notification) =
            NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)!!

        postAnswerNotification(
            context,
            sessionId,
            title,
            Message("assistant", "First **answer**", 1_000L),
            SessionKind.GENERAL,
        )
        compose.waitUntil(5_000) { active().isNotEmpty() }
        val first = active().single().notification
        assertEquals(title, styleOf(first).conversationTitle.toString())
        assertEquals("First answer", styleOf(first).messages.single().text.toString())
        assertEquals(Notification.VISIBILITY_PUBLIC, first.visibility)
        assertEquals(
            "every answer alerts",
            0,
            first.flags and Notification.FLAG_ONLY_ALERT_ONCE,
        )
        assertTrue(
            first.actions.any { action ->
                action.remoteInputs?.any { it.resultKey == REPLY_RESULT_KEY } == true
            },
        )

        postAnswerNotification(
            context,
            sessionId,
            title,
            Message("assistant", "Second answer", 2_000L),
            SessionKind.GENERAL,
        )
        compose.waitUntil(5_000) {
            styleOf(active().single().notification).messages.last().text.toString() == "Second answer"
        }
        assertEquals("one card per session", 1, active().size)

        launchActivity(sessionId = sessionId, title = title, kind = "general")
        waitForTag("chat_input")
        compose.waitUntil(5_000) { active().isEmpty() }

        postAnswerNotification(
            context,
            sessionId,
            title,
            Message("assistant", "While open", 3_000L),
            SessionKind.GENERAL,
        )
        assertTrue("no card while the chat is open", active().isEmpty())

        scenario?.close()
        scenario = null
        postAnswerNotification(
            context,
            sessionId,
            title,
            Message("assistant", "After close", 4_000L),
            SessionKind.GENERAL,
        )
        compose.waitUntil(5_000) { active().isNotEmpty() }
        assertEquals(
            "After close",
            styleOf(active().single().notification).messages.last().text.toString(),
        )
        cancelAnswerNotification(context, sessionId)
    }

    @Test
    fun slowHistory_showsHeaderAndRowsBeforePreviews() {
        val gate = CountDownLatch(1)
        server.historyGate = gate
        server.addSession(
            FakeSession(
                id = "slow-1",
                title = "Slow preview",
                messages = mutableListOf(FakeMessage("assistant", "Loaded later")),
            ),
        )

        launchActivity()
        waitForTag("session_row_slow-1")
        onNodeWithText("Sessions").assertIsDisplayed()
        onNodeWithText("Slow preview").assertIsDisplayed()
        onNodeWithText("No messages yet").assertIsDisplayed()
        screenshot("17-slow-history-shell")

        gate.countDown()
        waitForText("Loaded later")
        onNodeWithText("Loaded later").assertIsDisplayed()
    }

    // NotificationManagerService posts on its own worker, so an immediate query can
    // miss a card that is already on its way.
    private fun waitForNotification(
        manager: NotificationManager,
        id: Int,
    ): StatusBarNotification {
        val deadline = System.currentTimeMillis() + 5_000
        while (true) {
            manager.activeNotifications.firstOrNull { it.id == id }?.let { return it }
            if (System.currentTimeMillis() > deadline) fail("notification $id was not posted")
            Thread.sleep(50)
        }
    }

    @Test
    fun factoryRunTree_showsChildrenShellCall_andOpensChat() {
        val childUpdated = 1_700_000_200_000L
        server.addSession(
            FakeSession(
                id = "run-parent",
                title = "Nightly factory run",
                kind = "factory",
                agent = "general",
                status = "done",
                updated = 1_700_000_300_000L,
            ),
        )
        server.addSession(
            FakeSession(
                id = "run-child",
                title = "Build the app",
                kind = "factory",
                agent = "builder",
                parentId = "run-parent",
                status = "running",
                updated = childUpdated,
                messages = mutableListOf(FakeMessage("assistant", "Child answer")),
            ),
        )
        server.setToolCalls(
            "run-child",
            listOf(
                FakeToolCall(
                    id = "call_1",
                    command = "pytest -q",
                    status = "completed",
                    output = "12 passed",
                    time = childUpdated,
                ),
            ),
        )

        launchActivity()
        waitForTag("session_row_run-parent")
        waitForTag("session_row_run-child")
        waitForTag("session_children_running_run-parent")
        onNodeWithTag("session_children_running_run-parent").assertIsDisplayed()
        assertEquals(
            1,
            compose.onAllNodesWithText("Nightly factory run").fetchSemanticsNodes().size,
        )
        screenshot("30-run-overview")

        onNodeWithTag("session_row_run-parent").performClick()
        waitForTag("tree_list")
        waitForTag("tree_session_run-parent")
        waitForTag("tree_session_run-child")
        waitForTag("tree_depth_limit")
        onNodeWithText("Depth limit: 1 level").assertIsDisplayed()
        val parentLeft = onNodeWithTag("tree_session_run-parent")
            .fetchSemanticsNode().boundsInRoot.left
        val childLeft = onNodeWithTag("tree_session_run-child")
            .fetchSemanticsNode().boundsInRoot.left
        assertTrue("child row is indented under its parent", childLeft > parentLeft)
        val childMeta = compose.onNodeWithTag(
            "tree_session_run-child_meta", useUnmergedTree = true,
        ).fetchSemanticsNode().config[SemanticsProperties.Text]
            .joinToString("") { it.text }
        assertTrue(childMeta.contains("builder"))
        assertTrue(childMeta.contains("factory"))
        assertTrue(childMeta.contains("running"))
        assertTrue(Regex("\\d{2}:\\d{2}").containsMatchIn(childMeta))
        waitForTag("tree_tool_call_1")
        onNodeWithTag("tree_tool_call_1").assertIsDisplayed()
        val toolLeft = onNodeWithTag("tree_tool_call_1")
            .fetchSemanticsNode().boundsInRoot.left
        assertTrue("shell call sits indented below the child", toolLeft >= childLeft)
        screenshot("31-run-tree")

        onNodeWithTag("tree_tool_call_1").performClick()
        waitForTag("tool_output")
        onNodeWithText("pytest -q").assertIsDisplayed()
        onNodeWithText("12 passed").assertIsDisplayed()
        screenshot("32-tool-output")
        scenario?.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitForTag("tree_list")
        waitUntil { !hasTag("tool_output") }
        scenario?.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitForTag("session_row_run-parent")
        waitUntil { !hasTag("tree_list") }

        onNodeWithTag("session_row_run-parent").performClick()
        waitForTag("tree_session_run-child")
        onNodeWithTag("tree_session_run-child").performClick()
        waitForTag("chat_input")
        waitForText("Child answer")
        assertFalse(hasTag("tree_list"))
        screenshot("33-child-chat")
    }

    private fun launchActivity(
        sessionId: String? = null,
        title: String? = null,
        kind: String? = null,
        reuseTask: Boolean = false,
        withBridgeUrl: Boolean = true,
        vpnConnected: Boolean? = null,
        seedLocalList: Boolean = true,
    ) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        if (!reuseTask && seedLocalList) seedLocalListFromServer()
        val intent = Intent(context, MainActivity::class.java).apply {
            if (withBridgeUrl) putExtra(MainActivity.EXTRA_BRIDGE_URL, server.baseUrl)
            if (vpnConnected != null) putExtra(MainActivity.EXTRA_VPN_CONNECTED, vpnConnected)
            if (sessionId != null) putExtra("session_id", sessionId)
            if (title != null) putExtra("session_title", title)
            if (kind != null) putExtra("session_kind", kind)
            addFlags(
                if (reuseTask) {
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                } else {
                    Intent.FLAG_ACTIVITY_NEW_TASK
                },
            )
        }
        if (reuseTask) {
            context.startActivity(intent)
        } else {
            scenario?.close()
            scenario = ActivityScenario.launch(intent)
        }
    }

    // Compose semantics actions work before the activity window has focus, but Android
    // denies clipboard access until it does, so only clipboard tests wait for it. A system
    // dialog left over from boot (for example a launcher ANR dialog) can keep focus away
    // from every activity in the run; dismiss system dialogs once and log the window state
    // before giving up.
    private fun waitForWindowFocus() {
        if (waitForWindowFocusOnce(5_000)) return
        Log.i("E2E", "no app window focus after 5 s: ${windowFocusState()}")
        shellCommand("am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS")
        if (waitForWindowFocusOnce(10_000)) return
        val state = windowFocusState()
        Log.i("E2E", "window focus still missing: $state")
        throw AssertionError("activity window did not gain input focus: $state")
    }

    private fun waitForWindowFocusOnce(timeoutMs: Long): Boolean =
        try {
            compose.waitUntil(timeoutMillis = timeoutMs) {
                var focused = false
                try {
                    scenario?.onActivity { activity -> focused = activity.hasWindowFocus() }
                } catch (_: Exception) {
                }
                focused
            }
            true
        } catch (_: ComposeTimeoutException) {
            false
        }

    private fun windowFocusState(): String {
        var activityState = "no activity scenario"
        try {
            scenario?.onActivity { activity ->
                activityState = "hasWindowFocus=${activity.hasWindowFocus()} " +
                    "decorHasWindowFocus=${activity.window?.decorView?.hasWindowFocus()} " +
                    "isFinishing=${activity.isFinishing} isDestroyed=${activity.isDestroyed}"
            }
        } catch (error: Exception) {
            activityState = "activity state failed: $error"
        }
        val focus = runCatching {
            shellCommand("dumpsys window windows").lineSequence()
                .filter { "mCurrentFocus" in it || "mFocusedApp" in it }
                .joinToString(" | ")
        }.getOrElse { "focus query failed: $it" }
        return "$activityState; $focus"
    }

    private fun setFontScale(scale: Float) {
        shellCommand("settings put system font_scale $scale")
        val stored = shellCommand("settings get system font_scale").trim().toFloatOrNull()
        assertTrue(
            "font_scale write to $scale failed, device reports $stored",
            stored != null && abs(stored - scale) < 0.01f,
        )
    }

    private fun currentFontScale(): Float {
        var scale: Float? = null
        try {
            scenario?.onActivity { activity ->
                scale = activity.resources.configuration.fontScale
            }
        } catch (_: Exception) {
        }
        return scale ?: ApplicationProvider.getApplicationContext<Context>()
            .resources.configuration.fontScale
    }

    private fun waitForFontScale(expected: Float) {
        compose.waitUntil(timeoutMillis = 15_000) {
            abs(currentFontScale() - expected) < 0.05f
        }
    }

    private fun annotatedTextOf(text: String): AnnotatedString {
        val node = compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
        return node.config[SemanticsProperties.Text].firstOrNull { it.text == text }
            ?: throw AssertionError("'$text' missing from semantics text")
    }

    private fun textLayoutOf(text: String): TextLayoutResult {
        val node = compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
        val results = mutableListOf<TextLayoutResult>()
        val action = node.config[SemanticsActions.GetTextLayoutResult].action
        assertTrue("'$text' has no text layout action", action != null)
        assertTrue("'$text' layout action failed", action!!.invoke(results))
        assertTrue("'$text' produced no layout", results.isNotEmpty())
        return results.first()
    }

    private fun clickTextRange(text: String, range: String) {
        compose.waitForIdle()
        val start = text.indexOf(range)
        assertTrue("'$text' contains '$range'", start >= 0)
        val box = textLayoutOf(text).getBoundingBox(start)
        compose.onNodeWithText(text, useUnmergedTree = true).performTouchInput {
            click(Offset(box.center.x, box.center.y))
        }
        compose.waitForIdle()
    }

    private fun hasSpanStyle(
        text: String,
        substring: String,
        predicate: (SpanStyle) -> Boolean,
    ): Boolean {
        val formatted = annotatedTextOf(text)
        val start = formatted.text.indexOf(substring)
        if (start < 0) return false
        val end = start + substring.length
        return formatted.spanStyles.any {
            it.start <= start && it.end >= end && predicate(it.item)
        }
    }

    private fun assertDeleteDialogStyleUsesDesignTokens() {
        assertEquals(AeDeleteDialogStyle.shape, RoundedCornerShape(DesignTokens.Radius.Large.dp))
        assertEquals(
            AeDeleteDialogStyle.buttonShape,
            RoundedCornerShape(DesignTokens.Radius.Small.dp),
        )
        assertEquals(
            "Material3 extraLarge must not be a stadium shape",
            RoundedCornerShape(DesignTokens.Radius.Large.dp),
            aeShapes().extraLarge,
        )
        assertEquals(DesignTokens.Spacing.Space6.dp, AeDeleteDialogStyle.padding)
        assertEquals(DesignTokens.Spacing.Space4.dp, AeDeleteDialogStyle.horizontalInset)
        assertEquals(DesignTokens.Spacing.Space3.dp, AeDeleteDialogStyle.buttonSpacing)
        assertEquals(480f, AeDeleteDialogStyle.maxWidth.value, 0.01f)
    }

    private fun assertDeleteDialogLayout(title: String, body: String) {
        assertTextFullyLaidOut("delete_title", title)
        assertTextFullyLaidOut("delete_body", body)
        val density = ApplicationProvider.getApplicationContext<Context>()
            .resources.displayMetrics.density
        val padding = DesignTokens.Spacing.Space6.dp.value * density
        val gap = DesignTokens.Spacing.Space3.dp.value * density
        val tolerance = 1.5f

        val dialog = deleteDialogNode("delete_dialog").fetchSemanticsNode().boundsInRoot
        val titleBounds = deleteDialogNode("delete_title").fetchSemanticsNode().boundsInRoot
        val bodyBounds = deleteDialogNode("delete_body").fetchSemanticsNode().boundsInRoot
        val cancelBounds = deleteDialogNode("delete_cancel").fetchSemanticsNode().boundsInRoot
        val confirmBounds = deleteDialogNode("delete_confirm").fetchSemanticsNode().boundsInRoot

        assertTrue(
            "title starts inside the surface padding: ${titleBounds.left - dialog.left}",
            abs((titleBounds.left - dialog.left) - padding) <= tolerance,
        )
        assertTrue(
            "title ends inside the surface padding",
            abs((dialog.right - titleBounds.right) - padding) <= tolerance,
        )
        assertTrue(
            "title starts below the top padding",
            titleBounds.top - dialog.top >= padding - tolerance,
        )
        assertTrue(
            "body starts inside the surface padding",
            abs((bodyBounds.left - dialog.left) - padding) <= tolerance,
        )
        assertTrue(
            "body ends inside the surface padding",
            abs((dialog.right - bodyBounds.right) - padding) <= tolerance,
        )
        assertTrue("body starts below title", bodyBounds.top >= titleBounds.bottom)
        assertTrue("actions start below body", cancelBounds.top >= bodyBounds.bottom)
        assertTrue(
            "cancel starts inside the surface padding",
            abs((cancelBounds.left - dialog.left) - padding) <= tolerance,
        )
        assertTrue(
            "delete ends inside the surface padding",
            abs((dialog.right - confirmBounds.right) - padding) <= tolerance,
        )
        assertTrue(
            "actions stay inside the bottom padding",
            dialog.bottom - cancelBounds.bottom >= padding - tolerance,
        )
        assertTrue(
            "actions are separated by the token gap",
            confirmBounds.left - cancelBounds.right >= gap - tolerance,
        )
        assertTrue("actions sit on the same row", abs(cancelBounds.top - confirmBounds.top) <= tolerance)
    }

    private fun deleteDialogNode(tag: String) =
        compose.onNodeWithTag(tag, useUnmergedTree = true)

    private fun assertTextFullyLaidOut(tag: String, text: String) {
        val node = deleteDialogNode(tag).fetchSemanticsNode()
        assertTrue("$tag has text semantics", SemanticsProperties.Text in node.config)
        val shown = node.config[SemanticsProperties.Text].joinToString("") { it.text }
        assertEquals("$tag shows the full text", text, shown)
        val results = mutableListOf<TextLayoutResult>()
        val action = node.config[SemanticsActions.GetTextLayoutResult].action
        assertTrue("$tag has no text layout action", action != null)
        assertTrue(action!!.invoke(results))
        assertTrue(results.isNotEmpty())
        val layout = results.first()
        assertEquals(
            "$tag lays out every character",
            text.length,
            layout.getLineEnd(layout.lineCount - 1),
        )
        assertTrue("$tag fits its layout width", layout.size.width <= node.size.width + 1)
        assertTrue("$tag fits its layout height", layout.size.height <= node.size.height + 1)
        assertFalse("$tag has no visual overflow", layout.hasVisualOverflow)
    }

    private fun assertStatusIconsVisible() {
        onNodeWithTag("status_bridge").assertIsDisplayed()
        onNodeWithTag("status_vpn").assertIsDisplayed()
    }

    private fun statusBounds(): Pair<Rect, Rect> =
        compose.onNodeWithTag("status_bridge").fetchSemanticsNode().boundsInRoot to
            compose.onNodeWithTag("status_vpn").fetchSemanticsNode().boundsInRoot

    private fun assertSameStatusBounds(expected: Pair<Rect, Rect>, actual: Pair<Rect, Rect>) {
        for ((name, pair) in listOf("bridge" to (expected.first to actual.first), "vpn" to (expected.second to actual.second))) {
            val (before, after) = pair
            val tolerance = 0.5f
            assertEquals("$name icon left jumped", before.left, after.left, tolerance)
            assertEquals("$name icon top jumped", before.top, after.top, tolerance)
            assertEquals("$name icon right moved", before.right, after.right, tolerance)
            assertEquals("$name icon bottom moved", before.bottom, after.bottom, tolerance)
        }
    }

    private fun waitForTag(tag: String) {
        try {
            compose.waitUntil(timeoutMillis = 15_000) { hasTag(tag) }
        } catch (error: Throwable) {
            val tree = runCatching {
                compose.onRoot().printToString(maxDepth = 30)
            }.getOrElse { "no tree: $it" }
            Log.i("E2E", "waitForTag failed for '$tag':\n$tree")
            throw error
        }
    }

    // The Add Existing list loads from the bridge on every open, and the emulator can
    // stop delivering frames for many seconds while the dialog opens (run 51347602803:
    // no app frame for 15 s, the IME inset animations were force-finished 8-10 s after
    // the open). One bounded wait, one reopen and a second bounded wait ride out such a
    // stall; a rendered dialog without the row is a real failure and is not retried.
    private fun waitForAddExistingRow(tag: String) {
        if (waitForAddExistingRowOnce(tag)) return
        Log.i("E2E", "Add Existing did not show $tag, reopening once: ${addExistingState()}")
        runCatching {
            onNodeWithTag("add_existing_close").performClick()
            waitUntil { !hasTag("add_existing_dialog") }
        }
        onNodeWithTag("add_existing").performClick()
        if (waitForAddExistingRowOnce(tag)) return
        val state = addExistingState()
        Log.i("E2E", "wait for $tag failed after reopening Add Existing: $state")
        throw AssertionError("Add Existing did not show $tag after a reopen: $state")
    }

    // True when the row showed. False only when the dialog rendered no load state at
    // all, which a reopen can recover; a dialog that rendered without the row throws.
    private fun waitForAddExistingRowOnce(tag: String): Boolean {
        val rendered = try {
            compose.waitUntil(timeoutMillis = 15_000) {
                hasTag(tag) || hasTag("add_existing_error") || hasTag("add_existing_empty") ||
                    (hasTag("add_existing_list") && !hasTag("add_existing_loading"))
            }
            true
        } catch (_: ComposeTimeoutException) {
            false
        }
        if (hasTag(tag)) return true
        if (rendered) {
            val state = addExistingState()
            Log.i("E2E", "Add Existing rendered without $tag: $state")
            throw AssertionError("Add Existing did not show $tag: $state")
        }
        return false
    }

    private fun addExistingState(): String {
        val search = runCatching {
            compose.onAllNodesWithTag("add_existing_search").fetchSemanticsNodes()
                .firstOrNull()?.config
        }.getOrNull()
        val query = if (search != null && SemanticsProperties.EditableText in search) {
            search[SemanticsProperties.EditableText].text
        } else {
            null
        }
        return "dialog=${hasTag("add_existing_dialog")} " +
            "loading=${hasTag("add_existing_loading")} " +
            "list=${hasTag("add_existing_list")} " +
            "empty=${hasTag("add_existing_empty")} " +
            "error=${hasTag("add_existing_error")} search='$query'"
    }

    private fun waitForText(text: String, timeout: Long = 15_000) {
        try {
            compose.waitUntil(timeoutMillis = timeout) { hasText(text) }
        } catch (error: Throwable) {
            val tree = runCatching {
                compose.onRoot().printToString(maxDepth = 30)
            }.getOrElse { "no tree: $it" }
            Log.i("E2E", "waitForText failed for '$text':\n$tree")
            throw error
        }
    }

    // The idle pull-to-refresh arrow is a determinate progress node (range 0..1).
    // Indeterminate spinners use ProgressBarRangeInfo.Indeterminate (current 0f, range 0f..0f);
    // counting them catches a second spinner driven by state.loading.
    private fun indeterminateProgressIndicatorCount(): Int =
        try {
            compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo))
                .fetchSemanticsNodes()
                .count {
                    it.config[SemanticsProperties.ProgressBarRangeInfo] == ProgressBarRangeInfo.Indeterminate
                }
        } catch (_: IllegalStateException) {
            0
        }

    private fun waitForInputText(text: String) {
        compose.waitUntil(timeoutMillis = 15_000) {
            try {
                val node = compose.onNodeWithTag("chat_input").fetchSemanticsNode()
                SemanticsProperties.EditableText in node.config &&
                    node.config[SemanticsProperties.EditableText].text.contains(text)
            } catch (_: AssertionError) {
                false
            } catch (_: IllegalStateException) {
                false
            }
        }
    }

    private fun paste(text: String) {
        waitForWindowFocus()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("chat composer paste", text))
        compose.onNodeWithTag("chat_input").performSemanticsAction(SemanticsActions.PasteText) { it() }
        compose.waitForIdle()
    }

    private fun waitForSelection(tag: String, expected: TextRange) {
        compose.waitUntil(timeoutMillis = 15_000) {
            val nodes = compose.onAllNodesWithTag(tag).fetchSemanticsNodes()
            nodes.isNotEmpty() &&
                SemanticsProperties.TextSelectionRange in nodes.first().config &&
                nodes.first().config[SemanticsProperties.TextSelectionRange] == expected
        }
    }

    private fun waitUntilTagEnabled(tag: String) {
        compose.waitUntil(timeoutMillis = 15_000) {
            val nodes = try {
                compose.onAllNodesWithTag(tag).fetchSemanticsNodes()
            } catch (_: IllegalStateException) {
                emptyList()
            }
            nodes.isNotEmpty() && nodes.none { SemanticsProperties.Disabled in it.config }
        }
    }

    // An activity start or onNewIntent delivery briefly leaves no Compose hierarchy attached.
    // Compose throws IllegalStateException for that moment; treat it as "not there yet" and
    // let waitUntil retry until the timeout.
    private fun hasTag(tag: String): Boolean =
        try {
            compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        } catch (_: IllegalStateException) {
            false
        }

    private fun hasText(text: String, substring: Boolean = false): Boolean =
        try {
            compose.onAllNodesWithText(text, substring = substring)
                .fetchSemanticsNodes()
                .isNotEmpty()
        } catch (_: IllegalStateException) {
            false
        }

    private fun waitUntil(condition: () -> Boolean) {
        compose.waitUntil(timeoutMillis = 15_000, condition = condition)
    }

    private fun elapsedMs(start: Long): Long = (System.nanoTime() - start) / 1_000_000

    private fun <T> offMain(block: () -> T): T {
        var result: Result<T>? = null
        val worker = Thread { result = runCatching(block) }
        worker.start()
        worker.join()
        return result!!.getOrThrow()
    }

    private fun screenshot(name: String) {
        compose.waitForIdle()
        shellCommand("mkdir -p /data/local/tmp/agenteverywhere-e2e")
        shellCommand("screencap -p /data/local/tmp/agenteverywhere-e2e/$name.png")
    }

    private fun shellCommand(command: String): String {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        return ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command))
            .use { it.readBytes().toString(Charsets.UTF_8) }
    }

    private fun onNodeWithTag(tag: String) = compose.onNodeWithTag(tag)

    private fun onNodeWithText(text: String) = compose.onNodeWithText(text)

    private fun onNodeWithContentDescription(description: String) =
        compose.onNodeWithContentDescription(description)
}
