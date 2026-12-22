package de.hohlbein.agenteverywhere.shared

sealed interface MarkdownInteractiveItem {
    data class Text(val text: String) : MarkdownInteractiveItem

    data class Radio(
        val group: String,
        val value: String,
        val label: String,
        val checked: Boolean = false,
    ) : MarkdownInteractiveItem

    data class TextBox(
        val key: String,
        val placeholder: String = "",
        val initial: String = "",
        val multiline: Boolean = false,
    ) : MarkdownInteractiveItem

    data class Button(
        val key: String,
        val label: String,
        val primary: Boolean = false,
    ) : MarkdownInteractiveItem
}

sealed interface MarkdownControlEvent {
    data class RadioSelected(val group: String, val value: String) : MarkdownControlEvent
    data class TextChanged(val key: String, val value: String) : MarkdownControlEvent
    data class ButtonPressed(val key: String, val label: String) : MarkdownControlEvent
}

data class MarkdownControlState(
    val radios: Map<String, String> = emptyMap(),
    val texts: Map<String, String> = emptyMap(),
    val pressedButton: String? = null,
) {
    fun apply(event: MarkdownControlEvent): MarkdownControlState = when (event) {
        is MarkdownControlEvent.RadioSelected ->
            copy(radios = radios + (event.group to event.value))
        is MarkdownControlEvent.TextChanged ->
            copy(texts = texts + (event.key to event.value))
        is MarkdownControlEvent.ButtonPressed ->
            copy(pressedButton = event.key)
    }

    fun isRadioSelected(
        group: String,
        value: String,
        defaultChecked: Boolean = false,
    ): Boolean = radios[group]?.let { it == value } ?: defaultChecked

    fun textValue(key: String, initial: String = ""): String = texts[key] ?: initial
}

private sealed interface HtmlToken {
    data class Start(
        val name: String,
        val attrs: Map<String, String>,
        val selfClosing: Boolean,
    ) : HtmlToken

    data class End(val name: String) : HtmlToken
    data class Text(val text: String) : HtmlToken
}

private data class PendingRadio(
    val group: String,
    val value: String,
    val ariaLabel: String,
    val checked: Boolean,
    val checkbox: Boolean,
)

private val htmlControlTagRegex = Regex("""(?i)<\s*(?:input|button|textarea)\b""")

internal fun htmlContainsControls(raw: String): Boolean = htmlControlTagRegex.containsMatchIn(raw)

/**
 * Extracts radio buttons, buttons, text boxes and their surrounding labels from an HTML
 * fragment in an assistant answer. Returns null when the fragment has no such controls,
 * so the Markdown parser can keep the old literal fallback.
 */
fun parseMarkdownInteractive(raw: String): List<MarkdownInteractiveItem>? {
    val tokens = tokenizeHtml(raw)
    if (tokens.isEmpty()) return null

    val items = mutableListOf<MarkdownInteractiveItem>()
    val pendingText = StringBuilder()
    var hasControl = false
    var radioCount = 0
    var textCount = 0
    var buttonCount = 0

    var labelDepth = 0
    val labelText = StringBuilder()
    val labelRadios = mutableListOf<PendingRadio>()

    var buttonDepth = 0
    var buttonAttrs: Map<String, String>? = null
    val buttonText = StringBuilder()

    var textareaAttrs: Map<String, String>? = null
    val textareaText = StringBuilder()

    fun flushText() {
        val text = collapseHtmlText(pendingText.toString())
        pendingText.clear()
        if (text.isNotEmpty()) items += MarkdownInteractiveItem.Text(text)
    }

    fun finishLabel() {
        if (labelRadios.isNotEmpty()) {
            val label = collapseHtmlText(labelText.toString())
            for (radio in labelRadios) {
                radioCount++
                val value = radio.value.ifEmpty {
                    radio.ariaLabel.ifEmpty {
                        label.ifEmpty { "option$radioCount" }
                    }
                }
                val effectiveLabel = label.ifEmpty {
                    radio.ariaLabel.ifEmpty { value }
                }
                items += MarkdownInteractiveItem.Radio(
                    group = if (radio.checkbox) "${radio.group}:$value" else radio.group,
                    value = value,
                    label = effectiveLabel,
                    checked = radio.checked,
                )
            }
        } else {
            pendingText.append(labelText)
        }
        labelText.clear()
        labelRadios.clear()
    }

    fun finishButton() {
        val attrs = buttonAttrs ?: emptyMap()
        buttonCount++
        val label = collapseHtmlText(buttonText.toString()).ifEmpty {
            attrs["aria-label"]?.trim().orEmpty().ifEmpty {
                attrs["value"]?.trim().orEmpty().ifEmpty { "Button" }
            }
        }
        val key = attrs["id"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: attrs["name"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: "button$buttonCount"
        val classes = attrs["class"].orEmpty().lowercase()
            .split(Regex("[\\s_-]+"))
        val primary = classes.any { it == "primary" || it == "cta" || it == "accent" }
        items += MarkdownInteractiveItem.Button(key, label, primary)
        buttonAttrs = null
        buttonText.clear()
    }

    fun finishTextarea() {
        val attrs = textareaAttrs ?: return
        textCount++
        val key = attrs["id"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: attrs["name"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: "text$textCount"
        items += MarkdownInteractiveItem.TextBox(
            key = key,
            placeholder = attrs["placeholder"]?.trim().orEmpty(),
            initial = textareaText.toString().trim(),
            multiline = true,
        )
        textareaAttrs = null
        textareaText.clear()
    }

    for (token in tokens) {
        when (token) {
            is HtmlToken.Start -> when (token.name) {
                "label" -> {
                    if (labelDepth == 0) {
                        flushText()
                        labelText.clear()
                        labelRadios.clear()
                    }
                    labelDepth++
                }
                "input" -> {
                    val type = (token.attrs["type"] ?: "text").trim().lowercase()
                    when (type) {
                        "radio", "checkbox" -> {
                            hasControl = true
                            val checked = token.attrs.containsKey("checked") &&
                                !token.attrs["checked"].equals("false", ignoreCase = true)
                            val name = token.attrs["name"]?.trim().orEmpty()
                                .ifEmpty { if (type == "checkbox") "checkbox" else "radio" }
                            val aria = token.attrs["aria-label"]?.trim().orEmpty()
                            val value = token.attrs["value"]?.trim().orEmpty()
                            if (labelDepth > 0) {
                                labelRadios += PendingRadio(name, value, aria, checked, type == "checkbox")
                            } else {
                                radioCount++
                                val effectiveValue = value.ifEmpty {
                                    aria.ifEmpty { "option$radioCount" }
                                }
                                flushText()
                                items += MarkdownInteractiveItem.Radio(
                                    group = if (type == "checkbox") "$name:$effectiveValue" else name,
                                    value = effectiveValue,
                                    label = aria.ifEmpty { effectiveValue },
                                    checked = checked,
                                )
                            }
                        }
                        "text", "search", "email", "url", "tel", "number", "password", "" -> {
                            hasControl = true
                            flushText()
                            textCount++
                            val key = token.attrs["id"]?.trim()?.takeIf { it.isNotEmpty() }
                                ?: token.attrs["name"]?.trim()?.takeIf { it.isNotEmpty() }
                                ?: "text$textCount"
                            items += MarkdownInteractiveItem.TextBox(
                                key = key,
                                placeholder = token.attrs["placeholder"]?.trim().orEmpty(),
                                initial = token.attrs["value"]?.takeIf { it.isNotEmpty() }.orEmpty(),
                                multiline = false,
                            )
                        }
                        else -> Unit
                    }
                }
                "textarea" -> {
                    hasControl = true
                    flushText()
                    textareaAttrs = token.attrs
                    textareaText.clear()
                }
                "button" -> {
                    hasControl = true
                    flushText()
                    if (buttonDepth == 0) {
                        buttonAttrs = token.attrs
                        buttonText.clear()
                    }
                    buttonDepth++
                }
                else -> Unit
            }
            is HtmlToken.End -> when (token.name) {
                "label" -> if (labelDepth > 0) {
                    labelDepth--
                    if (labelDepth == 0) finishLabel()
                }
                "button" -> if (buttonDepth > 0) {
                    buttonDepth--
                    if (buttonDepth == 0) finishButton()
                }
                "textarea" -> if (textareaAttrs != null) finishTextarea()
                else -> Unit
            }
            is HtmlToken.Text -> {
                when {
                    buttonDepth > 0 -> buttonText.append(token.text)
                    textareaAttrs != null -> textareaText.append(token.text)
                    labelDepth > 0 -> labelText.append(token.text)
                    else -> pendingText.append(token.text)
                }
            }
        }
    }
    if (labelDepth > 0) finishLabel()
    if (buttonDepth > 0) finishButton()
    if (textareaAttrs != null) finishTextarea()
    flushText()
    if (!hasControl) return null
    return items.ifEmpty { null }
}

private fun collapseHtmlText(raw: String): String =
    raw.replace(Regex("\\s+"), " ").trim()

private fun tokenizeHtml(raw: String): List<HtmlToken> {
    val tokens = mutableListOf<HtmlToken>()
    var i = 0
    val length = raw.length
    val voidTags = setOf("input", "br", "img", "hr", "meta", "link", "source", "wbr")
    while (i < length) {
        if (raw[i] != '<') {
            val next = raw.indexOf('<', i).let { if (it < 0) length else it }
            val text = raw.substring(i, next)
            if (text.isNotEmpty()) tokens += HtmlToken.Text(decodeMarkdownHtmlEntities(text))
            i = next
            continue
        }
        when {
            raw.startsWith("<!--", i) -> {
                val end = raw.indexOf("-->", i + 4)
                i = if (end < 0) length else end + 3
            }
            raw.startsWith("<!", i) || raw.startsWith("<?", i) -> {
                val end = findHtmlTagEnd(raw, i + 2)
                i = if (end < 0) length else end + 1
            }
            raw.startsWith("</", i) -> {
                val end = findHtmlTagEnd(raw, i + 2)
                if (end < 0) {
                    i = length
                } else {
                    val name = raw.substring(i + 2, end).trim()
                        .substringBefore(' ')
                        .lowercase()
                    if (name.isNotEmpty()) tokens += HtmlToken.End(name)
                    i = end + 1
                }
            }
            else -> {
                val end = findHtmlTagEnd(raw, i + 1)
                if (end < 0) break
                var inner = raw.substring(i + 1, end).trim()
                val selfClosing = inner.endsWith("/")
                if (selfClosing) inner = inner.dropLast(1).trim()
                val nameEnd = inner.indexOfFirst { it.isWhitespace() || it == '/' }
                val name = (if (nameEnd < 0) inner else inner.substring(0, nameEnd)).lowercase()
                val attrs = if (nameEnd < 0) emptyMap() else parseHtmlAttributes(inner.substring(nameEnd + 1))
                if (name.isNotEmpty()) {
                    val isVoid = selfClosing || name in voidTags
                    tokens += HtmlToken.Start(name, attrs, isVoid)
                }
                i = end + 1
            }
        }
    }
    return tokens
}

private fun findHtmlTagEnd(text: String, start: Int): Int {
    var quote: Char? = null
    var i = start
    while (i < text.length) {
        val c = text[i]
        if (quote != null) {
            if (c == quote) quote = null
        } else {
            when (c) {
                '"', '\'' -> quote = c
                '>' -> return i
            }
        }
        i++
    }
    return -1
}

private fun parseHtmlAttributes(raw: String): Map<String, String> {
    val attrs = mutableMapOf<String, String>()
    var i = 0
    while (i < raw.length) {
        while (i < raw.length && (raw[i].isWhitespace() || raw[i] == '/')) i++
        if (i >= raw.length) break
        val nameStart = i
        while (i < raw.length && !raw[i].isWhitespace() && raw[i] != '=' && raw[i] != '/') i++
        val name = raw.substring(nameStart, i).lowercase()
        while (i < raw.length && raw[i].isWhitespace()) i++
        if (i < raw.length && raw[i] == '=') {
            i++
            while (i < raw.length && raw[i].isWhitespace()) i++
            val value = if (i < raw.length && (raw[i] == '"' || raw[i] == '\'')) {
                val quote = raw[i]
                i++
                val start = i
                while (i < raw.length && raw[i] != quote) i++
                val v = raw.substring(start, i)
                if (i < raw.length) i++
                v
            } else {
                val start = i
                while (i < raw.length && !raw[i].isWhitespace()) i++
                raw.substring(start, i)
            }
            if (name.isNotEmpty()) attrs[name] = decodeMarkdownHtmlEntities(value)
        } else {
            if (name.isNotEmpty()) attrs[name] = ""
        }
    }
    return attrs
}
