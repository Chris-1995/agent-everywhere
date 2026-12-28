package de.hohlbein.agenteverywhere.shared

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FileAnswerSeenStoreTest {
    @Test
    fun freshInstallLoadsNothing() {
        val dir = Files.createTempDirectory("answer-seen-test")
        try {
            assertTrue(FileAnswerSeenStore(dir.resolve("answer-watch.json")).load().answers.isEmpty())
        } finally {
            deleteTree(dir)
        }
    }

    @Test
    fun savesAndLoadsFingerprintsAcrossStoreInstances() {
        val dir = Files.createTempDirectory("answer-seen-test")
        try {
            val seen = AnswerSeen(
                mapOf(
                    "ses_one" to "1700000000000:11:42",
                    "ses_two" to "1700000001000:4:-7",
                    "ses_unanswered" to UNANSWERED_SESSION,
                ),
            )
            FileAnswerSeenStore(dir.resolve("answer-watch.json")).save(seen)

            assertEquals(seen, FileAnswerSeenStore(dir.resolve("answer-watch.json")).load())
        } finally {
            deleteTree(dir)
        }
    }

    @Test
    fun corruptFileFallsBackToNothing() {
        val dir = Files.createTempDirectory("answer-seen-test")
        try {
            val file = dir.resolve("answer-watch.json")
            Files.writeString(file, "{broken json")

            assertTrue(FileAnswerSeenStore(file).load().answers.isEmpty())
        } finally {
            deleteTree(dir)
        }
    }

    private fun deleteTree(dir: java.nio.file.Path) {
        runCatching {
            Files.walk(dir).use { paths ->
                paths.sorted { a, b -> b.compareTo(a) }.forEach { Files.deleteIfExists(it) }
            }
        }
    }
}
