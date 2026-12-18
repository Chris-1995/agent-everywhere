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

    fun sessionIcon(context: Context, kind: SessionKind): CarIcon =
        CarIcon.Builder(IconCompat.createWithResource(context, kind.iconRes()))
            .setTint(inkMuted)
            .build()
}
