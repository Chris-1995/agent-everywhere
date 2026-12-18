package de.hohlbein.agenteverywhere.car

import android.content.Context
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.core.graphics.drawable.IconCompat
import de.hohlbein.agenteverywhere.shared.DesignTokens
import de.hohlbein.agenteverywhere.shared.SessionKind
import de.hohlbein.agenteverywhere.shared.iconRes

// Car templates only accept colour on icons and actions; the host draws the rest.
object CarTheme {
    private fun color(light: Long, dark: Long): CarColor =
        CarColor.createCustom(light.toInt(), dark.toInt())

    val inkMuted = color(DesignTokens.Colors.Light.inkMuted, DesignTokens.Colors.Dark.inkMuted)
    val success = color(DesignTokens.Colors.Light.success, DesignTokens.Colors.Dark.success)
    val warning = color(DesignTokens.Colors.Light.warning, DesignTokens.Colors.Dark.warning)
    val danger = color(DesignTokens.Colors.Light.danger, DesignTokens.Colors.Dark.danger)

    fun icon(context: Context, resId: Int, tint: CarColor): CarIcon =
        CarIcon.Builder(IconCompat.createWithResource(context, resId))
            .setTint(tint)
            .build()

    fun sessionIcon(context: Context, kind: SessionKind): CarIcon =
        icon(context, kind.iconRes(), inkMuted)
}
