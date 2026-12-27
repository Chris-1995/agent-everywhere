package de.hohlbein.agenteverywhere

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import de.hohlbein.agenteverywhere.shared.DesignTokens
import de.hohlbein.agenteverywhere.shared.ui.AeTheme

fun isBatteryOptimizationIgnored(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
    val power = context.getSystemService(PowerManager::class.java) ?: return true
    return power.isIgnoringBatteryOptimizations(context.packageName)
}

fun openBatteryOptimizationSettings(context: Context) {
    fun start(intent: Intent) {
        if (context !is Activity) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
    val request = Intent(
        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
        Uri.parse("package:${context.packageName}"),
    )
    val fallback = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
    runCatching { start(request) }.recoverCatching { start(fallback) }
}

@Composable
fun rememberBatteryOptimizationIgnored(): Boolean {
    val context = LocalContext.current
    var ignored by remember { mutableStateOf(isBatteryOptimizationIgnored(context)) }
    val owner = context as? LifecycleOwner
    DisposableEffect(owner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                ignored = isBatteryOptimizationIgnored(context)
            }
        }
        owner?.lifecycle?.addObserver(observer)
        onDispose { owner?.lifecycle?.removeObserver(observer) }
    }
    return ignored
}

@Composable
fun BatteryExemptionBanner(onClick: () -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("battery_banner")
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(DesignTokens.Radius.Small.dp),
        color = AeTheme.colors.warningSoft,
        contentColor = AeTheme.colors.warning,
    ) {
        Row(
            modifier = Modifier.padding(
                horizontal = DesignTokens.Spacing.Space4.dp,
                vertical = DesignTokens.Spacing.Space2.dp,
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space2.dp),
        ) {
            Text(
                "Allow background so answers are noticed",
                modifier = Modifier.weight(1f),
                style = AeTheme.type.label,
            )
            Text("Set up", style = AeTheme.type.label)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BatteryExemptionDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    BasicAlertDialog(onDismissRequest = onDismiss) {
        Box(modifier = Modifier.padding(horizontal = DesignTokens.Spacing.Space4.dp)) {
            Surface(
                modifier = Modifier
                    .widthIn(max = 480.dp)
                    .fillMaxWidth()
                    .testTag("battery_dialog"),
                shape = RoundedCornerShape(DesignTokens.Radius.Large.dp),
                color = AeTheme.colors.surfaceRaised,
                contentColor = AeTheme.colors.ink,
                tonalElevation = 0.dp,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(DesignTokens.Spacing.Space6.dp),
                    verticalArrangement = Arrangement.spacedBy(
                        DesignTokens.Spacing.Space3.dp,
                    ),
                ) {
                    Text(
                        "Keep Agent Everywhere running",
                        modifier = Modifier.fillMaxWidth().testTag("battery_title"),
                        style = AeTheme.type.title,
                        color = AeTheme.colors.ink,
                    )
                    Text(
                        "Android can stop background work while the screen is locked, " +
                            "so a finished answer would not be noticed. Allow Agent Everywhere " +
                            "to ignore battery optimisation: open the setting and choose Allow, " +
                            "or set Agent Everywhere to Unrestricted.",
                        modifier = Modifier.fillMaxWidth().testTag("battery_body"),
                        style = AeTheme.type.body,
                        color = AeTheme.colors.inkMuted,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(
                            DesignTokens.Spacing.Space3.dp,
                        ),
                    ) {
                        OutlinedButton(
                            onClick = onDismiss,
                            modifier = Modifier.weight(1f).testTag("battery_later"),
                            shape = RoundedCornerShape(DesignTokens.Radius.Small.dp),
                            contentPadding = PaddingValues(
                                horizontal = DesignTokens.Spacing.Space4.dp,
                                vertical = DesignTokens.Spacing.Space2.dp,
                            ),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = AeTheme.colors.ink,
                            ),
                        ) {
                            Text("Not now", style = AeTheme.type.label)
                        }
                        Button(
                            onClick = {
                                openBatteryOptimizationSettings(context)
                                onDismiss()
                            },
                            modifier = Modifier.weight(1f).testTag("battery_open_settings"),
                            shape = RoundedCornerShape(DesignTokens.Radius.Small.dp),
                            contentPadding = PaddingValues(
                                horizontal = DesignTokens.Spacing.Space4.dp,
                                vertical = DesignTokens.Spacing.Space2.dp,
                            ),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = AeTheme.colors.primary,
                                contentColor = AeTheme.colors.onPrimary,
                            ),
                        ) {
                            Text("Open settings", style = AeTheme.type.label)
                        }
                    }
                }
            }
        }
    }
}
