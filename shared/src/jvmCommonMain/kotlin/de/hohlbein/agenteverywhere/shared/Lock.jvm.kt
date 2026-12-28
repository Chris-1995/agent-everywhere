package de.hohlbein.agenteverywhere.shared

internal actual fun <T> withStateLock(lock: Any, block: () -> T): T =
    synchronized(lock) { block() }
