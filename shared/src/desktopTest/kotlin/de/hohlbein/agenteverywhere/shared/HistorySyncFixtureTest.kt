package de.hohlbein.agenteverywhere.shared

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.json.JSONArray
import org.json.JSONObject

class HistorySyncFixtureTest {
    @Test
    fun fixtureDeltasDriveApply() {
        val fixture = JSONObject(fixtureFile().readText())
        val cases = fixture.getJSONArray("cases")
        assertTrue(cases.length() > 0)

        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val name = c.getString("name")
            val raw = c.getJSONArray("raw")
            val truncated = c.optBoolean("truncated", false)
            val windowHash = c.getString("windowHash")
            val windowLimit = fixture.getInt("window")

            val boundaries = mutableMapOf<String, Int>()
            val boundariesArr = c.optJSONArray("boundaries") ?: JSONArray()
            for (j in 0 until boundariesArr.length()) {
                val b = boundariesArr.getJSONObject(j)
                boundaries[b.getString("hash")] = b.getInt("end")
            }

            val previous = c.optJSONObject("previous")
            val previousHash = previous?.optString("windowHash")
            val previousMessages = previous?.let { visibleMessages(it.getJSONArray("raw"), false) }

            val fullWindowMessages = visibleWindow(raw, windowLimit, truncated)

            val deltas = c.getJSONArray("deltas")
            for (j in 0 until deltas.length()) {
                val delta = deltas.getJSONObject(j)
                val after = delta.getString("after")
                val expected = delta.getJSONObject("expected")
                val expectedMessages = parseMessages(expected.optJSONArray("messages") ?: JSONArray())
                val expectedChanged = expected.getBoolean("changed")
                val expectedReset = expected.optBoolean("reset", false)
                val expectedHash = expected.optString("hash").takeIf { it.isNotBlank() }

                val cacheMessages = when {
                    after.isEmpty() -> emptyList()
                    after == windowHash -> fullWindowMessages
                    previousHash != null && after == previousHash -> previousMessages.orEmpty()
                    boundaries.containsKey(after) -> {
                        val end = boundaries.getValue(after)
                        val start = maxOf(0, end - windowLimit)
                        visibleMessages(slice(raw, start, end), truncated && start > 0)
                    }
                    else -> emptyList()
                }
                val cache = ChatCache(
                    hash = after.ifEmpty { null },
                    messages = cacheMessages,
                    olderNext = if (after.isNotEmpty() && after != "unknown-hash") "cursor-1" else null,
                    olderExhausted = false,
                )

                val synced = HistorySync.apply(
                    HistoryUpdate(
                        changed = expectedChanged,
                        hash = expectedHash,
                        messages = expectedMessages,
                        reset = expectedReset,
                    ),
                    cache,
                )

                val expectedMerged = when {
                    !expectedChanged -> cacheMessages
                    expectedReset && expectedMessages.isEmpty() -> emptyList()
                    expectedChanged -> mergeChatMessages(cacheMessages, expectedMessages)
                    else -> cacheMessages
                }
                assertEquals(expectedMerged, synced.messages, "$name delta#$j messages")
                assertEquals(expectedHash ?: cache.hash, synced.cache.hash, "$name delta#$j hash")

                if (expectedReset && expectedMessages.isEmpty()) {
                    assertNull(synced.cache.olderNext, "$name delta#$j olderNext cleared")
                    assertTrue(synced.cache.olderExhausted, "$name delta#$j olderExhausted")
                } else {
                    assertEquals(cache.olderNext, synced.cache.olderNext, "$name delta#$j olderNext kept")
                    assertEquals(cache.olderExhausted, synced.cache.olderExhausted, "$name delta#$j olderExhausted kept")
                }
            }
        }
    }

    private fun parseMessages(array: JSONArray): List<Message> =
        (0 until array.length()).map { index ->
            val item = array.getJSONObject(index)
            Message(
                role = item.getString("role"),
                text = item.getString("text"),
                time = item.optLong("time", 0L),
                agent = item.optString("agent").takeIf { it.isNotBlank() && item.has("agent") },
                id = item.optString("id").takeIf { it.isNotBlank() },
            )
        }

    private fun visibleWindow(raw: JSONArray, limit: Int, truncated: Boolean): List<Message> {
        val start = maxOf(0, raw.length() - limit)
        return visibleMessages(slice(raw, start, raw.length()), truncated && start > 0)
    }

    private fun slice(raw: JSONArray, start: Int, end: Int): JSONArray {
        val out = JSONArray()
        for (i in start until end) out.put(raw.get(i))
        return out
    }

    private fun visibleMessages(raw: JSONArray, truncated: Boolean): List<Message> {
        val turns = chatTurns(raw)
        if (truncated) {
            while (turns.isNotEmpty() && turns.first().role == "assistant") turns.removeAt(0)
        }
        return turns.filter { it.text.isNotBlank() }
    }

    private fun chatTurns(raw: JSONArray): MutableList<Message> {
        val turns = mutableListOf<Message>()
        var previousAssistant = false
        for (i in 0 until raw.length()) {
            val msg = raw.optJSONObject(i) ?: continue
            when (msg.optString("type")) {
                "user" -> {
                    previousAssistant = false
                    val text = if (msg.has("text")) msg.optString("text", "")
                    else msg.optJSONObject("payload")?.optString("text", "") ?: ""
                    val time = msg.optJSONObject("time")?.optLong("created", 0L) ?: 0L
                    val id = msg.optString("id").takeIf { it.isNotBlank() }
                    turns += Message(role = "user", text = text, time = time, id = id)
                }
                "assistant" -> {
                    val content = msg.optJSONArray("content") ?: JSONArray()
                    val text = buildString {
                        for (j in 0 until content.length()) {
                            val part = content.optJSONObject(j) ?: continue
                            if (part.optString("type") == "text") append(part.optString("text", ""))
                        }
                    }
                    val time = msg.optJSONObject("time")?.optLong("created", 0L) ?: 0L
                    val agent = msg.optString("agent").takeIf { it.isNotBlank() }
                    if (previousAssistant && turns.isNotEmpty() && turns.last().role == "assistant") {
                        val last = turns.removeAt(turns.lastIndex)
                        val joined = if (text.isNotBlank()) last.text + text else last.text
                        turns += last.copy(text = joined, time = time, agent = agent ?: last.agent)
                    } else if (text.isNotBlank()) {
                        val id = msg.optString("id").takeIf { it.isNotBlank() }
                        turns += Message(role = "assistant", text = text, time = time, agent = agent, id = id)
                    }
                    previousAssistant = true
                }
                else -> previousAssistant = false
            }
        }
        return turns
    }

    private fun fixtureFile(): File {
        var dir = File(System.getProperty("user.dir") ?: ".")
        repeat(8) {
            val candidate = File(dir, "tests/fixtures/history_window.json")
            if (candidate.isFile) return candidate
            dir = dir.parentFile ?: return candidate
        }
        error("history_window.json not found from ${System.getProperty("user.dir")}")
    }
}
