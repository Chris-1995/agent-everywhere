package de.hohlbein.agenteverywhere.shared

// JVM monitors are not part of commonMain; same expect/actual pattern as ioDispatcher
// in Dispatchers.kt. ChatState protects its mutable bookkeeping with this reentrant lock
// because concurrent sends may resume on different threads.
internal expect fun <T> withStateLock(lock: Any, block: () -> T): T
