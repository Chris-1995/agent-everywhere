package de.hohlbein.agenteverywhere.shared

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FileChatCacheStoreTest {
    @Test
    fun savesAndLoadsAcrossStoreInstances() {
        val dir = Files.createTempDirectory("chat-cache-test")
        try {
            val cache = ChatCache(
                hash = "abc123",
                messages = listOf(
                    Message("user", "Hello", 1),
                    Message("assistant", "Hi there", 2, "general"),
                ),
            )
            FileChatCacheStore(dir).save("ses_one", cache)

            val loaded = FileChatCacheStore(dir).load("ses_one")

            assertEquals(cache, loaded)
        } finally {
            deleteTree(dir)
        }
    }

    @Test
    fun savesAndLoadsMessageActivity() {
        val dir = Files.createTempDirectory("chat-cache-test")
        try {
            val cache = ChatCache(
                hash = "abc123",
                messages = listOf(
                    Message(
                        "assistant",
                        "Done",
                        2,
                        activity = ToolActivity("shell", "Shell", "completed", "pytest -q"),
                    ),
                ),
            )
            FileChatCacheStore(dir).save("ses_one", cache)

            assertEquals(cache, FileChatCacheStore(dir).load("ses_one"))
        } finally {
            deleteTree(dir)
        }
    }

    @Test
    fun savesAndLoadsMessagePage() {
        val dir = Files.createTempDirectory("chat-cache-test")
        try {
            val cache = ChatCache(
                hash = "abc123",
                messages = listOf(
                    Message(
                        "assistant",
                        "Review ready",
                        2,
                        page = "https://opencode-server.tail310833.ts.net:4387/session/abc",
                    ),
                ),
            )
            FileChatCacheStore(dir).save("ses_one", cache)

            assertEquals(cache, FileChatCacheStore(dir).load("ses_one"))
        } finally {
            deleteTree(dir)
        }
    }

    @Test
    fun savesAndLoadsProvisionalUserTime() {
        val dir = Files.createTempDirectory("chat-cache-test")
        try {
            val cache = ChatCache(
                hash = "abc123",
                messages = listOf(Message("user", "Steered", 2, provisional = true)),
            )
            FileChatCacheStore(dir).save("ses_one", cache)

            assertEquals(cache, FileChatCacheStore(dir).load("ses_one"))
        } finally {
            deleteTree(dir)
        }
    }

    @Test
    fun savesAndLoadsOlderPageState() {
        val dir = Files.createTempDirectory("chat-cache-test")
        try {
            val cache = ChatCache(
                hash = "abc123",
                messages = listOf(Message("user", "Hello", 1)),
                olderNext = "cursor-2",
                olderExhausted = true,
            )
            FileChatCacheStore(dir).save("ses_one", cache)

            assertEquals(cache, FileChatCacheStore(dir).load("ses_one"))
        } finally {
            deleteTree(dir)
        }
    }

    @Test
    fun loadsNullForMissingSession() {
        val dir = Files.createTempDirectory("chat-cache-test")
        try {
            assertNull(FileChatCacheStore(dir).load("ses_missing"))
        } finally {
            deleteTree(dir)
        }
    }

    @Test
    fun corruptFileFallsBackAsMissingCache() {
        val dir = Files.createTempDirectory("chat-cache-test")
        try {
            val store = FileChatCacheStore(dir)
            store.save(
                "ses_one",
                ChatCache("h1", listOf(Message("user", "Hello", 1))),
            )
            val file = Files.list(dir).use { it.findFirst().orElseThrow() }
            Files.writeString(file, "{broken json")

            assertNull(FileChatCacheStore(dir).load("ses_one"))
        } finally {
            deleteTree(dir)
        }
    }

    @Test
    fun structurallyCorruptFilesFallBackAsMissingCache() {
        val dir = Files.createTempDirectory("chat-cache-test")
        try {
            val bodies = listOf(
                """{"hash":"h1"}""",
                """{"hash":"h1","messages":{}}""",
                """{"hash":"h1","messages":[{"role":"user"}]}""",
                """{"hash":"h1","messages":[{"text":"Hello","time":1}]}""",
                """{"hash":"h1","messages":[{"role":"user","text":"Hello","time":"bad"}]}""",
            )
            bodies.forEach { body ->
                Files.createDirectories(dir)
                Files.writeString(sessionFile(dir, "ses_one"), body)

                assertNull(FileChatCacheStore(dir).load("ses_one"), body)
            }
        } finally {
            deleteTree(dir)
        }
    }

    @Test
    fun removeDeletesTheCacheFile() {
        val dir = Files.createTempDirectory("chat-cache-test")
        try {
            val store = FileChatCacheStore(dir)
            store.save("ses_one", ChatCache("h1", listOf(Message("user", "Hello", 1))))

            store.remove("ses_one")

            assertNull(store.load("ses_one"))
            assertFalse(Files.exists(dir.resolve(sessionFile(dir, "ses_one"))))
        } finally {
            deleteTree(dir)
        }
    }

    private fun sessionFile(dir: java.nio.file.Path, sessionId: String): java.nio.file.Path {
        val name = sessionId.toByteArray(Charsets.UTF_8)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        return dir.resolve("$name.json")
    }

    private fun deleteTree(dir: java.nio.file.Path) {
        runCatching {
            Files.walk(dir).use { paths ->
                paths.sorted { a, b -> b.compareTo(a) }.forEach { Files.deleteIfExists(it) }
            }
        }
    }
}
