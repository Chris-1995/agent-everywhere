package de.hohlbein.agenteverywhere.shared

import org.intellij.markdown.IElementType
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.findChildOfType
import org.intellij.markdown.ast.getTextInNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.flavours.gfm.GFMTokenTypes
import org.intellij.markdown.html.entities.Entities
import org.intellij.markdown.parser.CancellationToken
import org.intellij.markdown.parser.LinkMap
import org.intellij.markdown.parser.MarkdownParser

enum class MarkdownAlign { DEFAULT, START, CENTER, END }

sealed interface MarkdownInline {
    data class Text(
        val text: String,
        val bold: Boolean = false,
        val italic: Boolean = false,
        val strike: Boolean = false,
        val code: Boolean = false,
    ) : MarkdownInline

    data class Link(
        val url: String,
        val children: List<MarkdownInline>,
    ) : MarkdownInline

    data class Image(
        val url: String,
        val alt: String,
    ) : MarkdownInline
}

/** One renderable run of inline content; images become their own segment. */
internal sealed interface MarkdownInlineSegment {
    data class Text(val inlines: List<MarkdownInline>) : MarkdownInlineSegment
    data class Image(
        val image: MarkdownInline.Image,
        val linkUrl: String?,
    ) : MarkdownInlineSegment
}

/** Splits inline runs around images, including images nested inside links. */
internal fun markdownInlineSegments(inlines: List<MarkdownInline>): List<MarkdownInlineSegment> {
    val segments = mutableListOf<MarkdownInlineSegment>()
    val buffer = mutableListOf<MarkdownInline>()
    fun flush() {
        if (buffer.isNotEmpty()) {
            segments += MarkdownInlineSegment.Text(buffer.toList())
            buffer.clear()
        }
    }
    for (inline in inlines) {
        when (inline) {
            is MarkdownInline.Image -> {
                flush()
                segments += MarkdownInlineSegment.Image(inline, linkUrl = null)
            }
            is MarkdownInline.Link -> {
                if (containsInlineImage(inline.children)) {
                    flush()
                    for (child in markdownInlineSegments(inline.children)) {
                        when (child) {
                            is MarkdownInlineSegment.Text ->
                                segments += MarkdownInlineSegment.Text(
                                    listOf(MarkdownInline.Link(inline.url, child.inlines)),
                                )
                            is MarkdownInlineSegment.Image ->
                                segments += child.copy(linkUrl = inline.url)
                        }
                    }
                } else {
                    buffer += inline
                }
            }
            else -> buffer += inline
        }
    }
    flush()
    return segments
}

private fun containsInlineImage(inlines: List<MarkdownInline>): Boolean =
    inlines.any { inline ->
        inline is MarkdownInline.Image ||
            (inline is MarkdownInline.Link && containsInlineImage(inline.children))
    }

sealed interface MarkdownBlock {
    data class Heading(val level: Int, val inlines: List<MarkdownInline>) : MarkdownBlock
    data class Paragraph(val inlines: List<MarkdownInline>) : MarkdownBlock
    data class Svg(val graphic: SvgGraphic) : MarkdownBlock
    data class Interactive(val items: List<MarkdownInteractiveItem>) : MarkdownBlock
    data class CodeBlock(val language: String?, val code: String) : MarkdownBlock
    data class ListBlock(
        val ordered: Boolean,
        val items: List<List<MarkdownBlock>>,
        val start: Int = 1,
    ) : MarkdownBlock
    data class Quote(val blocks: List<MarkdownBlock>) : MarkdownBlock
    data class Table(
        val header: List<List<MarkdownInline>>,
        val rows: List<List<List<MarkdownInline>>>,
        val alignments: List<MarkdownAlign>,
    ) : MarkdownBlock
    object Rule : MarkdownBlock
}

/** Parses Markdown into blocks and inline runs; shared by chat and session previews. */
fun parseMarkdown(markdown: String): List<MarkdownBlock> {
    val text = markdown.replace("\r\n", "\n").replace('\r', '\n')
    if (text.isBlank()) return emptyList()
    val flavour = GFMFlavourDescriptor()
    val tree = MarkdownParser(
        flavour,
        assertionsEnabled = false,
        cancellationToken = CancellationToken.NonCancellable,
    ).buildMarkdownTreeFromString(text as CharSequence)
    val linkMap = LinkMap.buildLinkMap(tree, text)
    return namespaceInteractiveBlocks(parseBlocks(tree.children, text, linkMap))
}

/** Plain text of inline runs, used for tests and for the one-line preview check. */
fun markdownInlineText(inlines: List<MarkdownInline>): String = buildString {
    appendInlineText(this, inlines)
}

/** A one-line inline view of a Markdown message for the session list preview. */
fun markdownPreviewInlines(markdown: String): List<MarkdownInline> {
    val raw = mutableListOf<MarkdownInline>()
    fun addSpace() {
        if (raw.isNotEmpty()) raw += MarkdownInline.Text(" ")
    }

    fun addBlocks(blocks: List<MarkdownBlock>) {
        for (block in blocks) {
            when (block) {
                is MarkdownBlock.Heading -> {
                    addSpace()
                    raw += block.inlines
                }
                is MarkdownBlock.Paragraph -> {
                    addSpace()
                    raw += block.inlines
                }
                is MarkdownBlock.Svg -> Unit
                is MarkdownBlock.Interactive -> {
                    for (item in block.items) {
                        val text = when (item) {
                            is MarkdownInteractiveItem.Text -> item.text
                            is MarkdownInteractiveItem.Radio -> item.label
                            is MarkdownInteractiveItem.TextBox -> item.placeholder
                            is MarkdownInteractiveItem.Button -> item.label
                        }
                        if (text.isNotBlank()) {
                            addSpace()
                            raw += MarkdownInline.Text(text)
                        }
                    }
                }
                is MarkdownBlock.CodeBlock -> {
                    addSpace()
                    if (block.code.isNotBlank()) {
                        raw += MarkdownInline.Text(block.code, code = true)
                    }
                }
                is MarkdownBlock.ListBlock -> {
                    block.items.forEachIndexed { index, item ->
                        addSpace()
                        raw += MarkdownInline.Text(
                            if (block.ordered) "${block.start + index}. " else "• ",
                        )
                        addBlocks(item)
                    }
                }
                is MarkdownBlock.Quote -> addBlocks(block.blocks)
                is MarkdownBlock.Table -> {
                    addSpace()
                    val rows = listOf(block.header) + block.rows
                    rows.forEachIndexed { rowIndex, row ->
                        if (rowIndex > 0) raw += MarkdownInline.Text(" ")
                        row.forEachIndexed { cellIndex, cell ->
                            if (cellIndex > 0) raw += MarkdownInline.Text(" | ")
                            raw += cell
                        }
                    }
                }
                MarkdownBlock.Rule -> Unit
            }
        }
    }

    addBlocks(parseMarkdown(markdown))
    return singleLineInlines(raw)
}

private data class InlineStyle(
    val bold: Boolean = false,
    val italic: Boolean = false,
    val strike: Boolean = false,
)

private fun parseBlocks(
    nodes: List<ASTNode>,
    text: String,
    linkMap: LinkMap,
): List<MarkdownBlock> {
    val blocks = mutableListOf<MarkdownBlock>()
    for (node in nodes) {
        when (node.type) {
            MarkdownElementTypes.PARAGRAPH -> {
                blocks += parseParagraphBlocks(node, text, linkMap)
            }
            MarkdownElementTypes.ATX_1 -> addHeading(blocks, 1, node, text, linkMap)
            MarkdownElementTypes.ATX_2 -> addHeading(blocks, 2, node, text, linkMap)
            MarkdownElementTypes.ATX_3 -> addHeading(blocks, 3, node, text, linkMap)
            MarkdownElementTypes.ATX_4 -> addHeading(blocks, 4, node, text, linkMap)
            MarkdownElementTypes.ATX_5 -> addHeading(blocks, 5, node, text, linkMap)
            MarkdownElementTypes.ATX_6 -> addHeading(blocks, 6, node, text, linkMap)
            MarkdownElementTypes.SETEXT_1 -> addHeading(blocks, 1, node, text, linkMap)
            MarkdownElementTypes.SETEXT_2 -> addHeading(blocks, 2, node, text, linkMap)
            MarkdownElementTypes.CODE_FENCE -> blocks += parseCodeFence(node, text)
            MarkdownElementTypes.CODE_BLOCK -> blocks += parseCodeBlock(node, text)
            MarkdownElementTypes.UNORDERED_LIST ->
                blocks += parseList(node, ordered = false, text, linkMap)
            MarkdownElementTypes.ORDERED_LIST ->
                blocks += parseList(node, ordered = true, text, linkMap)
            MarkdownElementTypes.BLOCK_QUOTE -> {
                val inner = parseBlocks(node.children, text, linkMap)
                if (inner.isNotEmpty()) blocks += MarkdownBlock.Quote(inner)
            }
            GFMElementTypes.ALERT -> {
                val inner = parseBlocks(node.children, text, linkMap)
                if (inner.isNotEmpty()) blocks += MarkdownBlock.Quote(inner)
            }
            GFMElementTypes.TABLE -> blocks += parseTable(node, text, linkMap)
            MarkdownTokenTypes.HORIZONTAL_RULE -> blocks += MarkdownBlock.Rule
            MarkdownElementTypes.HTML_BLOCK -> {
                val raw = node.getTextInNode(text).toString().trim()
                if (raw.isNotEmpty() && !raw.startsWith("<!--")) {
                    val parsed = parseHtmlBlock(raw)
                    if (parsed != null) {
                        blocks += parsed
                    } else {
                        blocks += MarkdownBlock.Paragraph(listOf(MarkdownInline.Text(raw)))
                    }
                }
            }
            else -> Unit
        }
    }
    return blocks
}

private data class SvgSpan(val start: Int, val end: Int)

private val htmlWrapperOnly = Regex("""^(?:\s*</?[A-Za-z][^>]*>)*\s*$""")

private fun parseParagraphBlocks(
    node: ASTNode,
    text: String,
    linkMap: LinkMap,
): List<MarkdownBlock> {
    val raw = node.getTextInNode(text).toString()
    val codeRanges = mutableListOf<IntRange>()
    collectCodeSpans(node, node.startOffset, codeRanges)
    val masked = maskRanges(raw, codeRanges)
    val svgSpans = findSvgSpans(masked)
    if (svgSpans.isNotEmpty()) {
        return splitAroundSvg(raw, masked, svgSpans)
    }
    if (looksLikeControlMarkup(masked)) {
        parseMarkdownInteractive(raw.trim())?.let { return listOf(MarkdownBlock.Interactive(it)) }
    }
    val inlines = trimInlines(parseInlines(node.children, text, linkMap))
    return if (inlines.isNotEmpty()) listOf(MarkdownBlock.Paragraph(inlines)) else emptyList()
}

private fun parseHtmlBlock(raw: String): List<MarkdownBlock>? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val svgSpans = findSvgSpans(trimmed)
    if (svgSpans.isNotEmpty()) {
        return splitAroundSvg(trimmed, trimmed, svgSpans)
    }
    if (looksLikeControlMarkup(trimmed)) {
        parseMarkdownInteractive(trimmed)?.let { return listOf(MarkdownBlock.Interactive(it)) }
    }
    return null
}

private fun collectCodeSpans(node: ASTNode, baseOffset: Int, out: MutableList<IntRange>) {
    if (node.type == MarkdownElementTypes.CODE_SPAN) {
        val start = (node.startOffset - baseOffset).coerceAtLeast(0)
        val end = (node.endOffset - baseOffset).coerceAtLeast(start)
        if (end > start) out += start until end
        return
    }
    for (child in node.children) collectCodeSpans(child, baseOffset, out)
}

private fun maskRanges(raw: String, ranges: List<IntRange>): String {
    if (ranges.isEmpty()) return raw
    val chars = raw.toCharArray()
    for (range in ranges) {
        for (index in range) {
            if (index in chars.indices) chars[index] = ' '
        }
    }
    return chars.concatToString()
}

private fun findSvgSpans(masked: String): List<SvgSpan> {
    val spans = mutableListOf<SvgSpan>()
    var searchFrom = 0
    while (searchFrom < masked.length) {
        val start = masked.indexOf("<svg", searchFrom, ignoreCase = true)
        if (start < 0) break
        val after = start + 4
        val boundary = after < masked.length &&
            (masked[after].isWhitespace() || masked[after] == '>' || masked[after] == '/')
        if (!boundary) {
            searchFrom = after
            continue
        }
        val openEnd = findTagEnd(masked, after)
        if (openEnd < 0) break
        val opening = masked.substring(start, openEnd + 1)
        if (opening.trimEnd().endsWith("/>")) {
            spans += SvgSpan(start, openEnd + 1)
            searchFrom = openEnd + 1
            continue
        }
        var searchClose = openEnd + 1
        var closeEnd = -1
        while (searchClose < masked.length) {
            val closeStart = masked.indexOf("</svg", searchClose, ignoreCase = true)
            if (closeStart < 0) break
            val closeAfter = closeStart + 5
            val closeBoundary = closeAfter >= masked.length ||
                masked[closeAfter].isWhitespace() ||
                masked[closeAfter] == '>'
            if (closeBoundary) {
                val tagEnd = findTagEnd(masked, closeAfter)
                if (tagEnd >= 0) {
                    closeEnd = tagEnd + 1
                    break
                }
            }
            searchClose = closeAfter
        }
        if (closeEnd < 0) {
            searchFrom = after
            continue
        }
        spans += SvgSpan(start, closeEnd)
        searchFrom = closeEnd
    }
    return spans
}

private fun findTagEnd(text: String, start: Int): Int {
    var quote: Char? = null
    var index = start
    while (index < text.length) {
        val char = text[index]
        if (quote != null) {
            if (char == quote) quote = null
        } else {
            when (char) {
                '"', '\'' -> quote = char
                '>' -> return index
            }
        }
        index += 1
    }
    return -1
}

private fun splitAroundSvg(
    raw: String,
    masked: String,
    spans: List<SvgSpan>,
): List<MarkdownBlock> {
    val blocks = mutableListOf<MarkdownBlock>()
    var cursor = 0
    for (span in spans) {
        if (span.start > cursor) {
            blocks += parseTextSegment(
                raw.substring(cursor, span.start),
                masked.substring(cursor, span.start),
            )
        }
        val fragment = raw.substring(span.start, span.end)
        val graphic = parseSvg(fragment)
        if (graphic != null) {
            blocks += MarkdownBlock.Svg(graphic)
        } else {
            blocks += MarkdownBlock.Paragraph(listOf(MarkdownInline.Text(fragment)))
        }
        cursor = span.end
    }
    if (cursor < raw.length) {
        blocks += parseTextSegment(raw.substring(cursor), masked.substring(cursor))
    }
    return blocks
}

private fun parseTextSegment(rawSegment: String, maskedSegment: String): List<MarkdownBlock> {
    val trimmed = rawSegment.trim()
    if (trimmed.isEmpty() || htmlWrapperOnly.matches(trimmed)) return emptyList()
    if (looksLikeControlMarkup(maskedSegment)) {
        parseMarkdownInteractive(trimmed)?.let { return listOf(MarkdownBlock.Interactive(it)) }
    }
    return parseMarkdown(trimmed)
}

private fun looksLikeControlMarkup(masked: String): Boolean {
    val trimmed = masked.trim()
    return trimmed.startsWith("<") && htmlContainsControls(trimmed)
}

private fun namespaceInteractiveBlocks(blocks: List<MarkdownBlock>): List<MarkdownBlock> {
    val usedKeys = mutableSetOf<String>()
    val usedGroups = mutableSetOf<String>()
    var blockIndex = 0

    fun rewrite(list: List<MarkdownBlock>): List<MarkdownBlock> = list.map { block ->
        when (block) {
            is MarkdownBlock.Interactive -> {
                val prefix = "b${blockIndex++}_"
                val blockKeys = mutableSetOf<String>()
                val blockGroups = mutableSetOf<String>()
                val items = block.items.map { item ->
                    when (item) {
                        is MarkdownInteractiveItem.Radio -> {
                            val group = item.group.takeIf { it in usedGroups }?.let { prefix + it }
                                ?: item.group
                            blockGroups += group
                            item.copy(group = group)
                        }
                        is MarkdownInteractiveItem.TextBox -> {
                            val key = item.key.takeIf { it in usedKeys }?.let { prefix + it }
                                ?: item.key
                            blockKeys += key
                            item.copy(key = key)
                        }
                        is MarkdownInteractiveItem.Button -> {
                            val key = item.key.takeIf { it in usedKeys }?.let { prefix + it }
                                ?: item.key
                            blockKeys += key
                            item.copy(key = key)
                        }
                        is MarkdownInteractiveItem.Text -> item
                    }
                }
                usedKeys += blockKeys
                usedGroups += blockGroups
                MarkdownBlock.Interactive(items)
            }
            is MarkdownBlock.ListBlock -> block.copy(items = block.items.map { rewrite(it) })
            is MarkdownBlock.Quote -> block.copy(blocks = rewrite(block.blocks))
            else -> block
        }
    }

    return rewrite(blocks)
}

private fun addHeading(
    blocks: MutableList<MarkdownBlock>,
    level: Int,
    node: ASTNode,
    text: String,
    linkMap: LinkMap,
) {
    val content = node.children.firstOrNull {
        it.type == MarkdownTokenTypes.ATX_CONTENT ||
            it.type == MarkdownTokenTypes.SETEXT_CONTENT
    } ?: return
    val inlines = trimInlines(parseInlines(content.children, text, linkMap))
    blocks += MarkdownBlock.Heading(level, inlines)
}

private fun parseList(
    node: ASTNode,
    ordered: Boolean,
    text: String,
    linkMap: LinkMap,
): MarkdownBlock.ListBlock {
    val items = node.children
        .filter { it.type == MarkdownElementTypes.LIST_ITEM }
        .map { item ->
            val blocks = parseBlocks(item.children, text, linkMap)
            val marker = item.children
                .firstOrNull { it.type == GFMTokenTypes.CHECK_BOX }
                ?.getTextInNode(text)
                ?.toString()
                ?.trim()
                .orEmpty()
            if (marker.isEmpty()) blocks else prependCheckBox(marker, blocks)
        }
    val start = if (ordered) listStart(node, text) else 1
    return MarkdownBlock.ListBlock(ordered, items, start)
}

/** GFM task items carry the checkbox token on the item, not inside its paragraph. */
private fun prependCheckBox(marker: String, blocks: List<MarkdownBlock>): List<MarkdownBlock> {
    val first = blocks.firstOrNull()
    return if (first is MarkdownBlock.Paragraph) {
        val inlines = listOf(MarkdownInline.Text("$marker ")) + first.inlines
        listOf(first.copy(inlines = inlines)) + blocks.drop(1)
    } else {
        listOf(MarkdownBlock.Paragraph(listOf(MarkdownInline.Text(marker)))) + blocks
    }
}

private fun listStart(node: ASTNode, text: String): Int {
    val number = node.children
        .firstOrNull { it.type == MarkdownElementTypes.LIST_ITEM }
        ?.children
        ?.firstOrNull { it.type == MarkdownTokenTypes.LIST_NUMBER }
        ?.getTextInNode(text)
        ?.toString()
        .orEmpty()
    return number.trim().takeWhile { it.isDigit() }.toIntOrNull() ?: 1
}

private fun parseCodeFence(node: ASTNode, text: String): MarkdownBlock.CodeBlock {
    var language: String? = null
    var inContent = false
    val code = StringBuilder()
    for (child in node.children) {
        when (child.type) {
            MarkdownTokenTypes.FENCE_LANG -> {
                val info = child.getTextInNode(text).toString().trim()
                language = info.split(Regex("\\s+"), limit = 2)
                    .firstOrNull()
                    ?.takeIf { it.isNotEmpty() }
            }
            MarkdownTokenTypes.EOL -> {
                if (inContent) code.append('\n') else inContent = true
            }
            MarkdownTokenTypes.CODE_FENCE_CONTENT -> {
                inContent = true
                code.append(child.getTextInNode(text))
            }
            else -> Unit
        }
    }
    return MarkdownBlock.CodeBlock(language, code.toString().trimEnd('\n'))
}

private fun parseCodeBlock(node: ASTNode, text: String): MarkdownBlock.CodeBlock {
    val raw = node.getTextInNode(text).toString().trimEnd('\n')
    val code = raw.lines().joinToString("\n") { it.removePrefix("    ") }
    return MarkdownBlock.CodeBlock(null, code)
}

private fun parseTable(
    node: ASTNode,
    text: String,
    linkMap: LinkMap,
): MarkdownBlock.Table {
    val header = node.children
        .firstOrNull { it.type == GFMElementTypes.HEADER }
        ?.let { parseTableRow(it, text, linkMap) }
        .orEmpty()
    val rows = node.children
        .filter { it.type == GFMElementTypes.ROW }
        .map { parseTableRow(it, text, linkMap) }
    val alignments = node.children
        .firstOrNull { it.type == GFMTokenTypes.TABLE_SEPARATOR }
        ?.let { parseAlignments(it.getTextInNode(text)) }
        .orEmpty()
    val columns = maxOf(header.size, rows.maxOfOrNull { it.size } ?: 0)
    return MarkdownBlock.Table(
        header = List(columns) { index -> header.getOrElse(index) { emptyList() } },
        rows = rows.map { row -> List(columns) { index -> row.getOrElse(index) { emptyList() } } },
        alignments = List(columns) { index ->
            alignments.getOrElse(index) { MarkdownAlign.DEFAULT }
        },
    )
}

private fun parseTableRow(
    node: ASTNode,
    text: String,
    linkMap: LinkMap,
): List<List<MarkdownInline>> =
    node.children
        .filter { it.type == GFMTokenTypes.CELL }
        .map { cell -> trimInlines(parseInlines(cell.children, text, linkMap)) }

private fun parseAlignments(separator: CharSequence): List<MarkdownAlign> =
    separator.toString()
        .split('|')
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .map { cell ->
            val starts = cell.startsWith(":")
            val ends = cell.endsWith(":")
            when {
                starts && ends -> MarkdownAlign.CENTER
                starts -> MarkdownAlign.START
                ends -> MarkdownAlign.END
                else -> MarkdownAlign.DEFAULT
            }
        }

private fun parseInlines(
    nodes: List<ASTNode>,
    text: String,
    linkMap: LinkMap,
    style: InlineStyle = InlineStyle(),
): List<MarkdownInline> {
    val out = mutableListOf<MarkdownInline>()
    var skipOneSpace = false

    fun addText(raw: String, flags: InlineStyle = style, code: Boolean = false) {
        if (raw.isEmpty()) return
        val last = out.lastOrNull()
        if (last is MarkdownInline.Text && !code && !last.code &&
            last.bold == flags.bold && last.italic == flags.italic && last.strike == flags.strike
        ) {
            out[out.lastIndex] = last.copy(text = last.text + raw)
        } else {
            out += MarkdownInline.Text(raw, flags.bold, flags.italic, flags.strike, code)
        }
    }

    var index = 0
    while (index < nodes.size) {
        val node = nodes[index]
        if (node.type != MarkdownTokenTypes.BLOCK_QUOTE &&
            node.type != MarkdownTokenTypes.WHITE_SPACE
        ) {
            skipOneSpace = false
        }
        if (node.type == MarkdownTokenTypes.LT &&
            nodes.getOrNull(index + 1)?.type == MarkdownTokenTypes.EMAIL_AUTOLINK &&
            nodes.getOrNull(index + 2)?.type == MarkdownTokenTypes.GT
        ) {
            val email = cleanUrl(nodes[index + 1].getTextInNode(text).toString())
            if (email.isNotEmpty()) {
                out += MarkdownInline.Link(
                    "mailto:$email",
                    listOf(MarkdownInline.Text(email, style.bold, style.italic, style.strike)),
                )
            }
            index += 3
            continue
        }
        when (node.type) {
            MarkdownTokenTypes.TEXT,
            MarkdownTokenTypes.CODE_LINE,
            MarkdownTokenTypes.HTML_TAG,
            MarkdownTokenTypes.BAD_CHARACTER -> addText(node.leafText(text))
            MarkdownTokenTypes.WHITE_SPACE -> {
                var raw = node.getTextInNode(text).toString()
                if (skipOneSpace) {
                    raw = raw.removePrefix(" ")
                    skipOneSpace = false
                }
                addText(raw)
            }
            MarkdownTokenTypes.EOL -> addText("\n")
            // The parser emits a hard break for the trailing spaces or backslash and the
            // following EOL for the newline; let the EOL add the newline once.
            MarkdownTokenTypes.HARD_LINE_BREAK -> Unit
            MarkdownTokenTypes.BLOCK_QUOTE -> skipOneSpace = true
            MarkdownElementTypes.EMPH -> out += parseInlines(
                node.innerChildren(MarkdownTokenTypes.EMPH),
                text,
                linkMap,
                style.copy(italic = true),
            )
            MarkdownElementTypes.STRONG -> out += parseInlines(
                node.innerChildren(MarkdownTokenTypes.EMPH),
                text,
                linkMap,
                style.copy(bold = true),
            )
            GFMElementTypes.STRIKETHROUGH -> out += parseInlines(
                node.innerChildren(GFMTokenTypes.TILDE),
                text,
                linkMap,
                style.copy(strike = true),
            )
            GFMElementTypes.HIGHLIGHT -> out += parseInlines(
                node.innerChildren(GFMTokenTypes.EQUALS),
                text,
                linkMap,
                style.copy(bold = true),
            )
            MarkdownElementTypes.CODE_SPAN -> {
                val content = node.children
                    .drop(1)
                    .dropLast(1)
                    .joinToString("") { it.getTextInNode(text).toString() }
                    .trim()
                if (content.isNotEmpty()) {
                    out += MarkdownInline.Text(content, style.bold, style.italic, style.strike, code = true)
                }
            }
            MarkdownElementTypes.INLINE_LINK -> addInlineLink(out, node, text, linkMap, style)
            MarkdownElementTypes.FULL_REFERENCE_LINK,
            MarkdownElementTypes.SHORT_REFERENCE_LINK -> addReferenceLink(out, node, text, linkMap, style)
            MarkdownElementTypes.AUTOLINK -> addAutoLink(out, node, text, style)
            MarkdownTokenTypes.EMAIL_AUTOLINK -> {
                val email = cleanUrl(node.getTextInNode(text).toString())
                if (email.isNotEmpty()) {
                    out += MarkdownInline.Link(
                        "mailto:$email",
                        listOf(MarkdownInline.Text(email, style.bold, style.italic, style.strike)),
                    )
                }
            }
            GFMTokenTypes.GFM_AUTOLINK -> {
                val raw = node.getTextInNode(text).toString()
                if (raw.isNotEmpty()) {
                    val url = if (raw.startsWith("www.", ignoreCase = true)) "http://$raw" else raw
                    out += MarkdownInline.Link(url, listOf(MarkdownInline.Text(raw, style.bold, style.italic, style.strike)))
                }
            }
            MarkdownElementTypes.IMAGE -> addImage(out, node, text, linkMap, style)
            else -> {
                if (node.children.isNotEmpty()) {
                    out += parseInlines(node.children, text, linkMap, style)
                } else {
                    addText(node.leafText(text))
                }
            }
        }
        index += 1
    }
    return out
}

/** Leaves of the markdown tree, decoded for display (escapes and entities resolved). */
private fun ASTNode.leafText(text: String): String {
    if (type == MarkdownTokenTypes.BLOCK_QUOTE) return ""
    return decodeLeafText(getTextInNode(text))
}

private val decodeRegex = Regex(
    """&(?:([a-zA-Z0-9]+)|#([0-9]{1,8})|#[xX]([a-fA-F0-9]{1,8}));|\\([!"#${'$'}%&'()*+,\-./:;<=>?@\[\\\]^_`{|}~])""",
)

private fun decodeLeafText(raw: CharSequence): String =
    decodeRegex.replace(raw) { match ->
        val groups = match.groups
        val escaped = groups[4]?.value
        if (escaped != null) {
            escaped
        } else {
            val code = when {
                groups[1] != null -> Entities.map[match.value]
                groups[2] != null -> groups[2]?.value?.toIntOrNull()
                groups[3] != null -> groups[3]?.value?.toIntOrNull(16)
                else -> null
            }
            if (code == null) match.value else codePointToString(code)
        }
    }

private fun codePointToString(code: Int): String = when {
    code in 0..0xFFFF -> code.toChar().toString()
    code in 0x10000..0x10FFFF -> {
        val offset = code - 0x10000
        val high = (0xD800 + (offset shr 10)).toChar()
        val low = (0xDC00 + (offset and 0x3FF)).toChar()
        "$high$low"
    }
    else -> "\uFFFD"
}

/** Children of an emphasis-like node without its equal delimiter tokens at both ends. */
private fun ASTNode.innerChildren(delimiter: IElementType): List<ASTNode> {
    if (children.isEmpty()) return children
    var left = 0
    var right = children.lastIndex
    while (left < right &&
        children[left].type == delimiter &&
        children[right].type == delimiter
    ) {
        left += 1
        right -= 1
    }
    return children.subList(left, right + 1)
}

/** Children of a LINK_TEXT/LINK_LABEL node without the surrounding bracket tokens. */
private fun ASTNode.linkLabelChildren(): List<ASTNode> {
    var result = children
    if (result.firstOrNull()?.type == MarkdownTokenTypes.LBRACKET) {
        result = result.drop(1)
    }
    if (result.lastOrNull()?.type == MarkdownTokenTypes.RBRACKET) {
        result = result.dropLast(1)
    }
    return result
}

private fun parseLinkLabel(
    node: ASTNode?,
    text: String,
    linkMap: LinkMap,
    style: InlineStyle,
): List<MarkdownInline> = trimInlines(
    node?.let { parseInlines(it.linkLabelChildren(), text, linkMap, style) }.orEmpty(),
)

private fun addImage(
    out: MutableList<MarkdownInline>,
    node: ASTNode,
    text: String,
    linkMap: LinkMap,
    style: InlineStyle,
) {
    val alt = node.findLinkLabel()
        ?.let { parseLinkLabel(it, text, linkMap, style) }
        ?.let(::markdownInlineText)
        .orEmpty()
    val inlineLink = node.findDescendantOfType(MarkdownElementTypes.INLINE_LINK)
    val destinationNode = inlineLink?.findDescendantOfType(MarkdownElementTypes.AUTOLINK)
        ?: inlineLink?.findDescendantOfType(MarkdownElementTypes.LINK_DESTINATION)
    var url = cleanUrl(destinationNode?.getTextInNode(text)?.toString())
    if (url.isEmpty()) {
        val reference = node.findDescendantOfType(MarkdownElementTypes.FULL_REFERENCE_LINK)
            ?: node.findDescendantOfType(MarkdownElementTypes.SHORT_REFERENCE_LINK)
        val labelNode = reference?.findDescendantOfType(MarkdownElementTypes.LINK_LABEL)
            ?: node.findDescendantOfType(MarkdownElementTypes.LINK_LABEL)
        url = labelNode
            ?.let { linkMap.getLinkInfo(it.getTextInNode(text))?.destination?.toString() }
            ?.let(::cleanUrl)
            .orEmpty()
    }
    if (url.isEmpty()) {
        if (alt.isNotEmpty()) {
            val last = out.lastOrNull()
            if (last is MarkdownInline.Text && !last.code &&
                last.bold == style.bold && last.italic == style.italic && last.strike == style.strike
            ) {
                out[out.lastIndex] = last.copy(text = last.text + alt)
            } else {
                out += MarkdownInline.Text(alt, style.bold, style.italic, style.strike)
            }
        }
    } else {
        out += MarkdownInline.Image(url, alt)
    }
}

private fun ASTNode.findDescendantOfType(type: IElementType): ASTNode? {
    if (this.type == type) return this
    for (child in children) {
        child.findDescendantOfType(type)?.let { return it }
    }
    return null
}

private fun addInlineLink(
    out: MutableList<MarkdownInline>,
    node: ASTNode,
    text: String,
    linkMap: LinkMap,
    style: InlineStyle,
) {
    val labelNode = node.findChildOfType(MarkdownElementTypes.LINK_TEXT)
    val label = parseLinkLabel(labelNode, text, linkMap, style)
    val destinationNode = node.findChildOfType(MarkdownElementTypes.AUTOLINK)
        ?: node.findChildOfType(MarkdownElementTypes.LINK_DESTINATION)
    val url = cleanUrl(destinationNode?.getTextInNode(text)?.toString())
    when {
        url.isEmpty() -> out += label
        label.isEmpty() -> out += MarkdownInline.Link(url, listOf(MarkdownInline.Text(url, style.bold, style.italic, style.strike)))
        else -> out += MarkdownInline.Link(url, label)
    }
}

private fun addReferenceLink(
    out: MutableList<MarkdownInline>,
    node: ASTNode,
    text: String,
    linkMap: LinkMap,
    style: InlineStyle,
) {
    val labelNode = node.findChildOfType(MarkdownElementTypes.LINK_LABEL)
    val textNode = node.findChildOfType(MarkdownElementTypes.LINK_TEXT) ?: labelNode
    val label = parseLinkLabel(textNode, text, linkMap, style)
    val url = labelNode
        ?.let { linkMap.getLinkInfo(it.getTextInNode(text))?.destination?.toString() }
        ?.let(::cleanUrl)
        .orEmpty()
    when {
        // An unresolved reference link stays literal, brackets included.
        url.isEmpty() -> out += parseInlines(node.children, text, linkMap, style)
        label.isEmpty() -> out += MarkdownInline.Link(url, listOf(MarkdownInline.Text(url, style.bold, style.italic, style.strike)))
        else -> out += MarkdownInline.Link(url, label)
    }
}

private fun addAutoLink(
    out: MutableList<MarkdownInline>,
    node: ASTNode,
    text: String,
    style: InlineStyle,
) {
    val inner = node.children.firstOrNull {
        it.type == MarkdownTokenTypes.AUTOLINK || it.type == MarkdownTokenTypes.EMAIL_AUTOLINK
    }
    val raw = cleanUrl(inner?.getTextInNode(text)?.toString() ?: node.getTextInNode(text).toString())
    if (raw.isEmpty()) return
    val url = if (raw.contains('@') && !raw.contains("://") && !raw.startsWith("mailto:", true)) {
        "mailto:$raw"
    } else {
        raw
    }
    out += MarkdownInline.Link(url, listOf(MarkdownInline.Text(raw, style.bold, style.italic, style.strike)))
}

private fun ASTNode.findLinkLabel(): ASTNode? {
    if (type == MarkdownElementTypes.LINK_TEXT || type == MarkdownElementTypes.LINK_LABEL) return this
    for (child in children) {
        child.findLinkLabel()?.let { return it }
    }
    return null
}

private fun cleanUrl(raw: String?): String {
    val trimmed = raw.orEmpty().trim().removeSurrounding("<", ">").trim()
    return decodeLeafText(trimmed)
}

private fun trimInlines(inlines: List<MarkdownInline>): List<MarkdownInline> {
    if (inlines.isEmpty()) return inlines
    val result = inlines.toMutableList()
    while (result.isNotEmpty()) {
        val first = result.first()
        if (first is MarkdownInline.Text) {
            val trimmed = first.text.trimStart()
            if (trimmed.isEmpty()) {
                result.removeAt(0)
                continue
            }
            result[0] = first.copy(text = trimmed)
        }
        break
    }
    while (result.isNotEmpty()) {
        val last = result.last()
        if (last is MarkdownInline.Text) {
            val trimmed = last.text.trimEnd()
            if (trimmed.isEmpty()) {
                result.removeAt(result.lastIndex)
                continue
            }
            result[result.lastIndex] = last.copy(text = trimmed)
        }
        break
    }
    return result
}

private class SpaceState(var lastSpace: Boolean = true)

private fun singleLineInlines(inlines: List<MarkdownInline>): List<MarkdownInline> {
    val out = mutableListOf<MarkdownInline>()
    appendNormalized(inlines, out, SpaceState())
    trimTrailingInlines(out)
    return out
}

private fun appendNormalized(
    inlines: List<MarkdownInline>,
    out: MutableList<MarkdownInline>,
    state: SpaceState,
) {
    for (inline in inlines) {
        when (inline) {
            is MarkdownInline.Text -> {
                val sb = StringBuilder()
                for (ch in inline.text) {
                    if (ch.isWhitespace()) {
                        if (!state.lastSpace) {
                            sb.append(' ')
                            state.lastSpace = true
                        }
                    } else {
                        sb.append(ch)
                        state.lastSpace = false
                    }
                }
                if (sb.isNotEmpty()) {
                    val text = sb.toString()
                    val last = out.lastOrNull()
                    if (last is MarkdownInline.Text && !text.isEmpty() &&
                        last.bold == inline.bold && last.italic == inline.italic &&
                        last.strike == inline.strike && last.code == inline.code
                    ) {
                        out[out.lastIndex] = last.copy(text = last.text + text)
                    } else {
                        out += inline.copy(text = text)
                    }
                }
            }
            is MarkdownInline.Link -> {
                val children = mutableListOf<MarkdownInline>()
                appendNormalized(inline.children, children, state)
                if (children.isNotEmpty()) out += inline.copy(children = children)
            }
            is MarkdownInline.Image -> {
                state.lastSpace = false
                out += inline
            }
        }
    }
}

private fun trimTrailingInlines(inlines: MutableList<MarkdownInline>) {
    while (inlines.isNotEmpty()) {
        when (val last = inlines.last()) {
            is MarkdownInline.Text -> {
                val trimmed = last.text.trimEnd()
                if (trimmed.isEmpty()) {
                    inlines.removeAt(inlines.lastIndex)
                    continue
                }
                inlines[inlines.lastIndex] = last.copy(text = trimmed)
                return
            }
            is MarkdownInline.Link -> {
                val children = last.children.toMutableList()
                trimTrailingInlines(children)
                if (children.isEmpty()) {
                    inlines.removeAt(inlines.lastIndex)
                    continue
                }
                inlines[inlines.lastIndex] = last.copy(children = children)
                return
            }
            is MarkdownInline.Image -> return
        }
    }
}

private fun appendInlineText(builder: StringBuilder, inlines: List<MarkdownInline>) {
    for (inline in inlines) {
        when (inline) {
            is MarkdownInline.Text -> builder.append(inline.text)
            is MarkdownInline.Link -> appendInlineText(builder, inline.children)
            is MarkdownInline.Image -> builder.append(inline.alt)
        }
    }
}
