package de.hohlbein.agenteverywhere.shared

// System.currentTimeMillis() is not available in commonMain; same expect/actual pattern
// as ioDispatcher in Dispatchers.kt.
internal expect fun currentTimeMillis(): Long
