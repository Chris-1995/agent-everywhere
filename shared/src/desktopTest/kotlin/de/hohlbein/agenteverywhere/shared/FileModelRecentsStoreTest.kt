package de.hohlbein.agenteverywhere.shared

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FileModelRecentsStoreTest {
    @Test
    fun freshFileHasNoRecents() {
        val dir = Files.createTempDirectory("model-recents-test")
        try {
            assertTrue(FileModelRecentsStore(dir.resolve("model-recents.json")).load().isEmpty())
        } finally {
            deleteTree(dir)
        }
    }

    @Test
    fun savesAndLoadsRecentsAcrossStoreInstances() {
        val dir = Files.createTempDirectory("model-recents-test")
        try {
            val models = listOf(
                ModelRef("glm-5.3-fast", "opencode-go", "high"),
                ModelRef("savant-free", "opencode-free", null),
            )
            val file = dir.resolve("model-recents.json")
            FileModelRecentsStore(file).save(models)

            assertEquals(models, FileModelRecentsStore(file).load())
        } finally {
            deleteTree(dir)
        }
    }

    @Test
    fun corruptFileFallsBackToEmptyRecents() {
        val dir = Files.createTempDirectory("model-recents-test")
        try {
            val file = dir.resolve("model-recents.json")
            Files.writeString(file, "{broken json")

            assertTrue(FileModelRecentsStore(file).load().isEmpty())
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
