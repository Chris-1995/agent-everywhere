package de.hohlbein.agenteverywhere.shared.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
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
import androidx.compose.ui.unit.sp
import de.hohlbein.agenteverywhere.shared.SvgFillRule
import de.hohlbein.agenteverywhere.shared.SvgGraphic
import de.hohlbein.agenteverywhere.shared.SvgLineCap
import de.hohlbein.agenteverywhere.shared.SvgLineJoin
import de.hohlbein.agenteverywhere.shared.SvgNode
import de.hohlbein.agenteverywhere.shared.SvgStyle
import de.hohlbein.agenteverywhere.shared.SvgTextAnchor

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
                    translate(t.translateX, t.translateY)
                    if (t.rotate != 0f) rotate(t.rotate, pivot = Offset.Zero)
                    scale(t.scaleX, t.scaleY, pivot = Offset.Zero)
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
            val layout = textMeasurer.measure(
                text = node.text,
                style = TextStyle(
                    color = color,
                    fontSize = style.fontSize.sp,
                    fontWeight = FontWeight(style.fontWeight),
                ),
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
    val base = parseSvgColor(value) ?: return null
    return base.copy(alpha = base.alpha * opacity.coerceIn(0f, 1f))
}

private val rgbRegex = Regex(
    """(?i)rgba?\(\s*([0-9.]+%?)\s*,\s*([0-9.]+%?)\s*,\s*([0-9.]+%?)(?:\s*,\s*([0-9.]+%?))?\s*\)""",
)

private fun parseSvgColor(raw: String): Color? {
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

private val namedColors = mapOf(
    "black" to Color(0f, 0f, 0f, 1f),
    "white" to Color(1f, 1f, 1f, 1f),
    "red" to Color(1f, 0f, 0f, 1f),
    "green" to Color(0f, 0.5f, 0f, 1f),
    "blue" to Color(0f, 0f, 1f, 1f),
    "gray" to Color(0.5f, 0.5f, 0.5f, 1f),
    "grey" to Color(0.5f, 0.5f, 0.5f, 1f),
    "orange" to Color(1f, 0.65f, 0f, 1f),
    "yellow" to Color(1f, 1f, 0f, 1f),
    "purple" to Color(0.5f, 0f, 0.5f, 1f),
)
