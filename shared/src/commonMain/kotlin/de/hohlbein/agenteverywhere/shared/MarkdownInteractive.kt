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
    val id: String = "",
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
    var labelForId = ""
    val labelText = StringBuilder()
    val labelRadios = mutableListOf<PendingRadio>()
    val pendingRadios = mutableListOf<PendingRadio>()
    val pendingForLabels = mutableMapOf<String, String>()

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

    fun emitRadio(radio: PendingRadio, labelHint: String) {
        val label = collapseHtmlText(labelHint)
        radioCount++
        val value = radio.value.ifEmpty {
            radio.ariaLabel.ifEmpty {
                label.ifEmpty { radio.id.ifEmpty { "option$radioCount" } }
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

    fun flushPendingRadios(labelHint: String = "") {
        if (pendingRadios.isEmpty()) return
        for ((index, radio) in pendingRadios.withIndex()) {
            emitRadio(radio, if (index == pendingRadios.lastIndex) labelHint else "")
        }
        pendingRadios.clear()
    }

    fun consumeStandaloneLabel(raw: String): Boolean {
        val text = collapseHtmlText(raw)
        if (text.isEmpty() || pendingRadios.isEmpty()) return false
        val radio = pendingRadios.removeAt(pendingRadios.lastIndex)
        flushPendingRadios()
        emitRadio(radio, text)
        return true
    }

    fun flushLabelBeforeControl() {
        if (labelDepth <= 0) return
        if (labelRadios.isNotEmpty()) {
            val label = collapseHtmlText(labelText.toString())
            for (radio in labelRadios) emitRadio(radio, label)
            labelRadios.clear()
        } else {
            val text = collapseHtmlText(labelText.toString())
            if (text.isNotEmpty()) items += MarkdownInteractiveItem.Text(text)
        }
        labelText.clear()
    }

    fun finishLabel() {
        val label = collapseHtmlText(labelText.toString())
        val forId = labelForId
        labelForId = ""
        if (labelRadios.isNotEmpty()) {
            for (radio in labelRadios) emitRadio(radio, label)
        } else if (forId.isNotEmpty()) {
            if (label.isNotEmpty()) pendingForLabels[forId] = label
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
        val id = attrs["id"]?.trim().orEmpty()
        val key = id.takeIf { it.isNotEmpty() }
            ?: attrs["name"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: "text$textCount"
        val forLabel = id.takeIf { it.isNotEmpty() }?.let { pendingForLabels.remove(it) }
        items += MarkdownInteractiveItem.TextBox(
            key = key,
            placeholder = attrs["placeholder"]?.trim().orEmpty().ifEmpty { forLabel.orEmpty() },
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
                        val forId = token.attrs["for"]?.trim().orEmpty()
                        labelForId = forId
                        if (pendingRadios.isNotEmpty()) {
                            val matched = if (forId.isEmpty()) {
                                emptyList()
                            } else {
                                pendingRadios.filter { it.id == forId }
                            }
                            pendingRadios.filter { it !in matched }.forEach { emitRadio(it, "") }
                            pendingRadios.clear()
                            labelRadios += matched
                        }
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
                            val id = token.attrs["id"]?.trim().orEmpty()
                            val pending = PendingRadio(name, value, aria, checked, type == "checkbox", id)
                            if (labelDepth > 0) {
                                labelRadios += pending
                            } else {
                                val forLabel = id.takeIf { it.isNotEmpty() }
                                    ?.let { pendingForLabels.remove(it) }
                                flushPendingRadios()
                                flushText()
                                if (forLabel != null) {
                                    emitRadio(pending, forLabel)
                                } else {
                                    pendingRadios += pending
                                }
                            }
                        }
                        "text", "search", "email", "url", "tel", "number", "password", "" -> {
                            hasControl = true
                            flushPendingRadios()
                            flushText()
                            flushLabelBeforeControl()
                            textCount++
                            val id = token.attrs["id"]?.trim().orEmpty()
                            val key = id.takeIf { it.isNotEmpty() }
                                ?: token.attrs["name"]?.trim()?.takeIf { it.isNotEmpty() }
                                ?: "text$textCount"
                            val forLabel = id.takeIf { it.isNotEmpty() }?.let { pendingForLabels.remove(it) }
                            items += MarkdownInteractiveItem.TextBox(
                                key = key,
                                placeholder = token.attrs["placeholder"]?.trim().orEmpty()
                                    .ifEmpty { forLabel.orEmpty() },
                                initial = token.attrs["value"]?.takeIf { it.isNotEmpty() }.orEmpty(),
                                multiline = false,
                            )
                        }
                        else -> Unit
                    }
                }
                "textarea" -> {
                    hasControl = true
                    flushPendingRadios()
                    flushText()
                    flushLabelBeforeControl()
                    textareaAttrs = token.attrs
                    textareaText.clear()
                }
                "button" -> {
                    hasControl = true
                    flushPendingRadios()
                    flushText()
                    flushLabelBeforeControl()
                    if (buttonDepth == 0) {
                        buttonAttrs = token.attrs
                        buttonText.clear()
                    }
                    buttonDepth++
                }
                else -> flushPendingRadios()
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
                else -> flushPendingRadios()
            }
            is HtmlToken.Text -> {
                when {
                    buttonDepth > 0 -> buttonText.append(token.text)
                    textareaAttrs != null -> textareaText.append(token.text)
                    labelDepth > 0 -> labelText.append(token.text)
                    pendingRadios.isNotEmpty() -> consumeStandaloneLabel(token.text)
                    else -> pendingText.append(token.text)
                }
            }
        }
    }
    if (labelDepth > 0) finishLabel()
    if (buttonDepth > 0) finishButton()
    if (textareaAttrs != null) finishTextarea()
    pendingForLabels.values.forEach { label ->
        if (label.isNotEmpty()) items += MarkdownInteractiveItem.Text(label)
    }
    pendingForLabels.clear()
    flushPendingRadios()
    flushText()
    if (!hasControl) return null
    return items.ifEmpty { null }
}

/**
 * Builds the chat text for a button press inside an interactive Markdown block from the
 * message's control state: the selected radio labels, the non-blank text box values and
 * finally the button label. Used when the host has no control event handler of its own.
 */
fun markdownControlPrompt(
    markdown: String,
    state: MarkdownControlState,
    buttonLabel: String,
): String {
    val items = mutableListOf<MarkdownInteractiveItem>()
    fun collect(blocks: List<MarkdownBlock>) {
        for (block in blocks) {
            when (block) {
                is MarkdownBlock.Interactive -> items += block.items
                is MarkdownBlock.ListBlock -> block.items.forEach(::collect)
                is MarkdownBlock.Quote -> collect(block.blocks)
                else -> Unit
            }
        }
    }
    collect(parseMarkdown(markdown))

    val lines = mutableListOf<String>()
    for (item in items) {
        when (item) {
            is MarkdownInteractiveItem.Radio -> {
                if (state.isRadioSelected(item.group, item.value, item.checked)) {
                    lines += item.label
                }
            }
            is MarkdownInteractiveItem.TextBox -> {
                val value = state.textValue(item.key, item.initial).trim()
                if (value.isNotEmpty()) {
                    val key = item.placeholder.takeIf { it.isNotBlank() } ?: item.key
                    lines += "$key: $value"
                }
            }
            else -> Unit
        }
    }
    lines += buttonLabel
    return lines.joinToString("\n")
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
                val end = findTagEnd(raw, i + 2)
                i = if (end < 0) length else end + 1
            }
            raw.startsWith("</", i) -> {
                val end = findTagEnd(raw, i + 2)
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
                val end = findTagEnd(raw, i + 1)
                if (end < 0) break
                var inner = raw.substring(i + 1, end).trim()
                val selfClosing = inner.endsWith("/")
                if (selfClosing) inner = inner.dropLast(1).trim()
                val nameEnd = inner.indexOfFirst { it.isWhitespace() || it == '/' }
                val name = (if (nameEnd < 0) inner else inner.substring(0, nameEnd)).lowercase()
                val attrs = if (nameEnd < 0) emptyMap() else parseAttributes(inner.substring(nameEnd + 1))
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
