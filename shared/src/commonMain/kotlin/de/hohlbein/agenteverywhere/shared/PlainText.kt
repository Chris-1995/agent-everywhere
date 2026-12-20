package de.hohlbein.agenteverywhere.shared

private val imageLink = Regex("""!\[([^\]]*)]\(([^)]*)\)""")
private val inlineLink = Regex("""\[([^\]]*)]\(([^)]*)\)""")
private val referenceLink = Regex("""\[([^\]]+)]\[[^\]]*]""")
private val autoLink = Regex("""<((?:https?://|mailto:)[^>\s]+)>""")
private val inlineBackticks = Regex("""`+""")
private val inlineCode = Regex("""(`+)(.+?)\1""")
private val codePlaceholder = Regex("""\u0000(\d+)\u0000""")
private val boldStar = Regex("""\*\*([^*\n]+)\*\*""")
private val boldUnderscore = Regex("""__([^_\n]+)__""")
private val strike = Regex("""~~([^~\n]+)~~""")
private val italicStar = Regex("""(?<![\w*])\*([^\s*](?:[^*\n]*[^\s*])?)\*(?![\w*])""")
private val italicUnderscore =
    Regex("""(?<![\w_])_([^\s_](?:[^_\n]*[^\s_])?)_(?![\w_])""")
private val heading = Regex("""^\s{0,3}#{1,6}\s+""")
private val quote = Regex("""^\s{0,3}(?:>\s?)+""")
private val horizontalRule = Regex("""^\s{0,3}(?:[-*_]\s*){3,}$""")
private val bullet = Regex("""^(\s*)[-*+]\s+""")
private val whitespace = Regex("""\s+""")

/**
 * Renders Markdown as readable plain text for surfaces without a rich text renderer,
 * such as phone session previews and chat bubbles. Links keep their label, code and
 * emphasis lose their markers, and fenced code blocks keep their content.
 */
fun markdownToPlainText(markdown: String): String {
    val lines = markdown.replace("\r\n", "\n").replace('\r', '\n').split('\n')
    val output = mutableListOf<String>()
    var inFence = false
    for (raw in lines) {
        val trimmed = raw.trimStart()
        if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
            inFence = !inFence
            continue
        }
        if (inFence) {
            output += raw
            continue
        }
        if (horizontalRule.matches(raw)) {
            continue
        }
        var line = heading.replace(raw, "")
        line = quote.replace(line, "")
        line = bullet.replace(line) { "${it.groupValues[1]}• " }
        output += inlineMarkdown(line)
    }
    return output.joinToString("\n").trim()
}

private fun inlineMarkdown(text: String): String {
    val codeSpans = mutableListOf<String>()
    var result = inlineCode.replace(text) { match ->
        codeSpans += match.groupValues[2]
        "\u0000${codeSpans.lastIndex}\u0000"
    }
    result = imageLink.replace(result) { match ->
        match.groupValues[1].trim().ifEmpty { linkTarget(match.groupValues[2]) }
    }
    result = inlineLink.replace(result) { match ->
        match.groupValues[1].trim().ifEmpty { linkTarget(match.groupValues[2]) }
    }
    result = referenceLink.replace(result, "$1")
    result = autoLink.replace(result, "$1")
    result = inlineBackticks.replace(result, "")
    result = boldStar.replace(result, "$1")
    result = boldUnderscore.replace(result, "$1")
    result = strike.replace(result, "$1")
    result = italicStar.replace(result, "$1")
    result = italicUnderscore.replace(result, "$1")
    result = codePlaceholder.replace(result) { codeSpans[it.groupValues[1].toInt()] }
    return result
}

private fun linkTarget(raw: String): String =
    raw.trim().substringBefore(' ').trim('<', '>')

/** Plain-text preview on one line, so the session row can ellipsize long previews. */
fun singleLinePreview(text: String): String =
    markdownToPlainText(text).replace(whitespace, " ").trim()
