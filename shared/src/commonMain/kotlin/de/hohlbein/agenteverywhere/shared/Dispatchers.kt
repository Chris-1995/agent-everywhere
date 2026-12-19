package de.hohlbein.agenteverywhere.shared

import kotlinx.coroutines.CoroutineDispatcher

// Dispatchers.IO is not part of commonMain in kotlinx.coroutines.
internal expect val ioDispatcher: CoroutineDispatcher
