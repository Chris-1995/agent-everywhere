package de.hohlbein.agenteverywhere.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ActivityTest {
    @Test
    fun readableToolLabelsCoverAllBridgeTools() {
        val expected = mapOf(
            "shell" to "Shell",
            "bash" to "Shell",
            "execute" to "Execute",
            "read" to "Read",
            "edit" to "Edit",
            "write" to "Write",
            "patch" to "Patch",
            "apply_patch" to "Patch",
            "grep" to "Search",
            "glob" to "Search",
            "search" to "Search",
            "websearch" to "Search",
            "webfetch" to "Fetch",
            "list" to "List",
            "task" to "Task",
            "skill" to "Skill",
            "todowrite" to "Todo",
            "todoread" to "Todo",
        )
        expected.forEach { (tool, label) ->
            assertEquals(label, readableToolLabel(tool), tool)
        }
        assertEquals("Custom Tool", readableToolLabel("custom_tool"))
        assertEquals("Shell", ToolActivity("bash").title)
        assertEquals("Shell", ToolActivity("shell", "Shell").title)
    }

    @Test
    fun shortActivityInputKeepsThreeLinesAndMarksTruncation() {
        val multiline = (1..5).joinToString("\n") { "line $it" }
        val short = shortActivityInput(multiline)
        assertEquals(3, short.split('\n').size)
        assertEquals(true, short.endsWith("…"))

        val longLine = "x".repeat(200)
        val clipped = shortActivityInput(longLine)
        assertEquals(80, clipped.length)
        assertEquals(true, clipped.endsWith("…"))

        assertEquals("", shortActivityInput("  \n  "))
        assertEquals("one\ntwo", shortActivityInput("one\r\ntwo\r\n"))
    }

    @Test
    fun activityStateOnlyShowsDuringATurn() {
        assertEquals(ActivityState.None, activityStateFor(false, null))
        assertEquals(
            ActivityState.None,
            activityStateFor(false, ToolActivity("shell", "Shell", "running", "ls")),
        )
        assertEquals(ActivityState.Thinking, activityStateFor(true, null))
        val tool = ToolActivity("shell", "Shell", "running", "ls")
        assertEquals(ActivityState.Running(tool), activityStateFor(true, tool))
    }

    @Test
    fun activityLineRendersToolInputOrThinking() {
        assertNull(activityLine(ActivityState.None))
        assertEquals("Denkt nach…", activityLine(ActivityState.Thinking))
        assertEquals(
            "Shell: pytest -q tests/",
            activityLine(
                ActivityState.Running(
                    ToolActivity("shell", "Shell", "running", "pytest -q\ntests/"),
                ),
            ),
        )
        assertEquals(
            "Read",
            activityLine(ActivityState.Running(ToolActivity("read", "Read", "running", ""))),
        )
        val long = activityLine(
            ActivityState.Running(
                ToolActivity("shell", "Shell", "running", "x".repeat(200)),
            ),
        )!!
        assertEquals(80, long.length)
        assertEquals(true, long.endsWith("…"))
    }
}
