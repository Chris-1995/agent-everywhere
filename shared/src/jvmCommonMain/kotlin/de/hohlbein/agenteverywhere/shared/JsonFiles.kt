package de.hohlbein.agenteverywhere.shared

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * Writes [body] to [file] atomically: a temp file next to it is moved into place, so a
 * reader never sees half a document. Falls back to a plain replace on file systems
 * without atomic moves.
 */
internal fun writeJsonAtomically(file: Path, body: String) {
    val parent = file.toAbsolutePath().parent
    Files.createDirectories(parent)
    val temp = Files.createTempFile(parent, file.fileName.toString(), ".tmp")
    try {
        Files.write(temp, body.toByteArray(Charsets.UTF_8))
        runCatching {
            Files.move(
                temp,
                file,
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        }.getOrElse {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING)
        }
    } finally {
        runCatching { Files.deleteIfExists(temp) }
    }
}
