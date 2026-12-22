package de.hohlbein.agenteverywhere.shared

data class SvgViewBox(
    val minX: Float,
    val minY: Float,
    val width: Float,
    val height: Float,
)

/**
 * Affine SVG transform in source order, stored as the matrix
 * [a c e; b d f; 0 0 1]. Keeping the full matrix preserves transform order and
 * rotation centres instead of collapsing them into a translate/scale/rotate triple.
 */
data class SvgTransform(
    val a: Float = 1f,
    val b: Float = 0f,
    val c: Float = 0f,
    val d: Float = 1f,
    val e: Float = 0f,
    val f: Float = 0f,
) {
    val translateX: Float get() = e
    val translateY: Float get() = f
    val scaleX: Float get() = kotlin.math.sqrt(a * a + b * b)
    val scaleY: Float get() = kotlin.math.sqrt(c * c + d * d)
    val rotate: Float get() = kotlin.math.atan2(b, a) * 180f / kotlin.math.PI.toFloat()

    val isIdentity: Boolean
        get() = a == 1f && b == 0f && c == 0f && d == 1f && e == 0f && f == 0f

    fun multiply(other: SvgTransform): SvgTransform = SvgTransform(
        a = a * other.a + c * other.b,
        b = b * other.a + d * other.b,
        c = a * other.c + c * other.d,
        d = b * other.c + d * other.d,
        e = a * other.e + c * other.f + e,
        f = b * other.e + d * other.f + f,
    )

    fun mapX(x: Float, y: Float): Float = a * x + c * y + e

    fun mapY(x: Float, y: Float): Float = b * x + d * y + f
}

enum class SvgLineCap { BUTT, ROUND, SQUARE }
enum class SvgLineJoin { MITER, ROUND, BEVEL }
enum class SvgFillRule { NON_ZERO, EVEN_ODD }
enum class SvgTextAnchor { START, MIDDLE, END }

data class SvgStyle(
    val fill: String? = "currentColor",
    val fillOpacity: Float = 1f,
    val stroke: String? = null,
    val strokeOpacity: Float = 1f,
    val strokeWidth: Float = 1f,
    val opacity: Float = 1f,
    val lineCap: SvgLineCap = SvgLineCap.BUTT,
    val lineJoin: SvgLineJoin = SvgLineJoin.MITER,
    val fillRule: SvgFillRule = SvgFillRule.NON_ZERO,
    val fontSize: Float = 16f,
    val fontWeight: Int = 400,
    val textAnchor: SvgTextAnchor = SvgTextAnchor.START,
)

data class SvgPoint(val x: Float, val y: Float)

sealed interface SvgNode {
    data class Group(
        val transform: SvgTransform = SvgTransform(),
        val children: List<SvgNode> = emptyList(),
    ) : SvgNode

    data class Rect(
        val x: Float,
        val y: Float,
        val width: Float,
        val height: Float,
        val rx: Float = 0f,
        val ry: Float = 0f,
        val style: SvgStyle = SvgStyle(),
    ) : SvgNode

    data class Circle(
        val cx: Float,
        val cy: Float,
        val r: Float,
        val style: SvgStyle = SvgStyle(),
    ) : SvgNode

    data class Ellipse(
        val cx: Float,
        val cy: Float,
        val rx: Float,
        val ry: Float,
        val style: SvgStyle = SvgStyle(),
    ) : SvgNode

    data class Line(
        val x1: Float,
        val y1: Float,
        val x2: Float,
        val y2: Float,
        val style: SvgStyle = SvgStyle(),
    ) : SvgNode

    data class Polyline(
        val points: List<SvgPoint>,
        val closed: Boolean = false,
        val style: SvgStyle = SvgStyle(),
    ) : SvgNode

    data class Path(
        val data: String,
        val style: SvgStyle = SvgStyle(),
    ) : SvgNode

    data class Text(
        val text: String,
        val x: Float,
        val y: Float,
        val style: SvgStyle = SvgStyle(),
    ) : SvgNode
}

data class SvgGraphic(
    val viewBox: SvgViewBox? = null,
    val width: Float? = null,
    val height: Float? = null,
    val title: String? = null,
    val nodes: List<SvgNode> = emptyList(),
) {
    val aspectRatio: Float
        get() {
            val vb = viewBox
            if (vb != null && vb.width > 0f && vb.height > 0f) {
                return vb.width / vb.height
            }
            val w = width
            val h = height
            if (w != null && h != null && w > 0f && h > 0f) return w / h
            return 1.5f
        }
}

/** Parses an SVG fragment into the platform-neutral vector model used by the chat renderer. */
fun parseSvg(xml: String): SvgGraphic? {
    val tokens = tokenizeSvg(xml)
    if (tokens.isEmpty()) return null
    val stack = ArrayDeque<SvgBuilder>()
    var root: SvgBuilder? = null
    var result: SvgGraphic? = null
    val rootTitle = extractSvgTitle(xml)

    fun attach(builder: SvgBuilder) {
        if (builder === root) {
            result = SvgGraphic(
                viewBox = parseViewBox(builder.attrs["viewbox"]),
                width = parseLength(builder.attrs["width"]),
                height = parseLength(builder.attrs["height"]),
                title = builder.attrs["aria-label"]?.trim()?.takeIf { it.isNotEmpty() }
                    ?: rootTitle,
                nodes = builder.nodes.toList(),
            )
            return
        }
        val parent = stack.lastOrNull() ?: return
        val node = builder.toNode()
        if (node != null) {
            parent.nodes += node
        } else if (builder.text.isNotEmpty() && parent.name == "text") {
            parent.text.append(builder.text)
        }
    }

    fun pop() {
        if (stack.isEmpty()) return
        val builder = stack.removeLast()
        attach(builder)
    }

    for (token in tokens) {
        when (token) {
            is SvgXmlToken.Start -> {
                val parent = stack.lastOrNull()
                val style = resolveSvgStyle(parent?.style ?: SvgStyle(), token.attrs)
                val builder = SvgBuilder(
                    name = token.name,
                    attrs = token.attrs,
                    style = style,
                    transform = parseSvgTransform(token.attrs["transform"]),
                )
                if (token.name == "svg" && parent == null) root = builder
                stack.addLast(builder)
                if (token.selfClosing) pop()
            }
            is SvgXmlToken.End -> {
                var guard = 0
                while (stack.isNotEmpty() && guard < 512) {
                    val top = stack.last()
                    pop()
                    guard++
                    if (top.name == token.name) break
                }
            }
            is SvgXmlToken.Text -> {
                stack.lastOrNull()?.text?.append(token.text)
            }
        }
    }
    var guard = 0
    while (stack.isNotEmpty() && guard < 512) {
        pop()
        guard++
    }
    return result
}

private class SvgBuilder(
    val name: String,
    val attrs: Map<String, String>,
    val style: SvgStyle,
    val transform: SvgTransform,
) {
    val nodes = mutableListOf<SvgNode>()
    val text = StringBuilder()

    fun toNode(): SvgNode? {
        val node: SvgNode? = when (name) {
            "g", "a", "switch" -> {
                if (nodes.isEmpty()) null else SvgNode.Group(transform, nodes.toList())
            }
            "rect" -> SvgNode.Rect(
                x = attrFloat("x"),
                y = attrFloat("y"),
                width = attrFloat("width"),
                height = attrFloat("height"),
                rx = attrFloat("rx").takeIf { it > 0f } ?: attrFloat("ry"),
                ry = attrFloat("ry").takeIf { it > 0f } ?: attrFloat("rx"),
                style = style,
            )
            "circle" -> SvgNode.Circle(
                cx = attrFloat("cx"),
                cy = attrFloat("cy"),
                r = attrFloat("r"),
                style = style,
            )
            "ellipse" -> SvgNode.Ellipse(
                cx = attrFloat("cx"),
                cy = attrFloat("cy"),
                rx = attrFloat("rx"),
                ry = attrFloat("ry"),
                style = style,
            )
            "line" -> SvgNode.Line(
                x1 = attrFloat("x1"),
                y1 = attrFloat("y1"),
                x2 = attrFloat("x2"),
                y2 = attrFloat("y2"),
                style = style,
            )
            "polyline", "polygon" -> SvgNode.Polyline(
                points = parseSvgPoints(attrs["points"]),
                closed = name == "polygon",
                style = style,
            )
            "path" -> attrs["d"]?.trim()?.takeIf { it.isNotEmpty() }?.let { data ->
                SvgNode.Path(data, style)
            }
            "text" -> SvgNode.Text(
                text = text.toString().replace(Regex("\\s+"), " ").trim(),
                x = attrFloat("x"),
                y = attrFloat("y"),
                style = style,
            )
            "svg" -> if (nodes.isEmpty()) null else SvgNode.Group(transform, nodes.toList())
            "defs", "clippath", "mask", "symbol", "title", "desc", "style" -> null
            else -> if (nodes.isNotEmpty()) SvgNode.Group(transform, nodes.toList()) else null
        }
        if (node == null || node is SvgNode.Group || transform.isIdentity) return node
        return SvgNode.Group(transform, listOf(node))
    }

    private fun attrFloat(name: String): Float =
        attrs[name]?.trim()?.toFloatOrNull() ?: 0f
}

private sealed interface SvgXmlToken {
    data class Start(
        val name: String,
        val attrs: Map<String, String>,
        val selfClosing: Boolean,
    ) : SvgXmlToken

    data class End(val name: String) : SvgXmlToken
    data class Text(val text: String) : SvgXmlToken
}

private fun tokenizeSvg(xml: String): List<SvgXmlToken> {
    val tokens = mutableListOf<SvgXmlToken>()
    var i = 0
    val length = xml.length
    while (i < length) {
        if (xml[i] != '<') {
            val next = xml.indexOf('<', i).let { if (it < 0) length else it }
            val raw = xml.substring(i, next)
            if (raw.isNotEmpty()) tokens += SvgXmlToken.Text(decodeMarkdownHtmlEntities(raw))
            i = next
            continue
        }
        when {
            xml.startsWith("<!--", i) -> {
                val end = xml.indexOf("-->", i + 4)
                i = if (end < 0) length else end + 3
            }
            xml.startsWith("<![CDATA[", i) -> {
                val end = xml.indexOf("]]>", i + 9)
                val raw = if (end < 0) xml.substring(i + 9) else xml.substring(i + 9, end)
                tokens += SvgXmlToken.Text(raw)
                i = if (end < 0) length else end + 3
            }
            xml.startsWith("<?", i) -> {
                val end = xml.indexOf("?>", i + 2)
                i = if (end < 0) length else end + 2
            }
            xml.startsWith("<!", i) -> {
                val end = findTagEnd(xml, i + 2)
                i = if (end < 0) length else end + 1
            }
            xml.startsWith("</", i) -> {
                val end = findTagEnd(xml, i + 2)
                if (end < 0) {
                    i = length
                } else {
                    val name = xml.substring(i + 2, end).trim()
                        .substringBefore(' ')
                        .substringBefore('\t')
                        .substringBefore('\n')
                        .lowercase()
                    if (name.isNotEmpty()) tokens += SvgXmlToken.End(name)
                    i = end + 1
                }
            }
            else -> {
                val end = findTagEnd(xml, i + 1)
                if (end < 0) break
                var inner = xml.substring(i + 1, end).trim()
                val selfClosing = inner.endsWith("/")
                if (selfClosing) inner = inner.dropLast(1).trim()
                val nameEnd = inner.indexOfFirst { it.isWhitespace() || it == '/' }
                val name = (if (nameEnd < 0) inner else inner.substring(0, nameEnd)).lowercase()
                val attrs = if (nameEnd < 0) emptyMap() else parseAttributes(inner.substring(nameEnd + 1))
                if (name.isNotEmpty()) tokens += SvgXmlToken.Start(name, attrs, selfClosing)
                i = end + 1
            }
        }
    }
    return tokens
}

internal fun findTagEnd(text: String, start: Int): Int {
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

internal fun parseAttributes(raw: String): Map<String, String> {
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

private fun parseSvgStyleAttribute(raw: String?): Map<String, String> {
    if (raw.isNullOrBlank()) return emptyMap()
    val map = mutableMapOf<String, String>()
    for (part in raw.split(';')) {
        val colon = part.indexOf(':')
        if (colon <= 0) continue
        val key = part.substring(0, colon).trim().lowercase()
        val value = part.substring(colon + 1).trim()
        if (key.isNotEmpty()) map[key] = value
    }
    return map
}

private fun resolveSvgStyle(parent: SvgStyle, attrs: Map<String, String>): SvgStyle {
    val inline = parseSvgStyleAttribute(attrs["style"])
    fun raw(name: String): String? = inline[name] ?: attrs[name]

    val ownOpacity = raw("opacity")?.toFloatOrNull()?.coerceIn(0f, 1f) ?: 1f
    var style = parent.copy(opacity = (parent.opacity * ownOpacity).coerceIn(0f, 1f))

    raw("fill")?.let { value ->
        val trimmed = value.trim()
        style = style.copy(
            fill = if (trimmed.equals("none", true)) null else trimmed.takeIf { it.isNotEmpty() },
        )
    }
    raw("stroke")?.let { value ->
        val trimmed = value.trim()
        style = style.copy(
            stroke = if (trimmed.equals("none", true)) null else trimmed.takeIf { it.isNotEmpty() },
        )
    }
    raw("fill-opacity")?.toFloatOrNull()?.let {
        style = style.copy(fillOpacity = it.coerceIn(0f, 1f))
    }
    raw("stroke-opacity")?.toFloatOrNull()?.let {
        style = style.copy(strokeOpacity = it.coerceIn(0f, 1f))
    }
    raw("stroke-width")?.let { value ->
        parseSvgNumber(value)?.let { style = style.copy(strokeWidth = it.coerceAtLeast(0f)) }
    }
    raw("stroke-linecap")?.trim()?.lowercase()?.let {
        style = style.copy(
            lineCap = when (it) {
                "round" -> SvgLineCap.ROUND
                "square" -> SvgLineCap.SQUARE
                else -> SvgLineCap.BUTT
            },
        )
    }
    raw("stroke-linejoin")?.trim()?.lowercase()?.let {
        style = style.copy(
            lineJoin = when (it) {
                "round" -> SvgLineJoin.ROUND
                "bevel" -> SvgLineJoin.BEVEL
                else -> SvgLineJoin.MITER
            },
        )
    }
    raw("fill-rule")?.trim()?.lowercase()?.let {
        style = style.copy(
            fillRule = if (it == "evenodd") SvgFillRule.EVEN_ODD else SvgFillRule.NON_ZERO,
        )
    }
    raw("font-size")?.let { value ->
        parseSvgNumber(value)?.let { style = style.copy(fontSize = it.coerceAtLeast(1f)) }
    }
    raw("font-weight")?.trim()?.lowercase()?.let {
        style = style.copy(
            fontWeight = when (it) {
                "bold", "bolder" -> 700
                "normal", "lighter" -> 400
                else -> it.toIntOrNull()?.coerceIn(1, 1000) ?: style.fontWeight
            },
        )
    }
    raw("text-anchor")?.trim()?.lowercase()?.let {
        style = style.copy(
            textAnchor = when (it) {
                "middle" -> SvgTextAnchor.MIDDLE
                "end" -> SvgTextAnchor.END
                else -> SvgTextAnchor.START
            },
        )
    }
    return style
}

private val svgNumberRegex = Regex("""[-+]?(?:\d+\.?\d*|\.\d+)(?:[eE][-+]?\d+)?""")
private val svgTransformRegex = Regex("""([a-zA-Z]+)\s*\(([^)]*)\)""")

private fun parseSvgNumber(raw: String): Float? =
    svgNumberRegex.find(raw)?.value?.toFloatOrNull()

private fun parseLength(raw: String?): Float? {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty() || trimmed.endsWith("%")) return null
    return svgNumberRegex.find(trimmed)?.value?.toFloatOrNull()
}

private fun parseViewBox(raw: String?): SvgViewBox? {
    val nums = svgNumberRegex.findAll(raw.orEmpty()).mapNotNull { it.value.toFloatOrNull() }.take(4).toList()
    if (nums.size < 4) return null
    return SvgViewBox(nums[0], nums[1], nums[2], nums[3])
}

private fun parseSvgPoints(raw: String?): List<SvgPoint> {
    val nums = svgNumberRegex.findAll(raw.orEmpty()).mapNotNull { it.value.toFloatOrNull() }.toList()
    val points = mutableListOf<SvgPoint>()
    var i = 0
    while (i + 1 < nums.size) {
        points += SvgPoint(nums[i], nums[i + 1])
        i += 2
    }
    return points
}

private fun parseSvgTransform(raw: String?): SvgTransform {
    if (raw.isNullOrBlank()) return SvgTransform()
    var result = SvgTransform()
    for (match in svgTransformRegex.findAll(raw)) {
        val name = match.groupValues[1].lowercase()
        val nums = svgNumberRegex.findAll(match.groupValues[2])
            .mapNotNull { it.value.toFloatOrNull() }
            .toList()
        val op = when (name) {
            "translate" -> SvgTransform(
                e = nums.getOrNull(0) ?: 0f,
                f = nums.getOrNull(1) ?: 0f,
            )
            "scale" -> {
                val sx = nums.getOrNull(0) ?: 1f
                val sy = nums.getOrNull(1) ?: sx
                SvgTransform(a = sx, d = sy)
            }
            "rotate" -> {
                val radians = (nums.getOrNull(0) ?: 0f) * kotlin.math.PI.toFloat() / 180f
                val cos = kotlin.math.cos(radians)
                val sin = kotlin.math.sin(radians)
                val rotation = SvgTransform(a = cos, b = sin, c = -sin, d = cos)
                val cx = nums.getOrNull(1)
                val cy = nums.getOrNull(2)
                if (cx != null && cy != null) {
                    SvgTransform(e = cx, f = cy)
                        .multiply(rotation)
                        .multiply(SvgTransform(e = -cx, f = -cy))
                } else {
                    rotation
                }
            }
            "skewx" -> {
                val radians = (nums.getOrNull(0) ?: 0f) * kotlin.math.PI.toFloat() / 180f
                SvgTransform(c = kotlin.math.tan(radians))
            }
            "skewy" -> {
                val radians = (nums.getOrNull(0) ?: 0f) * kotlin.math.PI.toFloat() / 180f
                SvgTransform(b = kotlin.math.tan(radians))
            }
            "matrix" -> SvgTransform(
                a = nums.getOrNull(0) ?: 1f,
                b = nums.getOrNull(1) ?: 0f,
                c = nums.getOrNull(2) ?: 0f,
                d = nums.getOrNull(3) ?: 1f,
                e = nums.getOrNull(4) ?: 0f,
                f = nums.getOrNull(5) ?: 0f,
            )
            else -> SvgTransform()
        }
        result = result.multiply(op)
    }
    return result
}

private fun extractSvgTitle(xml: String): String? {
    val match = Regex("""(?is)<title[^>]*>(.*?)</title>""").find(xml) ?: return null
    return decodeMarkdownHtmlEntities(match.groupValues[1]).replace(Regex("\\s+"), " ").trim()
        .takeIf { it.isNotEmpty() }
}

private val htmlEntityRegex = Regex("""&(#x?[0-9a-fA-F]+|[a-zA-Z]+);""")

internal fun decodeMarkdownHtmlEntities(raw: String): String =
    htmlEntityRegex.replace(raw) { match ->
        val entity = match.groupValues[1]
        when {
            entity == "amp" -> "&"
            entity == "lt" -> "<"
            entity == "gt" -> ">"
            entity == "quot" -> "\""
            entity == "apos" -> "'"
            entity == "nbsp" -> " "
            entity.startsWith("#x", ignoreCase = true) ->
                entity.drop(2).toIntOrNull(16)?.let(::svgCodePoint) ?: match.value
            entity.startsWith("#") ->
                entity.drop(1).toIntOrNull()?.let(::svgCodePoint) ?: match.value
            else -> match.value
        }
    }

private fun svgCodePoint(code: Int): String = when {
    code in 0..0xFFFF -> code.toChar().toString()
    code in 0x10000..0x10FFFF -> {
        val offset = code - 0x10000
        val high = (0xD800 + (offset shr 10)).toChar()
        val low = (0xDC00 + (offset and 0x3FF)).toChar()
        "$high$low"
    }
    else -> "\uFFFD"
}
