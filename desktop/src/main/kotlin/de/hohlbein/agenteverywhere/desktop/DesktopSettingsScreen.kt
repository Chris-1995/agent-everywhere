package de.hohlbein.agenteverywhere.desktop

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import de.hohlbein.agenteverywhere.shared.DesignTokens
import de.hohlbein.agenteverywhere.shared.ui.AePrimaryButton
import de.hohlbein.agenteverywhere.shared.ui.AeTheme

@Composable
fun DesktopSettingsScreen(
    settings: DesktopSettings,
    onSave: (DesktopSettings) -> Unit,
    onCancel: () -> Unit,
    saveError: String? = null,
) {
    var bridgeUrl by remember(settings) { mutableStateOf(settings.bridgeUrl) }
    var channel by remember(settings) { mutableStateOf(settings.channel) }
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = AeTheme.colors.surface,
        contentColor = AeTheme.colors.ink,
    ) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Column(
                modifier = Modifier
                    .widthIn(max = 960.dp)
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(DesignTokens.Spacing.Space6.dp),
                verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Settings",
                        modifier = Modifier.weight(1f),
                        style = AeTheme.type.title,
                        color = AeTheme.colors.ink,
                    )
                    TextButton(onClick = onCancel) {
                        Text("Back", style = AeTheme.type.label)
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space2.dp)) {
                    Text("Bridge URL", style = AeTheme.type.label, color = AeTheme.colors.ink)
                    OutlinedTextField(
                        value = bridgeUrl,
                        onValueChange = { bridgeUrl = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        placeholder = { Text("https://", style = AeTheme.type.body) },
                        shape = RoundedCornerShape(DesignTokens.Radius.Small.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = AeTheme.colors.ink,
                            unfocusedTextColor = AeTheme.colors.ink,
                            focusedBorderColor = AeTheme.colors.primary,
                            unfocusedBorderColor = AeTheme.colors.lineStrong,
                            focusedContainerColor = AeTheme.colors.surfaceSunken,
                            unfocusedContainerColor = AeTheme.colors.surfaceSunken,
                            cursorColor = AeTheme.colors.primary,
                            focusedPlaceholderColor = AeTheme.colors.inkMuted,
                            unfocusedPlaceholderColor = AeTheme.colors.inkMuted,
                        ),
                    )
                    Text(
                        "The bridge address on the Pi, for example inside the tailnet.",
                        style = AeTheme.type.caption,
                        color = AeTheme.colors.inkMuted,
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space2.dp)) {
                    Text("Channel", style = AeTheme.type.label, color = AeTheme.colors.ink)
                    DESKTOP_CHANNELS.forEach { choice ->
                        val selected = choice.id == channel
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .selectable(
                                    selected = selected,
                                    role = Role.RadioButton,
                                    onClick = { channel = choice.id },
                                ),
                            shape = RoundedCornerShape(DesignTokens.Radius.Medium.dp),
                            color = if (selected) {
                                AeTheme.colors.primarySoft
                            } else {
                                AeTheme.colors.surfaceRaised
                            },
                            contentColor = AeTheme.colors.ink,
                        ) {
                            Row(
                                modifier = Modifier.padding(
                                    horizontal = DesignTokens.Spacing.Space3.dp,
                                    vertical = DesignTokens.Spacing.Space2.dp,
                                ),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(
                                    selected = selected,
                                    onClick = null,
                                    colors = RadioButtonDefaults.colors(
                                        selectedColor = AeTheme.colors.primary,
                                        unselectedColor = AeTheme.colors.lineStrong,
                                    ),
                                )
                                Spacer(Modifier.width(DesignTokens.Spacing.Space2.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        choice.label,
                                        style = AeTheme.type.body,
                                        color = AeTheme.colors.ink,
                                    )
                                    Text(
                                        choice.description,
                                        style = AeTheme.type.caption,
                                        color = AeTheme.colors.inkMuted,
                                    )
                                }
                            }
                        }
                    }
                    Text(
                        "The channel is set when a session starts or resumes.",
                        style = AeTheme.type.caption,
                        color = AeTheme.colors.inkMuted,
                    )
                }
                if (saveError != null) {
                    Text(saveError, style = AeTheme.type.body, color = AeTheme.colors.danger)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AePrimaryButton(
                        label = "Save",
                        onClick = { onSave(DesktopSettings(bridgeUrl, channel)) },
                    )
                    TextButton(onClick = onCancel) {
                        Text("Cancel", style = AeTheme.type.label)
                    }
                }
            }
        }
    }
}
