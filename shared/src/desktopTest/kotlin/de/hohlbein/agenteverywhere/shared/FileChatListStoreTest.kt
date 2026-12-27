package de.hohlbein.agenteverywhere.shared

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FileChatListStoreTest {
    @Test
    fun freshInstallStartsWithAnEmptyList() {
        val dir = Files.createTempDirectory("chat-list-test")
        try {
            val store = FileChatListStore(dir.resolve("local-chats.json"))

            assertTrue(store.load().isEmpty())
        } finally {
            deleteTree(dir)
        }
    }

    @Test
    fun savesAndLoadsMetadataAcrossStoreInstances() {
        val dir = Files.createTempDirectory("chat-list-test")
        try {
            val entry = ChatListEntry(
                sessionId = "ses_one",
                title = "Nightly run",
                preview = "Latest answer",
                time = 1_700_000_000_000L,
                kind = SessionKind.WORK,
                page = "https://example.test/page",
                pages = listOf(
                    SessionPage("https://example.test/page", "Review", 1_700_000_000_000L),
                    SessionPage("https://example.test/second", "Second", 1_700_000_001_000L),
                ),
                parentId = "ses_parent",
                agent = "factory",
                status = "running",
                childrenRunning = 2,
                childrenCount = 4,
            )
            FileChatListStore(dir.resolve("local-chats.json")).save(listOf(entry))

            val loaded = FileChatListStore(dir.resolve("local-chats.json")).load()

            assertEquals(listOf(entry), loaded)
        } finally {
            deleteTree(dir)
        }
    }

    @Test
    fun corruptFileFallsBackToAnEmptyList() {
        val dir = Files.createTempDirectory("chat-list-test")
        try {
            val file = dir.resolve("local-chats.json")
            Files.writeString(file, "{broken json")

            assertTrue(FileChatListStore(file).load().isEmpty())
        } finally {
            deleteTree(dir)
        }
    }

    @Test
    fun structurallyCorruptFilesFallBackToAnEmptyList() {
        val dir = Files.createTempDirectory("chat-list-test")
        try {
            val file = dir.resolve("local-chats.json")
            val bodies = listOf(
                """{}""",
                """{"entries":{}}""",
                """{"entries":[{"title":"No id"}]}""",
                """{"entries":[{"sessionId":"ses_one","time":"bad"}]}""",
            )
            bodies.forEach { body ->
                Files.writeString(file, body)

                assertTrue(FileChatListStore(file).load().isEmpty(), body)
            }
        } finally {
            deleteTree(dir)
        }
    }

    @Test
    fun saveReplacesTheWholeLocalList() {
        val dir = Files.createTempDirectory("chat-list-test")
        try {
            val file = dir.resolve("local-chats.json")
            val store = FileChatListStore(file)
            store.save(
                listOf(
                    ChatListEntry("ses_one", "One"),
                    ChatListEntry("ses_two", "Two", "Preview", 2),
                ),
            )

            store.save(store.load().withoutSession("ses_one"))

            assertEquals(listOf("ses_two"), store.load().map { it.sessionId })
            assertEquals("Preview", store.load().single().preview)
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
