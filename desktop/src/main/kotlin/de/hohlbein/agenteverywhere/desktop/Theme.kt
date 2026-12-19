package de.hohlbein.agenteverywhere.desktop

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import de.hohlbein.agenteverywhere.shared.DesignTokens

// Mirrors app/Theme.kt; both build from the same shared DesignTokens.
class AeColors(raw: DesignTokens.ThemeColors) {
    val surface = Color(raw.surface.toInt())
    val surfaceRaised = Color(raw.surfaceRaised.toInt())
    val surfaceSunken = Color(raw.surfaceSunken.toInt())
    val line = Color(raw.line.toInt())
    val lineStrong = Color(raw.lineStrong.toInt())
    val ink = Color(raw.ink.toInt())
    val inkMuted = Color(raw.inkMuted.toInt())
    val primary = Color(raw.primary.toInt())
    val primarySoft = Color(raw.primarySoft.toInt())
    val onPrimary = Color(raw.onPrimary.toInt())
    val secondary = Color(raw.secondary.toInt())
    val secondarySoft = Color(raw.secondarySoft.toInt())
    val onSecondary = Color(raw.onSecondary.toInt())
    val success = Color(raw.success.toInt())
    val successSoft = Color(raw.successSoft.toInt())
    val warning = Color(raw.warning.toInt())
    val warningSoft = Color(raw.warningSoft.toInt())
    val danger = Color(raw.danger.toInt())
    val dangerSoft = Color(raw.dangerSoft.toInt())
    val focusRing = Color(raw.focusRing.toInt())
}

class AeTypeScale {
    val display = style(DesignTokens.Type.Display)
    val title = style(DesignTokens.Type.Title)
    val headline = style(DesignTokens.Type.Headline)
    val body = style(DesignTokens.Type.Body)
    val label = style(DesignTokens.Type.Label)
    val caption = style(DesignTokens.Type.Caption)
    val mono = style(DesignTokens.Type.Mono)

    private fun style(token: DesignTokens.TypeStyle): TextStyle = TextStyle(
        fontFamily = if (token.family == DesignTokens.Type.FamilyMono) {
            FontFamily.Monospace
        } else {
            FontFamily.SansSerif
        },
        fontSize = token.fontSize.sp,
        lineHeight = token.lineHeight.sp,
        fontWeight = FontWeight(token.fontWeight),
        letterSpacing = token.letterSpacingEm.em,
    )
}

private val LocalAeColors = staticCompositionLocalOf {
    AeColors(DesignTokens.Colors.Light)
}

object AeTheme {
    val colors: AeColors
        @Composable get() = LocalAeColors.current

    val type: AeTypeScale = AeTypeScale()
}

@Composable
fun AgentEverywhereTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val raw = if (darkTheme) DesignTokens.Colors.Dark else DesignTokens.Colors.Light
    val colors = AeColors(raw)
    val scheme = if (darkTheme) darkScheme(colors) else lightScheme(colors)
    CompositionLocalProvider(LocalAeColors provides colors) {
        MaterialTheme(
            colorScheme = scheme,
            typography = materialTypography(),
            shapes = Shapes(
                extraSmall = RoundedCornerShape(DesignTokens.Radius.Small.dp),
                small = RoundedCornerShape(DesignTokens.Radius.Small.dp),
                medium = RoundedCornerShape(DesignTokens.Radius.Medium.dp),
                large = RoundedCornerShape(DesignTokens.Radius.Large.dp),
                extraLarge = RoundedCornerShape(DesignTokens.Radius.Full.dp),
            ),
            content = content,
        )
    }
}

private fun lightScheme(c: AeColors): ColorScheme = lightColorScheme(
    primary = c.primary,
    onPrimary = c.onPrimary,
    primaryContainer = c.primarySoft,
    onPrimaryContainer = c.primary,
    secondary = c.secondary,
    onSecondary = c.onSecondary,
    secondaryContainer = c.secondarySoft,
    onSecondaryContainer = c.secondary,
    tertiary = c.secondary,
    onTertiary = c.onSecondary,
    tertiaryContainer = c.secondarySoft,
    onTertiaryContainer = c.secondary,
    background = c.surface,
    onBackground = c.ink,
    surface = c.surface,
    onSurface = c.ink,
    surfaceVariant = c.surfaceRaised,
    onSurfaceVariant = c.inkMuted,
    surfaceTint = c.primary,
    inverseSurface = c.ink,
    inverseOnSurface = c.surface,
    inversePrimary = c.primarySoft,
    error = c.danger,
    onError = c.surface,
    errorContainer = c.dangerSoft,
    onErrorContainer = c.danger,
    outline = c.lineStrong,
    outlineVariant = c.line,
)

private fun darkScheme(c: AeColors): ColorScheme = darkColorScheme(
    primary = c.primary,
    onPrimary = c.onPrimary,
    primaryContainer = c.primarySoft,
    onPrimaryContainer = c.primary,
    secondary = c.secondary,
    onSecondary = c.onSecondary,
    secondaryContainer = c.secondarySoft,
    onSecondaryContainer = c.secondary,
    tertiary = c.secondary,
    onTertiary = c.onSecondary,
    tertiaryContainer = c.secondarySoft,
    onTertiaryContainer = c.secondary,
    background = c.surface,
    onBackground = c.ink,
    surface = c.surface,
    onSurface = c.ink,
    surfaceVariant = c.surfaceRaised,
    onSurfaceVariant = c.inkMuted,
    surfaceTint = c.primary,
    inverseSurface = c.ink,
    inverseOnSurface = c.surface,
    inversePrimary = c.primarySoft,
    error = c.danger,
    onError = c.surface,
    errorContainer = c.dangerSoft,
    onErrorContainer = c.danger,
    outline = c.lineStrong,
    outlineVariant = c.line,
)

private fun materialTypography(): Typography {
    val t = AeTheme.type
    return Typography(
        displayLarge = t.display,
        displayMedium = t.display,
        displaySmall = t.title,
        headlineLarge = t.title,
        headlineMedium = t.headline,
        headlineSmall = t.headline,
        titleLarge = t.headline,
        titleMedium = t.label,
        titleSmall = t.label,
        bodyLarge = t.body,
        bodyMedium = t.body,
        bodySmall = t.caption,
        labelLarge = t.label,
        labelMedium = t.label,
        labelSmall = t.caption,
    )
}
