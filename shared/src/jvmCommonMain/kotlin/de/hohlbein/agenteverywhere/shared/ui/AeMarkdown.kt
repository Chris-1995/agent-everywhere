package de.hohlbein.agenteverywhere.shared.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.hohlbein.agenteverywhere.shared.DesignTokens
import de.hohlbein.agenteverywhere.shared.MarkdownAlign
import de.hohlbein.agenteverywhere.shared.MarkdownBlock
import de.hohlbein.agenteverywhere.shared.MarkdownControlEvent
import de.hohlbein.agenteverywhere.shared.MarkdownControlState
import de.hohlbein.agenteverywhere.shared.MarkdownInline
import de.hohlbein.agenteverywhere.shared.MarkdownInlineSegment
import de.hohlbein.agenteverywhere.shared.markdownInlineSegments
import de.hohlbein.agenteverywhere.shared.parseMarkdown
import kotlinx.coroutines.delay

private data class AeMarkdownInteraction(
    val state: MarkdownControlState,
    val onEvent: (MarkdownControlEvent) -> Unit,
)

@Composable
fun AeMarkdown(
    markdown: String,
    modifier: Modifier = Modifier,
    contentColor: Color = AeTheme.colors.ink,
    onLinkClick: ((String) -> Unit)? = null,
    controlState: MarkdownControlState? = null,
    onControlEvent: ((MarkdownControlEvent) -> Unit)? = null,
    imageCache: AeMarkdownImageCache? = null,
) {
    val blocks = remember(markdown) { parseMarkdown(markdown) }
    var localControlState by remember(markdown) { mutableStateOf(MarkdownControlState()) }
    val currentOnControlEvent by rememberUpdatedState(onControlEvent)
    val fallbackImageCache = remember { AeMarkdownImageCache() }
    val cache = imageCache ?: LocalAeMarkdownImageCache.current ?: fallbackImageCache
    val interaction = AeMarkdownInteraction(
        state = controlState ?: localControlState,
        onEvent = { event ->
            if (controlState == null) {
                localControlState = localControlState.apply(event)
            }
            currentOnControlEvent?.invoke(event)
        },
    )
    CompositionLocalProvider(LocalAeMarkdownImageCache provides cache) {
        AeMarkdownBlocks(
            blocks = blocks,
            modifier = modifier,
            contentColor = contentColor,
            onLinkClick = onLinkClick,
            interaction = interaction,
        )
    }
}

@Composable
fun AeMarkdownInlineText(
    inlines: List<MarkdownInline>,
    modifier: Modifier = Modifier,
    style: TextStyle = AeTheme.type.body,
    color: Color = AeTheme.colors.ink,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    textAlign: TextAlign? = null,
    onLinkClick: ((String) -> Unit)? = null,
) {
    val colors = AeTheme.colors
    val latestOnLinkClick = rememberUpdatedState(onLinkClick)
    val clickable = onLinkClick != null
    val annotated = remember(inlines, color, colors.primary, colors.surfaceSunken, clickable) {
        buildMarkdownAnnotatedString(
            inlines = inlines,
            color = color,
            linkColor = colors.primary,
            codeBackground = colors.surfaceSunken,
            onLinkClick = if (clickable) {
                { url -> latestOnLinkClick.value?.invoke(url) }
            } else {
                null
            },
        )
    }
    Text(
        text = annotated,
        modifier = modifier,
        style = style,
        color = color,
        maxLines = maxLines,
        overflow = overflow,
        textAlign = textAlign,
    )
}

@Composable
private fun AeMarkdownBlocks(
    blocks: List<MarkdownBlock>,
    modifier: Modifier = Modifier,
    contentColor: Color,
    onLinkClick: ((String) -> Unit)?,
    interaction: AeMarkdownInteraction,
    bodyStyle: TextStyle = AeTheme.type.body,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space2.dp),
    ) {
        for (block in blocks) {
            AeMarkdownBlock(block, contentColor, onLinkClick, interaction, bodyStyle)
        }
    }
}

@Composable
private fun AeMarkdownBlock(
    block: MarkdownBlock,
    contentColor: Color,
    onLinkClick: ((String) -> Unit)?,
    interaction: AeMarkdownInteraction,
    bodyStyle: TextStyle,
) {
    when (block) {
        is MarkdownBlock.Heading -> {
            val style = when (block.level) {
                1, 2 -> AeTheme.type.title
                3, 4 -> AeTheme.type.headline
                else -> AeTheme.type.label.copy(fontWeight = FontWeight.SemiBold)
            }
            AeMarkdownInlines(
                inlines = block.inlines,
                style = style,
                color = contentColor,
                onLinkClick = onLinkClick,
            )
        }
        is MarkdownBlock.Paragraph -> AeMarkdownInlines(
            inlines = block.inlines,
            style = bodyStyle,
            color = contentColor,
            onLinkClick = onLinkClick,
        )
        is MarkdownBlock.Svg -> AeSvgBlock(block)
        is MarkdownBlock.Interactive -> AeInteractiveBlock(
            items = block.items,
            state = interaction.state,
            onEvent = interaction.onEvent,
            contentColor = contentColor,
        )
        is MarkdownBlock.CodeBlock -> AeCodeBlock(block)
        is MarkdownBlock.ListBlock ->
            AeListBlock(block, contentColor, onLinkClick, interaction, bodyStyle)
        is MarkdownBlock.Quote -> AeQuoteBlock(block, onLinkClick, interaction, bodyStyle)
        is MarkdownBlock.Table -> AeTableBlock(block, contentColor, onLinkClick)
        MarkdownBlock.Rule -> Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(AeTheme.colors.line),
        )
    }
}

@Composable
private fun AeMarkdownInlines(
    inlines: List<MarkdownInline>,
    style: TextStyle,
    color: Color,
    onLinkClick: ((String) -> Unit)?,
    modifier: Modifier = Modifier,
    textAlign: TextAlign? = null,
) {
    val segments = remember(inlines) { markdownInlineSegments(inlines) }
    if (segments.none { it is MarkdownInlineSegment.Image }) {
        AeMarkdownInlineText(
            inlines = inlines,
            modifier = modifier,
            style = style,
            color = color,
            textAlign = textAlign,
            onLinkClick = onLinkClick,
        )
        return
    }
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space2.dp),
    ) {
        for (segment in segments) {
            when (segment) {
                is MarkdownInlineSegment.Text -> AeMarkdownInlineText(
                    inlines = segment.inlines,
                    style = style,
                    color = color,
                    textAlign = textAlign,
                    onLinkClick = onLinkClick,
                )
                is MarkdownInlineSegment.Image -> {
                    val linkUrl = segment.linkUrl
                    val imageModifier = if (linkUrl != null && onLinkClick != null) {
                        Modifier.clickable { onLinkClick(linkUrl) }
                    } else {
                        Modifier
                    }
                    AeMarkdownImage(
                        image = segment.image,
                        modifier = imageModifier,
                        contentColor = color,
                    )
                }
            }
        }
    }
}

@Composable
private fun AeSvgBlock(block: MarkdownBlock.Svg) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(DesignTokens.Radius.Small.dp),
        color = AeTheme.colors.surfaceSunken,
        contentColor = AeTheme.colors.ink,
        border = BorderStroke(1.dp, AeTheme.colors.line),
    ) {
        AeSvgGraphic(
            graphic = block.graphic,
            modifier = Modifier
                .fillMaxWidth()
                .padding(DesignTokens.Spacing.Space3.dp),
        )
    }
}

@Composable
private fun AeCodeBlock(block: MarkdownBlock.CodeBlock) {
    val colors = AeTheme.colors
    val clipboard = LocalClipboardManager.current
    var copied by remember(block.code) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(DesignTokens.Radius.Small.dp),
        color = colors.surfaceSunken,
        contentColor = colors.ink,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        start = DesignTokens.Spacing.Space3.dp,
                        end = DesignTokens.Spacing.Space1.dp,
                        top = DesignTokens.Spacing.Space1.dp,
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val language = block.language
                if (!language.isNullOrBlank()) {
                    Text(
                        language,
                        modifier = Modifier.weight(1f),
                        style = AeTheme.type.mono,
                        color = colors.inkMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                }
                TextButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(block.code))
                        copied = true
                    },
                    contentPadding = PaddingValues(
                        horizontal = DesignTokens.Spacing.Space3.dp,
                        vertical = DesignTokens.Spacing.Space1.dp,
                    ),
                ) {
                    Text(
                        if (copied) "Copied" else "Copy",
                        style = AeTheme.type.caption,
                        color = colors.primary,
                    )
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("markdown_code")
                    .horizontalScroll(rememberScrollState()),
            ) {
                Text(
                    block.code,
                    modifier = Modifier.padding(
                        start = DesignTokens.Spacing.Space3.dp,
                        end = DesignTokens.Spacing.Space3.dp,
                        bottom = DesignTokens.Spacing.Space3.dp,
                    ),
                    style = AeTheme.type.mono,
                    color = colors.ink,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
private fun AeListBlock(
    block: MarkdownBlock.ListBlock,
    contentColor: Color,
    onLinkClick: ((String) -> Unit)?,
    interaction: AeMarkdownInteraction,
    bodyStyle: TextStyle,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space1.dp),
    ) {
        block.items.forEachIndexed { index, item ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space2.dp),
            ) {
                Text(
                    if (block.ordered) "${block.start + index}." else "•",
                    modifier = Modifier.widthIn(min = DesignTokens.Spacing.Space6.dp),
                    style = bodyStyle,
                    color = AeTheme.colors.inkMuted,
                )
                AeMarkdownBlocks(
                    blocks = item,
                    modifier = Modifier.weight(1f),
                    contentColor = contentColor,
                    onLinkClick = onLinkClick,
                    interaction = interaction,
                    bodyStyle = bodyStyle,
                )
            }
        }
    }
}

@Composable
private fun AeQuoteBlock(
    block: MarkdownBlock.Quote,
    onLinkClick: ((String) -> Unit)?,
    interaction: AeMarkdownInteraction,
    bodyStyle: TextStyle,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space3.dp),
    ) {
        Box(
            modifier = Modifier
                .width((DesignTokens.Spacing.Space1 / 2f).dp)
                .fillMaxHeight()
                .background(AeTheme.colors.lineStrong),
        )
        AeMarkdownBlocks(
            blocks = block.blocks,
            modifier = Modifier.weight(1f),
            contentColor = AeTheme.colors.inkMuted,
            onLinkClick = onLinkClick,
            interaction = interaction,
            bodyStyle = bodyStyle,
        )
    }
}

@Composable
private fun AeTableBlock(
    block: MarkdownBlock.Table,
    contentColor: Color,
    onLinkClick: ((String) -> Unit)?,
) {
    val colors = AeTheme.colors
    val columns = maxOf(block.header.size, 1)
    val cellWidth: Dp = when {
        columns <= 1 -> 240.dp
        columns == 2 -> 152.dp
        else -> 132.dp
    }
    val tableWidth = cellWidth * columns.toFloat() +
        (columns - 1).coerceAtLeast(0).toFloat().dp
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(DesignTokens.Radius.Small.dp),
        color = colors.surfaceRaised,
        contentColor = contentColor,
        border = BorderStroke(1.dp, colors.line),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("markdown_table")
                .horizontalScroll(rememberScrollState()),
        ) {
            Column {
                AeTableRow(
                    cells = block.header,
                    alignments = block.alignments,
                    header = true,
                    cellWidth = cellWidth,
                    tableWidth = tableWidth,
                    contentColor = contentColor,
                    onLinkClick = onLinkClick,
                )
                block.rows.forEach { row ->
                    Box(
                        modifier = Modifier
                            .width(tableWidth)
                            .height(1.dp)
                            .background(colors.line),
                    )
                    AeTableRow(
                        cells = row,
                        alignments = block.alignments,
                        header = false,
                        cellWidth = cellWidth,
                        tableWidth = tableWidth,
                        contentColor = contentColor,
                        onLinkClick = onLinkClick,
                    )
                }
            }
        }
    }
}

@Composable
private fun AeTableRow(
    cells: List<List<MarkdownInline>>,
    alignments: List<MarkdownAlign>,
    header: Boolean,
    cellWidth: Dp,
    tableWidth: Dp,
    contentColor: Color,
    onLinkClick: ((String) -> Unit)?,
) {
    val colors = AeTheme.colors
    Row(
        modifier = Modifier
            .width(tableWidth)
            .height(IntrinsicSize.Min)
            .background(if (header) colors.surfaceSunken else Color.Transparent),
    ) {
        cells.forEachIndexed { index, cell ->
            if (index > 0) {
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .fillMaxHeight()
                        .background(colors.line),
                )
            }
            val textAlign = when (alignments.getOrElse(index) { MarkdownAlign.DEFAULT }) {
                MarkdownAlign.CENTER -> TextAlign.Center
                MarkdownAlign.END -> TextAlign.End
                else -> TextAlign.Start
            }
            Box(
                modifier = Modifier
                    .width(cellWidth)
                    .padding(
                        horizontal = DesignTokens.Spacing.Space2.dp,
                        vertical = DesignTokens.Spacing.Space2.dp,
                    ),
            ) {
                AeMarkdownInlines(
                    inlines = cell,
                    modifier = Modifier.fillMaxWidth(),
                    style = if (header) {
                        AeTheme.type.label.copy(fontWeight = FontWeight.SemiBold)
                    } else {
                        AeTheme.type.label
                    },
                    color = if (header) colors.ink else contentColor,
                    textAlign = textAlign,
                    onLinkClick = onLinkClick,
                )
            }
        }
    }
}

private fun buildMarkdownAnnotatedString(
    inlines: List<MarkdownInline>,
    color: Color,
    linkColor: Color,
    codeBackground: Color,
    onLinkClick: ((String) -> Unit)?,
): AnnotatedString = buildAnnotatedString {
    appendInlines(
        builder = this,
        inlines = inlines,
        color = color,
        linkColor = linkColor,
        codeBackground = codeBackground,
        onLinkClick = onLinkClick,
        inLink = false,
    )
}

private fun appendInlines(
    builder: AnnotatedString.Builder,
    inlines: List<MarkdownInline>,
    color: Color,
    linkColor: Color,
    codeBackground: Color,
    onLinkClick: ((String) -> Unit)?,
    inLink: Boolean,
) {
    for (inline in inlines) {
        when (inline) {
            is MarkdownInline.Text -> {
                if (inline.text.isEmpty()) continue
                val start = builder.length
                builder.append(inline.text)
                val decorations = buildList {
                    if (inLink) add(TextDecoration.Underline)
                    if (inline.strike) add(TextDecoration.LineThrough)
                }
                val decoration = when (decorations.size) {
                    0 -> null
                    1 -> decorations[0]
                    else -> TextDecoration.combine(decorations)
                }
                builder.addStyle(
                    SpanStyle(
                        color = if (inLink) linkColor else color,
                        fontWeight = if (inline.bold) FontWeight.SemiBold else null,
                        fontStyle = if (inline.italic) FontStyle.Italic else null,
                        fontFamily = if (inline.code) FontFamily.Monospace else null,
                        background = if (inline.code) codeBackground else Color.Unspecified,
                        textDecoration = decoration,
                    ),
                    start,
                    builder.length,
                )
            }
            is MarkdownInline.Link -> {
                val start = builder.length
                appendInlines(
                    builder = builder,
                    inlines = inline.children,
                    color = color,
                    linkColor = linkColor,
                    codeBackground = codeBackground,
                    onLinkClick = onLinkClick,
                    inLink = true,
                )
                val end = builder.length
                if (end > start && onLinkClick != null) {
                    builder.addLink(
                        LinkAnnotation.Clickable(
                            tag = inline.url,
                            linkInteractionListener = { onLinkClick(inline.url) },
                        ),
                        start,
                        end,
                    )
                }
            }
            is MarkdownInline.Image -> {
                val label = inline.alt.ifBlank { inline.url }
                if (label.isEmpty()) continue
                val start = builder.length
                builder.append(label)
                builder.addStyle(
                    SpanStyle(color = if (inLink) linkColor else color),
                    start,
                    builder.length,
                )
            }
        }
    }
}
