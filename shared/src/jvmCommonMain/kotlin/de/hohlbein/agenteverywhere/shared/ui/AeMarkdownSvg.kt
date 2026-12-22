package de.hohlbein.agenteverywhere.shared.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import de.hohlbein.agenteverywhere.shared.SvgFillRule
import de.hohlbein.agenteverywhere.shared.SvgGraphic
import de.hohlbein.agenteverywhere.shared.SvgLineCap
import de.hohlbein.agenteverywhere.shared.SvgLineJoin
import de.hohlbein.agenteverywhere.shared.SvgNode
import de.hohlbein.agenteverywhere.shared.SvgStyle
import de.hohlbein.agenteverywhere.shared.SvgTextAnchor
import de.hohlbein.agenteverywhere.shared.SvgTransform

@Composable
fun AeSvgGraphic(
    graphic: SvgGraphic,
    modifier: Modifier = Modifier,
    contentColor: Color = AeTheme.colors.ink,
) {
    val textMeasurer = rememberTextMeasurer()
    val ratio = remember(graphic) {
        graphic.aspectRatio.takeIf { it > 0f && it.isFinite() } ?: 1.5f
    }
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(ratio)
            .clipToBounds()
            .testTag("markdown_svg"),
    ) {
        val viewBox = graphic.viewBox
        val minX = viewBox?.minX ?: 0f
        val minY = viewBox?.minY ?: 0f
        val viewWidth = viewBox?.width?.takeIf { it > 0f }
            ?: graphic.width?.takeIf { it > 0f }
            ?: 300f
        val viewHeight = viewBox?.height?.takeIf { it > 0f }
            ?: graphic.height?.takeIf { it > 0f }
            ?: 150f
        val scale = minOf(size.width / viewWidth, size.height / viewHeight)
        val offsetX = (size.width - viewWidth * scale) / 2f
        val offsetY = (size.height - viewHeight * scale) / 2f
        withTransform({
            translate(offsetX, offsetY)
            scale(scale, scale, pivot = Offset.Zero)
            translate(-minX, -minY)
        }) {
            drawSvgNodes(graphic.nodes, contentColor, textMeasurer)
        }
    }
}

private fun DrawScope.drawSvgNodes(
    nodes: List<SvgNode>,
    contentColor: Color,
    textMeasurer: TextMeasurer,
) {
    for (node in nodes) {
        drawSvgNode(node, contentColor, textMeasurer)
    }
}

private fun DrawScope.drawSvgNode(
    node: SvgNode,
    contentColor: Color,
    textMeasurer: TextMeasurer,
) {
    when (node) {
        is SvgNode.Group -> {
            val t = node.transform
            if (t.isIdentity) {
                drawSvgNodes(node.children, contentColor, textMeasurer)
            } else {
                withTransform({
                    transform(svgMatrix(t))
                }) {
                    drawSvgNodes(node.children, contentColor, textMeasurer)
                }
            }
        }
        is SvgNode.Rect -> {
            val style = node.style
            val fill = svgPaint(style.fill, contentColor, style.opacity * style.fillOpacity)
            val strokeColor = svgPaint(style.stroke, contentColor, style.opacity * style.strokeOpacity)
            val topLeft = Offset(node.x, node.y)
            val size = Size(node.width.coerceAtLeast(0f), node.height.coerceAtLeast(0f))
            val rx = node.rx.coerceAtLeast(0f)
            val ry = node.ry.coerceAtLeast(0f)
            if (fill != null) {
                if (rx > 0f || ry > 0f) {
                    drawRoundRect(
                        color = fill,
                        topLeft = topLeft,
                        size = size,
                        cornerRadius = CornerRadius(rx, ry),
                    )
                } else {
                    drawRect(color = fill, topLeft = topLeft, size = size)
                }
            }
            if (strokeColor != null) {
                val stroke = svgStroke(style)
                if (rx > 0f || ry > 0f) {
                    drawRoundRect(
                        color = strokeColor,
                        topLeft = topLeft,
                        size = size,
                        cornerRadius = CornerRadius(rx, ry),
                        style = stroke,
                    )
                } else {
                    drawRect(color = strokeColor, topLeft = topLeft, size = size, style = stroke)
                }
            }
        }
        is SvgNode.Circle -> {
            val style = node.style
            val fill = svgPaint(style.fill, contentColor, style.opacity * style.fillOpacity)
            val strokeColor = svgPaint(style.stroke, contentColor, style.opacity * style.strokeOpacity)
            val center = Offset(node.cx, node.cy)
            if (fill != null) drawCircle(color = fill, radius = node.r, center = center)
            if (strokeColor != null) {
                drawCircle(color = strokeColor, radius = node.r, center = center, style = svgStroke(style))
            }
        }
        is SvgNode.Ellipse -> {
            val style = node.style
            val fill = svgPaint(style.fill, contentColor, style.opacity * style.fillOpacity)
            val strokeColor = svgPaint(style.stroke, contentColor, style.opacity * style.strokeOpacity)
            val topLeft = Offset(node.cx - node.rx, node.cy - node.ry)
            val size = Size(node.rx * 2f, node.ry * 2f)
            if (fill != null) drawOval(color = fill, topLeft = topLeft, size = size)
            if (strokeColor != null) {
                drawOval(color = strokeColor, topLeft = topLeft, size = size, style = svgStroke(style))
            }
        }
        is SvgNode.Line -> {
            val style = node.style
            val strokeColor = svgPaint(style.stroke, contentColor, style.opacity * style.strokeOpacity)
            if (strokeColor != null) {
                drawLine(
                    color = strokeColor,
                    start = Offset(node.x1, node.y1),
                    end = Offset(node.x2, node.y2),
                    strokeWidth = style.strokeWidth,
                    cap = style.lineCap.toStrokeCap(),
                )
            }
        }
        is SvgNode.Polyline -> {
            if (node.points.isEmpty()) return
            val path = Path().apply {
                node.points.forEachIndexed { index, point ->
                    if (index == 0) moveTo(point.x, point.y) else lineTo(point.x, point.y)
                }
                if (node.closed) close()
            }
            drawSvgPath(path, node.style, contentColor)
        }
        is SvgNode.Path -> {
            val path = runCatching {
                PathParser().parsePathString(node.data).toPath()
            }.getOrNull() ?: return
            drawSvgPath(path, node.style, contentColor)
        }
        is SvgNode.Text -> {
            if (node.text.isEmpty()) return
            val style = node.style
            val color = svgPaint(style.fill ?: style.stroke, contentColor, style.opacity * style.fillOpacity)
                ?: return
            // Measure in SVG user units: the canvas transform already scales to screen density.
            val layout = textMeasurer.measure(
                text = node.text,
                style = TextStyle(
                    color = color,
                    fontSize = style.fontSize.sp,
                    fontWeight = FontWeight(style.fontWeight),
                ),
                density = Density(1f),
            )
            val drawX = when (style.textAnchor) {
                SvgTextAnchor.MIDDLE -> node.x - layout.size.width / 2f
                SvgTextAnchor.END -> node.x - layout.size.width
                SvgTextAnchor.START -> node.x
            }
            drawText(
                textLayoutResult = layout,
                topLeft = Offset(drawX, node.y - layout.size.height * 0.8f),
            )
        }
    }
}

private fun DrawScope.drawSvgPath(path: Path, style: SvgStyle, contentColor: Color) {
    path.fillType = if (style.fillRule == SvgFillRule.EVEN_ODD) {
        PathFillType.EvenOdd
    } else {
        PathFillType.NonZero
    }
    val fill = svgPaint(style.fill, contentColor, style.opacity * style.fillOpacity)
    val strokeColor = svgPaint(style.stroke, contentColor, style.opacity * style.strokeOpacity)
    if (fill != null) drawPath(path = path, color = fill)
    if (strokeColor != null) {
        drawPath(path = path, color = strokeColor, style = svgStroke(style))
    }
}

private fun svgStroke(style: SvgStyle): Stroke = Stroke(
    width = style.strokeWidth,
    cap = style.lineCap.toStrokeCap(),
    join = style.lineJoin.toStrokeJoin(),
)

private fun SvgLineCap.toStrokeCap(): StrokeCap = when (this) {
    SvgLineCap.ROUND -> StrokeCap.Round
    SvgLineCap.SQUARE -> StrokeCap.Square
    SvgLineCap.BUTT -> StrokeCap.Butt
}

private fun SvgLineJoin.toStrokeJoin(): StrokeJoin = when (this) {
    SvgLineJoin.ROUND -> StrokeJoin.Round
    SvgLineJoin.BEVEL -> StrokeJoin.Bevel
    SvgLineJoin.MITER -> StrokeJoin.Miter
}

private fun svgPaint(raw: String?, contentColor: Color, opacity: Float): Color? {
    val value = raw?.trim().orEmpty()
    if (value.isEmpty() || value.equals("none", ignoreCase = true) ||
        value.equals("transparent", ignoreCase = true)
    ) {
        return null
    }
    if (value.equals("currentColor", ignoreCase = true)) {
        return contentColor.copy(alpha = contentColor.alpha * opacity.coerceIn(0f, 1f))
    }
    val base = parseSvgColor(value) ?: contentColor
    return base.copy(alpha = base.alpha * opacity.coerceIn(0f, 1f))
}

private val rgbRegex = Regex(
    """(?i)rgba?\(\s*([0-9.]+%?)\s*,\s*([0-9.]+%?)\s*,\s*([0-9.]+%?)(?:\s*,\s*([0-9.]+%?))?\s*\)""",
)

internal fun parseSvgColor(raw: String): Color? {
    val value = raw.trim()
    if (value.startsWith("#")) return parseHexColor(value.drop(1))
    val lower = value.lowercase()
    namedColors[lower]?.let { return it }
    val match = rgbRegex.matchEntire(value) ?: return null
    val r = parseColorChannel(match.groupValues[1]) ?: return null
    val g = parseColorChannel(match.groupValues[2]) ?: return null
    val b = parseColorChannel(match.groupValues[3]) ?: return null
    val a = match.groupValues.getOrNull(4)?.takeIf { it.isNotEmpty() }
        ?.let { channel ->
            if (channel.endsWith("%")) {
                channel.dropLast(1).toFloatOrNull()?.div(100f)
            } else {
                channel.toFloatOrNull()
            }
        } ?: 1f
    return Color(r, g, b, a.coerceIn(0f, 1f))
}

private fun parseColorChannel(raw: String): Float? =
    if (raw.endsWith("%")) {
        raw.dropLast(1).toFloatOrNull()?.let { (it / 100f).coerceIn(0f, 1f) }
    } else {
        raw.toFloatOrNull()?.let { (it / 255f).coerceIn(0f, 1f) }
    }

private fun parseHexColor(hex: String): Color? {
    val clean = hex.trim()
    return when (clean.length) {
        3 -> {
            val r = clean.substring(0, 1).repeat(2).toIntOrNull(16) ?: return null
            val g = clean.substring(1, 2).repeat(2).toIntOrNull(16) ?: return null
            val b = clean.substring(2, 3).repeat(2).toIntOrNull(16) ?: return null
            Color(r / 255f, g / 255f, b / 255f, 1f)
        }
        4 -> {
            val r = clean.substring(0, 1).repeat(2).toIntOrNull(16) ?: return null
            val g = clean.substring(1, 2).repeat(2).toIntOrNull(16) ?: return null
            val b = clean.substring(2, 3).repeat(2).toIntOrNull(16) ?: return null
            val a = clean.substring(3, 4).repeat(2).toIntOrNull(16) ?: return null
            Color(r / 255f, g / 255f, b / 255f, a / 255f)
        }
        6, 8 -> {
            val r = clean.substring(0, 2).toIntOrNull(16) ?: return null
            val g = clean.substring(2, 4).toIntOrNull(16) ?: return null
            val b = clean.substring(4, 6).toIntOrNull(16) ?: return null
            val a = if (clean.length == 8) {
                clean.substring(6, 8).toIntOrNull(16) ?: return null
            } else {
                255
            }
            Color(r / 255f, g / 255f, b / 255f, a / 255f)
        }
        else -> null
    }
}

private fun svgMatrix(t: SvgTransform): Matrix = Matrix(
    floatArrayOf(
        t.a, t.b, 0f, 0f,
        t.c, t.d, 0f, 0f,
        0f, 0f, 1f, 0f,
        t.e, t.f, 0f, 1f,
    ),
)

private val namedColorSpec = """
    aliceblue=f0f8ff;antiquewhite=faebd7;aqua=00ffff;aquamarine=7fffd4;azure=f0ffff;
    beige=f5f5dc;bisque=ffe4c4;black=000000;blanchedalmond=ffebcd;blue=0000ff;
    blueviolet=8a2be2;brown=a52a2a;burlywood=deb887;cadetblue=5f9ea0;chartreuse=7fff00;
    chocolate=d2691e;coral=ff7f50;cornflowerblue=6495ed;cornsilk=fff8dc;crimson=dc143c;
    cyan=00ffff;darkblue=00008b;darkcyan=008b8b;darkgoldenrod=b8860b;darkgray=a9a9a9;
    darkgreen=006400;darkgrey=a9a9a9;darkkhaki=bdb76b;darkmagenta=8b008b;
    darkolivegreen=556b2f;darkorange=ff8c00;darkorchid=9932cc;darkred=8b0000;
    darksalmon=e9967a;darkseagreen=8fbc8f;darkslateblue=483d8b;darkslategray=2f4f4f;
    darkslategrey=2f4f4f;darkturquoise=00ced1;darkviolet=9400d3;deeppink=ff1493;
    deepskyblue=00bfff;dimgray=696969;dimgrey=696969;dodgerblue=1e90ff;firebrick=b22222;
    floralwhite=fffaf0;forestgreen=228b22;fuchsia=ff00ff;gainsboro=dcdcdc;
    ghostwhite=f8f8ff;gold=ffd700;goldenrod=daa520;gray=808080;green=008000;
    greenyellow=adff2f;grey=808080;honeydew=f0fff0;hotpink=ff69b4;indianred=cd5c5c;
    indigo=4b0082;ivory=fffff0;khaki=f0e68c;lavender=e6e6fa;lavenderblush=fff0f5;
    lawngreen=7cfc00;lemonchiffon=fffacd;lightblue=add8e6;lightcoral=f08080;
    lightcyan=e0ffff;lightgoldenrodyellow=fafad2;lightgray=d3d3d3;lightgreen=90ee90;
    lightgrey=d3d3d3;lightpink=ffb6c1;lightsalmon=ffa07a;lightseagreen=20b2aa;
    lightskyblue=87cefa;lightslategray=778899;lightslategrey=778899;
    lightsteelblue=b0c4de;lightyellow=ffffe0;lime=00ff00;limegreen=32cd32;linen=faf0e6;
    magenta=ff00ff;maroon=800000;mediumaquamarine=66cdaa;mediumblue=0000cd;
    mediumorchid=ba55d3;mediumpurple=9370db;mediumseagreen=3cb371;
    mediumslateblue=7b68ee;mediumspringgreen=00fa9a;mediumturquoise=48d1cc;
    mediumvioletred=c71585;midnightblue=191970;mintcream=f5fffa;mistyrose=ffe4e1;
    moccasin=ffe4b5;navajowhite=ffdead;navy=000080;oldlace=fdf5e6;olive=808000;
    olivedrab=6b8e23;orange=ffa500;orangered=ff4500;orchid=da70d6;palegoldenrod=eee8aa;
    palegreen=98fb98;paleturquoise=afeeee;palevioletred=db7093;papayawhip=ffefd5;
    peachpuff=ffdab9;peru=cd853f;pink=ffc0cb;plum=dda0dd;powderblue=b0e0e6;
    purple=800080;rebeccapurple=663399;red=ff0000;rosybrown=bc8f8f;royalblue=4169e1;
    saddlebrown=8b4513;salmon=fa8072;sandybrown=f4a460;seagreen=2e8b57;seashell=fff5ee;
    sienna=a0522d;silver=c0c0c0;skyblue=87ceeb;slateblue=6a5acd;slategray=708090;
    slategrey=708090;snow=fffafa;springgreen=00ff7f;steelblue=4682b4;tan=d2b48c;
    teal=008080;thistle=d8bfd8;tomato=ff6347;turquoise=40e0d0;violet=ee82ee;
    wheat=f5deb3;white=ffffff;whitesmoke=f5f5f5;yellow=ffff00;yellowgreen=9acd32
""".trimIndent()

private val namedColors: Map<String, Color> by lazy {
    namedColorSpec.split(Regex("[;\\s]+")).mapNotNull { entry ->
        val parts = entry.split('=', limit = 2)
        if (parts.size != 2) return@mapNotNull null
        val color = parseHexColor(parts[1]) ?: return@mapNotNull null
        parts[0] to color
    }.toMap()
}
