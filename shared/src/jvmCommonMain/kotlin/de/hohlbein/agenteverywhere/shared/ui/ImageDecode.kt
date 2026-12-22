package de.hohlbein.agenteverywhere.shared.ui

import androidx.compose.ui.graphics.ImageBitmap

internal expect fun decodeImageBytes(bytes: ByteArray): ImageBitmap?
