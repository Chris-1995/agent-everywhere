package de.hohlbein.agenteverywhere.shared.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import de.hohlbein.agenteverywhere.shared.DesignTokens
import de.hohlbein.agenteverywhere.shared.MarkdownControlEvent
import de.hohlbein.agenteverywhere.shared.MarkdownControlState
import de.hohlbein.agenteverywhere.shared.MarkdownInline
import de.hohlbein.agenteverywhere.shared.MarkdownInteractiveItem
import de.hohlbein.agenteverywhere.shared.SvgGraphic
import de.hohlbein.agenteverywhere.shared.ioDispatcher
import de.hohlbein.agenteverywhere.shared.parseSvg
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLDecoder
import java.util.Base64
import kotlinx.coroutines.withContext

internal sealed interface ImageLoadState {
    object Loading : ImageLoadState
    data class Bitmap(val bitmap: ImageBitmap) : ImageLoadState
    data class Vector(val graphic: SvgGraphic) : ImageLoadState
    data class Failed(val message: String) : ImageLoadState
}

/**
 * Screen-level URL cache for Markdown images. LazyColumn disposes rows outside the viewport,
 * so keeping the finished load (including failures) makes scrolling back instant and shares
 * repeated URLs between messages.
 */
class AeMarkdownImageCache {
    private val states = mutableStateMapOf<String, ImageLoadState>()

    internal fun get(url: String): ImageLoadState? = states[url]

    internal fun put(url: String, state: ImageLoadState) {
        if (url !in states && states.size >= MAX_CACHED_IMAGES) {
            val oldest = states.keys.firstOrNull() ?: return
            states.remove(oldest)
        }
        states[url] = state
    }

    private companion object {
        const val MAX_CACHED_IMAGES = 32
    }
}

internal val LocalAeMarkdownImageCache = staticCompositionLocalOf<AeMarkdownImageCache?> { null }

@Composable
internal fun AeMarkdownImage(
    image: MarkdownInline.Image,
    modifier: Modifier = Modifier,
    contentColor: Color = AeTheme.colors.ink,
) {
    val cache = LocalAeMarkdownImageCache.current
    val cached = cache?.get(image.url)
    var localState by remember(image.url) {
        mutableStateOf<ImageLoadState>(cached ?: ImageLoadState.Loading)
    }
    LaunchedEffect(image.url) {
        if (cache?.get(image.url) != null) return@LaunchedEffect
        localState = ImageLoadState.Loading
        val loaded = loadMarkdownImage(image.url)
        if (cache != null) {
            cache.put(image.url, loaded)
        } else {
            localState = loaded
        }
    }
    when (val loaded = cached ?: localState) {
        ImageLoadState.Loading -> Text(
            text = image.alt.ifBlank { "Loading image" },
            modifier = modifier.testTag("markdown_image"),
            style = AeTheme.type.caption,
            color = AeTheme.colors.inkMuted,
        )
        is ImageLoadState.Failed -> Text(
            text = loaded.message,
            modifier = modifier.testTag("markdown_image"),
            style = AeTheme.type.caption,
            color = AeTheme.colors.inkMuted,
        )
        is ImageLoadState.Bitmap -> Image(
            bitmap = loaded.bitmap,
            contentDescription = image.alt.ifBlank { null },
            modifier = modifier.fillMaxWidth().testTag("markdown_image"),
            contentScale = ContentScale.FillWidth,
        )
        is ImageLoadState.Vector -> AeSvgGraphic(
            graphic = loaded.graphic,
            modifier = modifier,
            contentColor = contentColor,
        )
    }
}

@Composable
internal fun AeInteractiveBlock(
    items: List<MarkdownInteractiveItem>,
    state: MarkdownControlState,
    onEvent: (MarkdownControlEvent) -> Unit,
    contentColor: Color,
) {
    val colors = AeTheme.colors
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(DesignTokens.Radius.Small.dp),
        color = colors.surfaceSunken,
        contentColor = contentColor,
        border = BorderStroke(1.dp, colors.line),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(DesignTokens.Spacing.Space3.dp),
            verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space2.dp),
        ) {
            for (item in items) {
                when (item) {
                    is MarkdownInteractiveItem.Text -> Text(
                        item.text,
                        style = AeTheme.type.body,
                        color = colors.inkMuted,
                    )
                    is MarkdownInteractiveItem.Radio -> {
                        val selected = state.isRadioSelected(item.group, item.value, item.checked)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("markdown_radio_${item.group}_${item.value}")
                                .selectable(
                                    selected = selected,
                                    role = Role.RadioButton,
                                    onClick = {
                                        onEvent(MarkdownControlEvent.RadioSelected(item.group, item.value))
                                    },
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space2.dp),
                        ) {
                            RadioButton(
                                selected = selected,
                                onClick = null,
                                colors = RadioButtonDefaults.colors(
                                    selectedColor = colors.primary,
                                    unselectedColor = colors.lineStrong,
                                ),
                            )
                            Text(
                                item.label,
                                style = AeTheme.type.body,
                                color = colors.ink,
                            )
                        }
                    }
                    is MarkdownInteractiveItem.TextBox -> OutlinedTextField(
                        value = state.textValue(item.key, item.initial),
                        onValueChange = { value ->
                            onEvent(MarkdownControlEvent.TextChanged(item.key, value))
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("markdown_text_${item.key}"),
                        placeholder = if (item.placeholder.isNotBlank()) {
                            {
                                Text(
                                    item.placeholder,
                                    style = AeTheme.type.body,
                                    color = colors.inkMuted,
                                )
                            }
                        } else {
                            null
                        },
                        singleLine = !item.multiline,
                        maxLines = if (item.multiline) 4 else 1,
                        shape = RoundedCornerShape(DesignTokens.Radius.Small.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = colors.ink,
                            unfocusedTextColor = colors.ink,
                            focusedBorderColor = colors.primary,
                            unfocusedBorderColor = colors.lineStrong,
                            focusedContainerColor = colors.surfaceRaised,
                            unfocusedContainerColor = colors.surfaceRaised,
                            cursorColor = colors.primary,
                            focusedPlaceholderColor = colors.inkMuted,
                            unfocusedPlaceholderColor = colors.inkMuted,
                        ),
                    )
                    is MarkdownInteractiveItem.Button -> Column(
                        verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space1.dp),
                    ) {
                        val pressed = state.pressedButton == item.key
                        val onClick = {
                            onEvent(MarkdownControlEvent.ButtonPressed(item.key, item.label))
                        }
                        if (item.primary) {
                            Button(
                                onClick = onClick,
                                modifier = Modifier.testTag("markdown_button_${item.key}"),
                                shape = RoundedCornerShape(DesignTokens.Radius.Small.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = colors.primary,
                                    contentColor = colors.onPrimary,
                                ),
                            ) {
                                Text(item.label, style = AeTheme.type.label)
                            }
                        } else {
                            OutlinedButton(
                                onClick = onClick,
                                modifier = Modifier.testTag("markdown_button_${item.key}"),
                                shape = RoundedCornerShape(DesignTokens.Radius.Small.dp),
                                border = BorderStroke(1.dp, colors.lineStrong),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    contentColor = colors.ink,
                                ),
                            ) {
                                Text(item.label, style = AeTheme.type.label)
                            }
                        }
                        if (pressed) {
                            Text(
                                "Pressed: ${item.label}",
                                style = AeTheme.type.caption,
                                color = colors.inkMuted,
                            )
                        }
                    }
                }
            }
        }
    }
}

private const val MAX_IMAGE_BYTES = 4 * 1024 * 1024

private suspend fun loadMarkdownImage(rawUrl: String): ImageLoadState {
    val url = rawUrl.trim()
    if (url.isEmpty()) return ImageLoadState.Failed("Image not available")
    if (url.startsWith("data:", ignoreCase = true)) {
        return withContext(ioDispatcher) { loadDataImage(url) }
    }
    if (!url.startsWith("http://", ignoreCase = true) &&
        !url.startsWith("https://", ignoreCase = true)
    ) {
        return ImageLoadState.Failed("Image not available")
    }
    return withContext(ioDispatcher) {
        val fetched = runCatching { fetchImage(url) }.getOrNull()
            ?: return@withContext ImageLoadState.Failed("Image not available")
        val svg = isSvgUrl(url, fetched.contentType)
        if (svg) {
            val graphic = parseSvg(fetched.bytes.decodeToString())
            if (graphic != null) {
                ImageLoadState.Vector(graphic)
            } else {
                ImageLoadState.Failed("Image not available")
            }
        } else {
            decodeImageBytes(fetched.bytes)?.let { ImageLoadState.Bitmap(it) }
                ?: ImageLoadState.Failed("Image not available")
        }
    }
}

private fun loadDataImage(url: String): ImageLoadState {
    val comma = url.indexOf(',')
    if (comma < 0) return ImageLoadState.Failed("Image not available")
    val meta = url.substring(5, comma)
    val payload = url.substring(comma + 1)
    if (payload.length > MAX_IMAGE_BYTES * 4) return ImageLoadState.Failed("Image not available")
    val mime = meta.substringBefore(';').trim().lowercase()
    val isBase64 = meta.contains(";base64", ignoreCase = true)
    val bytes = if (isBase64) {
        runCatching { Base64.getDecoder().decode(payload.trim()) }.getOrNull()
    } else {
        runCatching {
            URLDecoder.decode(payload.replace("+", "%2B"), "UTF-8").toByteArray(Charsets.UTF_8)
        }.getOrNull()
    } ?: return ImageLoadState.Failed("Image not available")
    if (bytes.size > MAX_IMAGE_BYTES) return ImageLoadState.Failed("Image not available")
    if (mime.contains("svg")) {
        val graphic = parseSvg(bytes.decodeToString())
        return if (graphic != null) {
            ImageLoadState.Vector(graphic)
        } else {
            ImageLoadState.Failed("Image not available")
        }
    }
    return decodeImageBytes(bytes)?.let { ImageLoadState.Bitmap(it) }
        ?: ImageLoadState.Failed("Image not available")
}

private data class FetchedImage(val bytes: ByteArray, val contentType: String?)

private fun fetchImage(url: String): FetchedImage {
    val connection = URI(url).toURL().openConnection()
    connection.connectTimeout = 5_000
    connection.readTimeout = 10_000
    connection.setRequestProperty("Accept", "image/*,image/svg+xml,*/*;q=0.5")
    if (connection is HttpURLConnection) {
        connection.instanceFollowRedirects = true
    }
    try {
        connection.inputStream.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8_192)
            var total = 0
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > MAX_IMAGE_BYTES) throw IllegalStateException("image too large")
                output.write(buffer, 0, read)
            }
            return FetchedImage(output.toByteArray(), connection.contentType)
        }
    } finally {
        (connection as? HttpURLConnection)?.disconnect()
    }
}

private fun isSvgUrl(url: String, contentType: String?): Boolean {
    if (contentType.orEmpty().contains("image/svg+xml", ignoreCase = true)) return true
    val path = url.substringBefore('?').substringBefore('#')
    return path.endsWith(".svg", ignoreCase = true)
}
